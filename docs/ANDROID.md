# Portfolio for Android

Status as of 2026-12-02. A native Android app next to the existing PWA and brief app (it replaces
neither). It reads the same data through the same Worker, so nothing about the banks changes: the
Plaid Items and the Wallet token already in place are reused as they are, and no bank is linked again.

## 1. What it does

| Tab | Content | Source |
|---|---|---|
| Tracker (first page) | Value of the view at live prices, day change, net worth and liquidity, candle or line chart (1h, 4h, 1G, 1S; periods up to Max and "since the last contribution"; real history), indicators, markers and levels, KPIs (total P&L, XIRR, TWR vs benchmark, open and closed P&L, dividends), positions | `/snapshot`, `/labels`, `/indicators`, `/drawings`, Yahoo through `yahoo-proxy`, Coinbase, Finnhub |
| Conti | Net liquidity (USD, EUR), accounts by group with source (P, W, M), live dot, pending items and their check, credit use, transactions of an account, broken connectors with "Riconnetti" (opens the PWA), "Aggiorna ora" | `/wallet`, `/accounts/transactions` |
| Brief | Summary of the night's brief (when the brief writes it), key figures, the full brief, PDF (Android print, "Salva come PDF"), XLSX | `/brief`, `/brief/summary`, `/brief/xlsx` |
| Avvisi | History of every alert, filter by type, unread count on the tab | local |
| Settings (gear) | Theme, screenshots, notification rules, Finnhub, version and updates, paired devices, disconnect | local and `/app/devices` |

Not in the app (still in the PWA): editing indicators, markers, levels and manual accounts, renaming
accounts, linking banks and "Riconnetti" itself, the custom symbol view, the "Perdita / ES 95%" KPI
and the closed-positions table. Daily and weekly candles use daily bars for the whole history (the
PWA splits the last year at local midnight with hourly bars), so a crypto daily candle can start a
few hours off local midnight.

## 2. Security model

- **Pairing.** On first start the app asks for the Worker URL and the PWA's `TOKEN`, once. It calls
  `POST /app/pair` twice and forgets the main token:
  - a **full** device token, which opens every route the PWA uses;
  - a **notify** device token, which the Worker limits to `GET /transactions/recent`, `/wallet`,
    `/check` and `/brief/summary` (and revoking itself), for the background check.
- The Worker keeps only the SHA-256 of each device token (`PLAID_KV` key `devices`) and caches the
  list for 60 s per isolate, so a revocation takes effect within a minute.
- **Keystore.** The full token is sealed (AES-256-GCM) by an Android Keystore key that needs a strong
  biometric or the phone's PIN for every use, and is destroyed when a new fingerprint is enrolled
  (the app then asks to pair again). The notify token, the local caches (wallet, snapshot, brief) and
  the alert history are sealed by a second Keystore key that needs no user, because the background
  check runs while the app is closed.
- **Lock.** The app opens on the lock screen; it locks again after 5 minutes in the background. While
  locked the full token is not in memory.
- Backups and device transfers are disabled for the app's data; screenshots and the recents preview
  are blocked by default (setting).
- **Revoking a lost phone.** From any device with the main token:
  `curl -X POST -H "Authorization: Bearer <TOKEN>" -d '{"id":"<device id>"}' <worker>/app/devices/revoke`
  (ids from `GET /app/devices`). The PWA keeps working: its token is not affected.
- WebViews: the chart page is bundled with the app, runs with network and file access off and no
  JavaScript bridge; the brief page runs its own scripts, loads only Google Fonts, has no bridge, and
  opens links in the browser.

## 3. Notifications

A WorkManager job runs about every 15 minutes with network (Android may stretch the interval when the
phone saves battery; Samsung's battery settings "Senza restrizioni" for the app avoids it). It uses
the notify token and raises:

| Alert | Rule | Channel |
|---|---|---|
| New transaction | Every new item of `/transactions/recent` (Plaid and Wallet, stable ids). A posted Plaid transaction that replaces a pending one already notified is not notified again. The first run only records what exists. Expenses at or below the chosen amount are skipped (default: every transaction); more than 3 at once become one summary | Movimenti |
| Broken connector | Plaid reports the Item broken (login, consent expired, updates failing), Wallet fails, or a Wallet bank-synced account has not synced for 24 hours. Once per connector and day; the repair is logged in Avvisi | Connettori |
| Brief ready | The brief file in Drive changed (`/check`); with the numbers of `/brief/summary` when present | Brief |
| App update | A newer GitHub Release, checked at most every 6 hours, once per version | Aggiornamenti |

Amounts are hidden on the lock screen by default. Latency: Plaid itself refreshes transactions 1-4
times a day, so "new" means "new since Plaid's last refresh", not real time.

## 4. Code map (`android/app/src/main/kotlin/io/github/brunohp89/portfolio/`)

| Package | Content |
|---|---|
| `core` | Pure Kotlin, no Android: snapshot parser, KPI port of tracker.js (`Metrics`), bar aggregation, NYSE calendar and local time buckets |
| `data` | Worker client (OkHttp, kotlinx.serialization), models, preferences and encrypted cache |
| `security` | Keystore keys and BiometricPrompt |
| `tracker` | Market data (Yahoo through the proxy, Coinbase) and live prices (WebSockets, polling) |
| `notify` | Background check, channels, alert history |
| `update` | GitHub Releases check, download and installer |
| `ui` | Compose screens: lock and pairing, Tracker, Conti, Brief, Avvisi, Settings |
| `assets/chart` | Chart page: Lightweight Charts 5.2.1 (copy of the PWA's `lightweight-charts.js`) and `chart.js` |

## 5. Tests

- `MetricsGoldenTest`: `android/tools/golden.mjs` extracts tracker.js's own functions (xirr,
  irrStats, buildTwrBase, twrStats, benchStats, pnlParts, aggregate) and runs them on a synthetic
  snapshot (`android/tools/make_fixture.py`, invented numbers); the Kotlin port must match to 1e-9.
  When tracker.js's formulas change, regenerate `expected.json` (`node tools/golden.mjs > app/src/test/resources/golden/expected.json`
  from `android/`) and fix the port until the test passes. The workflow also runs on changes to
  tracker.js, so a drift shows up as a failed build.
- `CalendarTest`: NYSE holidays and early closes for 2026, open/closed checks, local buckets.
- `workers/portfolio-snapshot/worker.test.mjs` (`node --test workers/portfolio-snapshot/worker.test.mjs`):
  device pairing, scopes, revocation and recent transactions.

## 6. Build, signing and install

- Workflow: `.github/workflows/android.yml`. Runs on every push that touches `android/`, `tracker.js`
  or the workflow, on any branch, and on demand. Unit tests first, then the APK; Kotlin errors appear
  as annotations on the commit.
- Every run attaches the APK to the run (Artifacts, 14 days). On `main`, with the signing secrets set,
  it also creates the release `android-v<run number>`; the app offers it in the Tracker tab and in
  Settings, and installs it with Android's confirmation.
- `versionCode` is the workflow run number, so each build installs over the previous one.
- Signing secrets (repository secrets): `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
  `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`. Keep a copy of the keystore and its password outside
  GitHub: without the same key Android refuses an update.
- Versions in use (latest stable on 2026-12-02): Gradle 9.9.3, Android Gradle Plugin 9.5.3, Kotlin
  2.4.21, Compose BOM 2026.11.01, compileSdk 37.2, targetSdk 37, minSdk 31; OkHttp 5.5.1,
  kotlinx.serialization 1.13.0, coroutines 1.11.0, WorkManager 2.12.0, Biometric 1.1.0.

## 7. Brief summary (plugin change)

`docs/android/brief-plugin/` holds `brief_summary.py` and the SKILL.md step that writes
`portfolio_brief_summary.json` to the Drive folder. The plugin lives in claude.ai, so the change is
installed by hand (see the README there). Until then the Brief tab shows the full brief and the
numbers from the tracker snapshot.
