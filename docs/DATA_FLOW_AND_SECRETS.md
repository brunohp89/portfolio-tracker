# Flusso dei dati e gestione dei secrets

Documento di riferimento tecnico per il giro completo dei dati (sorgenti esterne, elaborazione giornaliera, Cloudflare Workers/KV, client PWA e app Android) e per tutti i secrets e le configurazioni da gestire. Contiene esclusivamente **nomi** e **posizioni** dei secrets, mai i loro valori.

## 1. Architettura e flusso dei dati

```mermaid
flowchart LR
  subgraph SORGENTI["1. Sorgenti Esterne"]
    CSV["Broker CSV Exports<br/>(Google Drive - exports)"]
    CHAIN["On-chain<br/>mempool.space (BTC xpub)<br/>Blockscout (ETH address)"]
    YF["Yahoo Finance<br/>(chart, spark, EURUSD=X)"]
    CB["Coinbase Exchange<br/>(WS feed + candles)"]
    FH["Finnhub<br/>(WS trades + company logos)"]
    PL["Plaid API<br/>(Production / Sandbox)"]
    BB["BudgetBakers Wallet<br/>REST API"]
  end

  subgraph BRIEF_ENGINE["2. Elaborazione Giornaliera (claude.ai - 00:00 ET)"]
    SCHED["Scheduled Task<br/>daily-brief (Python)"]
    ART["Brief Artifact<br/>(ledger_cache_v2.wasm)"]
    SCHED <-->|"legge/aggiorna cache"| ART
  end

  subgraph DRIVE["3. Google Drive (Cartella 'Portfolio')"]
    SNAP["portfolio_tracker_snapshot.json<br/>(posizioni, flussi, storia,<br/>Finnhub key, proxy URL)"]
    BHTML["portfolio_brief.html"]
    BDATA["portfolio_brief_data.json<br/>+ portfolio_brief_summary.json"]
    SHEET["Portfolio_Data_YYYY-MM-DD<br/>(Google Sheet)"]
  end

  subgraph CF["4. Cloudflare (Backend Serverless)"]
    WS["Worker: portfolio-snapshot<br/>(auth Bearer + Service Account RO)"]
    KV[("KV: portfolio-plaid<br/>item:*, devices, plaid:summary,<br/>wallet:last, names, manual,<br/>drawings, indicators, labels, logos")]
    WY["Worker: yahoo-proxy<br/>(CORS + cache 15s / 300s)"]
    WS <--> KV
  end

  subgraph CLIENTS["5. Client (GitHub Pages & Smartphone)"]
    PWA["Portfolio Tracker PWA<br/>(index.html, loader.js, tracker.js, sw.js)"]
    BAPP["Portfolio Brief App<br/>(repo separato)"]
    AND_UI["App Android - UI<br/>(Tracker nativo, Conti, Brief, Avvisi)"]
    AND_BG["App Android - WorkManager<br/>(ogni ~15 min in background)"]
  end

  %% Flusso batch giornaliero
  CSV --> SCHED
  CHAIN --> SCHED
  YF --> SCHED
  SCHED -->|"solo se posizioni cambiate"| SNAP
  SCHED -->|"ogni run"| BHTML
  SCHED -->|"plugin brief_data / brief_summary"| BDATA
  SCHED -->|"ogni run"| SHEET

  %% Flusso backend Cloudflare
  SNAP -->|"Drive API RO"| WS
  BHTML -->|"Drive API RO"| WS
  BDATA -->|"Drive API RO"| WS
  SHEET -->|"export .xlsx"| WS
  PL <-->|"link, balances, tx, refresh, logos"| WS
  BB -->|"GET /accounts, records"| WS
  YF -->|"EURUSD=X"| WS
  YF -->|"chart & spark"| WY

  %% Flusso verso Client
  WS -->|"/snapshot, /labels, /wallet,<br/>/accounts/*, /plaid/*,<br/>/drawings, /indicators"| PWA
  WS -->|"/brief"| BAPP
  WS -->|"/snapshot, /wallet, /brief/*,<br/>/accounts/*, /plaid/*, /institutions/logos,<br/>/drawings, /indicators"| AND_UI
  WS -->|"/transactions/recent, /wallet,<br/>/check, /brief/summary, /snapshot"| AND_BG

  %% Flusso prezzi real-time diretti dai client
  WY -->|"azioni, ETF, fondi, storico"| PWA
  WY -->|"azioni, ETF, fondi, storico"| AND_UI
  WY -->|"prezzi chiusura per alert"| AND_BG
  CB -->|"WS crypto + candles"| PWA
  CB -->|"WS crypto + candles"| AND_UI
  FH -->|"WS trades"| PWA
  FH -->|"WS trades + loghi aziende"| AND_UI
  PL -.->|"Plaid Link UI / Android SDK<br/>(login banca diretto)"| PWA
  PL -.->|"Plaid Link Android SDK"| AND_UI
```

### Come circolano i dati

1. **Batch notturno (00:00 `America/New_York`)**: il task schedulato su `claude.ai` legge i CSV esportati dal broker su Google Drive, i saldi on-chain (BTC xpub / ETH address) e i prezzi Yahoo; aggiorna il ledger dalla cache nell'artifact e scrive su Drive `portfolio_tracker_snapshot.json` (solo se il fingerprint delle posizioni è cambiato), `portfolio_brief.html`, il Google Sheet giornaliero e (con i file del plugin in `docs/android/brief-plugin/`) `portfolio_brief_data.json` e `portfolio_brief_summary.json`.
2. **Backend (`portfolio-snapshot` su Cloudflare Workers)**:
   - Legge i file da una sola cartella Google Drive tramite Service Account in sola lettura e risponde ai client usando `ETag` / `If-None-Match` (`304 Not Modified`).
   - Aggrega in parallelo i conti bancari da **Plaid** (saldi live/cached + pending) e da **BudgetBakers Wallet** (banche non coperte da Plaid e contanti), deduplica eventuali doppioni e salva cache e preferenze condivise nel namespace KV `PLAID_KV`.
3. **Prezzi in tempo reale (client-side)**: né il Worker `portfolio-snapshot` né Drive vengono interrogati per i tick di mercato. PWA e app Android leggono dallo snapshot i simboli, la chiave Finnhub e l'URL di `yahoo-proxy`, poi si collegano direttamente a Coinbase WebSocket, Finnhub WebSocket/API e `yahoo-proxy` per calcolare in locale KPI, grafici, XIRR, TWR ed Expected Shortfall.

## 2. Autenticazione e pairing dei client

```mermaid
sequenceDiagram
  autonumber
  participant U as Utente
  participant PWA as PWA (Browser)
  participant AND as App Android
  participant KS as Android Keystore
  participant W as Worker portfolio-snapshot
  participant KV as KV (devices)

  Note over PWA,W: La PWA usa direttamente il TOKEN master
  U->>PWA: Inserisce Worker URL + TOKEN
  PWA->>PWA: Salva in localStorage (pt.conn)
  PWA->>W: Richieste con Authorization: Bearer TOKEN

  Note over AND,KV: Android usa il TOKEN master UNA volta sola per il pairing
  U->>AND: Inserisce Worker URL + TOKEN (primo avvio)
  AND->>W: POST /app/pair {name, scope: "full"} (Bearer TOKEN)
  W->>KV: Salva SHA-256(token_full)
  W-->>AND: token_full (pd_...)
  AND->>W: POST /app/pair {name, scope: "notify"} (Bearer TOKEN)
  W->>KV: Salva SHA-256(token_notify)
  W-->>AND: token_notify (pd_...)
  AND->>AND: Dimentica il TOKEN master
  AND->>KS: Sigilla token_full (AES-256-GCM + Biometria/PIN)
  AND->>KS: Sigilla token_notify (AES-256-GCM senza prompt utente)
```

Il token `notify` può leggere esclusivamente le route di sola lettura `GET /transactions/recent`, `/wallet`, `/check`, `/brief/summary` e `/snapshot` (più `POST /app/devices/revoke` per revocare sé stesso). In caso di smarrimento del telefono è possibile revocarne i token dal Worker con il `TOKEN` master senza invalidare la PWA.

## 3. Secrets e configurazioni da gestire

### A. Cloudflare Worker `portfolio-snapshot`
Configurazione in Cloudflare Dashboard → *Workers & Pages* → `portfolio-snapshot` → *Settings* → *Variables and Secrets*:

| Nome | Tipo | Scopo | Note operative |
|---|---|---|---|
| `TOKEN` | **Secret** | Segreto master (`Authorization: Bearer`) | Usato da PWA, Brief app e per pairing/revoca dispositivi Android. |
| `GOOGLE_SA_KEY` | **Secret** | JSON completo della Service Account Google | Condividere **solo** la cartella Drive `Portfolio` con l'email della SA (sola lettura). |
| `FOLDER_ID` | Text | ID della cartella Google Drive `Portfolio` | Limita la ricerca dei file del Worker a questa cartella. |
| `WALLET_API_TOKEN` | **Secret** | Token API REST BudgetBakers Wallet (Premium) | L'API Wallet consente anche scritture: va mantenuto **solo** lato server / CLI locale. |
| `CREDIT_LIMITS` | **Secret** | JSON `{"<Nome conto Wallet>": limite}` | Opzionale; sovrascrive il limite delle carte di credito. |
| `PLAID_CLIENT_ID` | Text | Client ID Plaid | Senza il set Plaid (`CLIENT_ID`, `SECRET`, `COUNTRY_CODES`), `/wallet` usa solo BudgetBakers. |
| `PLAID_SECRET` | **Secret** | Secret Plaid (`production` o `sandbox`) | Deve restare esclusivamente sul Worker. |
| `PLAID_ENV` | Text | `production` (default) o `sandbox` | Opzionale. |
| `PLAID_COUNTRY_CODES` | Text | Codici paese separati da virgola (es. `US,IT`) | Usato da Plaid Link e ricerca istituti (`/plaid/institutions`). |
| `PLAID_KV` | KV Binding | Namespace KV `portfolio-plaid` | Contiene token Plaid (`item:*`), hash device token (`devices`), `labels`, `names`, `manual`, `drawings`, `indicators`, `logos`, `plaid:summary`, `wallet:last`. |
| `ALLOWED_ORIGIN` | Text | Origine CORS consentita (es. `https://<user>.github.io`) | Opzionale; se impostata in modo errato blocca le richieste dalla PWA. |
| `SNAPSHOT_NAME`, `BRIEF_NAME`, `BRIEF_SUMMARY_NAME`, `BRIEF_DATA_NAME` | Text | Override dei nomi file su Drive | Opzionali. |

> **Chiave `labels` su `PLAID_KV`**: contiene `{"broker": "...", "brokerKey": "..."}` in modo che il repository pubblico usi solo placeholder e il nome reale del broker arrivi a runtime da `GET /labels`.

### B. Cloudflare Worker `yahoo-proxy`
Il codice è incorporato in `index.html` (`#worker-src`).

| Nome | Tipo | Scopo | Note operative |
|---|---|---|---|
| `TOKEN` | **Secret** (opzionale) | Autenticazione via query `?token=<TOKEN>` | Se impostato, va indicato nelle Impostazioni della PWA/Android o nel `config` dello snapshot. |

### C. GitHub Actions — Build e firma APK Android (`.github/workflows/android.yml`)
Configurazione su GitHub → *Settings* → *Secrets and variables* → *Actions*:

| Nome | Tipo | Scopo | Note operative |
|---|---|---|---|
| `ANDROID_KEYSTORE_BASE64` | **Repository Secret** | File `.jks` di firma release codificato in Base64 | **Conservare sempre una copia di backup offline**: cambiando chiave, Android rifiuta l'aggiornamento dell'app installata. |
| `ANDROID_KEYSTORE_PASSWORD` | **Repository Secret** | Password del keystore | Usata da Gradle in `assembleRelease`. |
| `ANDROID_KEY_ALIAS` | **Repository Secret** | Alias della chiave nel keystore | Usata da Gradle in `assembleRelease`. |
| `ANDROID_KEY_PASSWORD` | **Repository Secret** | Password della chiave privata | Usata da Gradle in `assembleRelease`. |
| `GITHUB_TOKEN` | Automatico (CI) | Pubblicazione GitHub Release (`android-v<run_number>`) | Fornito automaticamente da GitHub Actions. |

### D. Portali esterni e plugin
- **Plaid Dashboard**:
  - *Allowed redirect URIs*: registrare l'URL HTTPS della PWA su GitHub Pages (necessario per banche OAuth).
  - *Allowed Android package names*: registrare `io.github.brunohp89.portfolio` (release) e `io.github.brunohp89.portfolio.debug` (debug), altrimenti Plaid rifiuta la creazione del `link_token` dall'app Android.
- **Claude (`claude.ai` — plugin `portfolio-brief`)**:
  - `config.json` del plugin: xpub BTC, indirizzo ETH, lotti crypto, parametri finanziari, URL `yahoo-proxy` e chiave API **Finnhub** (scritti poi nel campo `config` di `portfolio_tracker_snapshot.json`).
  - `SKILL.md`: ID della cartella Google Drive e URL dell'artifact (`ledger_cache_v2.wasm`).

### E. Client e CLI locale
- **Browser (PWA)**: `localStorage` (`pt.conn` con URL Worker e `TOKEN`; `pt.settings` con eventuali override proxy/Finnhub; cache offline `pt.remote`, `pt.wallet`, ecc.).
- **App Android**: preferenze private cifrate con Android Keystore (backup e device transfer disabilitati) contenenti URL Worker e i due device token (`full` e `notify`).
- **CLI (`tools/wallet_balances.py`)**: legge `WALLET_API_TOKEN` e (opzionale) `WALLET_CREDIT_LIMITS` dalle variabili d'ambiente locali.
