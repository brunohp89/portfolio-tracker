# Portfolio for Android

Status as of 2026-12-02. A native Android app next to the existing PWA and brief app (it replaces
neither). It reads the same data through the same Worker, so nothing about the banks changes: the
Plaid Items and the Wallet token already in place are reused as they are, and no bank is linked again.

## 1. What it does

| Tab | Content | Source |
|---|---|---|
| Tracker (first page) | Value of the view (all, broker, crypto, or a custom set of symbols) at live prices, day change, net worth and liquidity, candle or line chart (1h, 4h, 1G, 1S; periods up to Max and "since the last contribution"; real history; $, % and log scale; deposits, withdrawals and trades on the chart), indicators (add and remove, as in the PWA), markers and levels (add, erase, clear the view), ruler, KPIs (total P&L with its parts, XIRR, TWR vs benchmark, "Perdita / ES 95%"), positions (sort by value, day or P&L), closed positions | `/snapshot`, `/labels`, `/indicators`, `/drawings`, Yahoo through `yahoo-proxy`, Coinbase, Finnhub |
| Conti | Net liquidity (USD, EUR), accounts by group with bank logo and source (P, W, M), live dot, pending items and their check, credit use, transactions of an account, rename an account, manual accounts (add, edit, delete), Plaid: linked banks with their state, "Riconnetti", link a new bank, institution search; "Aggiorna ora" | `/wallet`, `/accounts/transactions`, `/accounts/manual`, `/accounts/rename`, `/institutions/logos`, `/plaid/*` |
| Brief | The brief one to one, drawn natively: the KPI cards (USD and EUR), every paragraph, stats list and table of every section with all columns (sortable, scrolled sideways), the folded tables, the world map of country exposure (tap a country), the calendar back to the start, and the charts drawn by the app; from the `page` and data of `portfolio_brief_data.json`. The HTML brief when that file is missing. PDF (Android print), XLSX | `/brief/data`, `/brief`, `/brief/summary`, `/brief/xlsx` |
| Avvisi | History of every alert, filter by type, unread count on the tab | local |
| Settings (gear) | Theme, screenshots, notification rules, Finnhub, time zone, Yahoo proxy and Finnhub key overrides, polling interval, refresh and export the snapshot, version and updates, paired devices, disconnect | local and `/app/devices` |

Bank logos: for Plaid banks the Worker asks Plaid for the institution's logo and color
(`/institutions/get_by_id`); for Wallet and manual accounts it matches the account name against the
institution names, and a long press on the avatar picks the bank by hand. Accounts without a logo
show their initials.

Plaid Link in the app uses Plaid's Android SDK, which needs the app's package name allowed in the
Plaid Dashboard (API settings, "Allowed Android package names"): `io.github.brunohp89.portfolio`
for the signed release, `io.github.brunohp89.portfolio.debug` for debug builds. Without it Plaid
refuses the link token and the app says so.

Startup: the Tracker opens on the cached snapshot and the last prices of the previous session
(source "ultimo noto" in the positions, with today's day references when saved the same day), then
asks in this order: Yahoo quotes, Coinbase and Finnhub WebSockets and the day references, the chart's
history, the expected shortfall's year of closes; the Worker calls (labels, indicators, drawings,
snapshot) go in parallel. A snapshot that has not changed keeps the running prices and chart. The
chart always opens on daily candles over the last 3 months (the PWA too). Daily and weekly candles: each
symbol's daily history since 2015 is kept on the phone (encrypted cache, gzipped, file names hashed,
a few MB in all; complete days only, older than 2 days), so the chart is drawn at once from it and
again after downloading only the last week; if that week disagrees with the kept days (a split) the
whole history is downloaded again. Symbols no longer held are dropped. Hourly candles are downloaded
as before.

Position page (tap a position in the Tracker): the symbol's price chart (1h, 4h, 1G, 1S; periods;
candles or line; the shared indicators; the symbol's trades; the average cost as a dashed line), price
and day change, change over the period, the position (quantity, value, average cost, cost, open P&L,
today's P&L, closed P&L, dividends and interest, total P&L, weight, account, class), 52-week high and
low with the distance from the high, and the trades (first purchase, latest 8). For stocks, from Finnhub's
free plan with the snapshot's key (not with Finnhub off): company (industry, country and exchange,
market cap, listing date, website), key metrics (P/E, EPS, beta, dividend yield, 3-month to 1-year
returns), next earnings with estimates, analysts' ratings of the last month, and up to 10 news of
the last week that name the ticker or the company. Crypto: Finnhub's crypto news in general. The snapshot has no crypto trades: BTC and ETH show
their crypto flows as purchases, with the coin quantity from the flows' 4th field (written by the
brief plugin since 0.14.1, `build_tracker.py`; older snapshots show the amount only). ETFs and
mutual funds: none (no profile on the free plan). Cached in memory for 30 minutes.

Broker view: under the value, the interest accrued on the CDs and not yet paid (value over face, CDs
being quoted at par, as of the snapshot's date: the same figure as the brief's "accrued_cd") and the
total the broker's own app shows, which carries the CDs at face.

Not in the app (still in the PWA): importing a snapshot from a file and copying the Worker's code,
which only make sense on a computer. Daily and weekly candles use daily bars for the whole history
(the PWA splits the last year at local midnight with hourly bars), so a crypto daily candle can start
a few hours off local midnight.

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
- WebViews: only the HTML brief (the fallback when the brief data is missing) runs in one: it runs
  its own scripts, loads only Google Fonts, has no bridge, and opens links in the browser. The
  Tracker's chart is native.

## 3. Notifications

A WorkManager job runs about every 15 minutes with network (Android may stretch the interval when the
phone saves battery; Samsung's battery settings "Senza restrizioni" for the app avoids it). It uses
the notify token and raises:

| Alert | Rule | Channel |
|---|---|---|
| New transaction | Every new item of `/transactions/recent` (Plaid and Wallet, stable ids). A posted Plaid transaction that replaces a pending one already notified is not notified again. The first run only records what exists. Expenses at or below the chosen amount are skipped (default: every transaction); more than 3 at once become one summary | Movimenti |
| Broken connector | Plaid reports the Item broken (login, consent expired, updates failing), Wallet fails, or a Wallet bank-synced account has not synced for 24 hours. Once per connector and day; the repair is logged in Avvisi | Connettori |
| Daily portfolio value | Once a day, at the first check after 16:10 New York time: the portfolio at Yahoo's latest prices (crypto included, through the snapshot's proxy), the day's change and the net worth. Reads `/snapshot` and `/wallet` with the notify token | Valore giornaliero |
| Brief ready | The brief file in Drive changed (`/check`); with the numbers of `/brief/summary` when present | Brief |
| App update | A newer GitHub Release, checked at most every 6 hours, once per version | Aggiornamenti |

Amounts are hidden on the lock screen by default. Latency: Plaid itself refreshes transactions 1-4
times a day, so "new" means "new since Plaid's last refresh", not real time.

## 4. Code map (`android/app/src/main/kotlin/io/github/brunohp89/portfolio/`)

| Package | Content |
|---|---|
| `core` | Pure Kotlin, no Android: snapshot parser, KPI port of tracker.js (`Metrics`), expected shortfall (`Risk`), bar aggregation, NYSE calendar and local time buckets |
| `data` | Worker client (OkHttp, kotlinx.serialization), models, preferences and encrypted cache |
| `security` | Keystore keys and BiometricPrompt |
| `tracker` | Market data (Yahoo through the proxy, Coinbase) and live prices (WebSockets, polling) |
| `notify` | Background check, channels, alert history |
| `update` | GitHub Releases check, download and installer |
| `ui` | Compose screens: lock and pairing, Tracker (its chart drawn natively in `ui/tracker/NativeChart.kt`: candles or line, $/%/log, indicators, markers, levels, deposits, trades, extra lines, ruler, pan and pinch), Conti (with Plaid Link and editors), Brief (native sections and charts in `ui/charts`), Avvisi, Settings |

## 5. Tests

- `MetricsGoldenTest`: `android/tools/golden.mjs` extracts tracker.js's own functions (xirr,
  irrStats, buildTwrBase, twrStats, benchStats, pnlParts, aggregate, esReturns, esStats) and runs them on a synthetic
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

## 7. Brief data (plugin change)

`docs/android/brief-plugin/` holds `brief_data.py` (every section of the brief as JSON, written to
`portfolio_brief_data.json`), `brief_summary.py` (the short summary for the notification, written to
`portfolio_brief_summary.json`) and the SKILL.md step that writes both to the Drive folder. The plugin
lives in claude.ai, so the change is installed by hand (see the README there). Until then the Brief
tab shows the HTML brief, or the last `portfolio_brief_data.json` in the folder if one is there.
