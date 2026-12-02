# Portfolio for Android: plan and status

Status as of 2026-12-02. A native Android app next to the existing PWA and brief app (it replaces
neither). It reads the same data through the same Worker, so nothing about the banks changes: the
Plaid Items and the Wallet token already in place are reused as they are, and no bank is linked again.

## 1. Decisions

| Topic | Decision | Why |
|---|---|---|
| Stack | Kotlin, Jetpack Compose, Material 3, single activity | Current standard for native Android UI |
| Backend | The existing Worker `portfolio-snapshot` (`/snapshot`, `/wallet`, `/brief`, `/accounts/*`, `/drawings`, `/indicators`), plus new routes for notifications | One source of truth for both apps; bank credentials stay server side |
| Banks | Reuse the linked Plaid Items and Wallet as they are | No new Plaid login. Webhooks are attached to existing Items from the Worker (`/item/webhook/update`, to be verified against Plaid's docs when step 5 starts) |
| First page | Tracker: live value, views, candle chart with indicators and drawings, KPIs, positions | Requested |
| Chart | Lightweight Charts (the library the PWA already ships) inside a WebView embedded in the native screen | Keeps candles, indicators and drawing tools identical to the PWA; no native library matches it |
| Brief | Native summary (key figures, short text) plus the full `portfolio_brief.html` in a WebView, PDF and XLSX | Requested as a section of the app |
| Unlock | BiometricPrompt (strong biometrics, device PIN as fallback) with a CryptoObject: the Worker token is encrypted by an Android Keystore key that requires authentication | Without a valid fingerprint the token cannot be decrypted; the lock is not just a screen |
| Push | Firebase Cloud Messaging, sent by the Worker (FCM HTTP v1, service-account JWT like the Drive one) | Free; the Worker already signs RS256 JWTs |
| Build | GitHub Actions on every push touching `android/` | No Android Studio needed |
| Install and updates | Signed APK on GitHub Releases, installed and updated with Obtainium | Personal app; no Play Store |

## 2. Design: Graphite

Dark by default, light available; Android dynamic color off so gains and losses always keep the same
colors. Inter with tabular figures. Bottom bar: Tracker, Conti, Brief, Avvisi.

| Token | Dark | Light |
|---|---|---|
| Background | `#0F1115` | `#F5F6F8` |
| Surface | `#171A20` | `#FFFFFF` |
| Surface high | `#1E222A` | `#EEF0F3` |
| Outline | `#2A2F38` | `#E1E4E9` |
| Text | `#E8EAEE` | `#15181D` |
| Text muted | `#9BA2AE` | `#5B6270` |
| Accent | `#8FB0EA` | `#2D5BB5` |
| Up | `#5CC197` | `#18794E` |
| Down | `#EE8A78` | `#C0392B` |
| Warn (action needed) | `#E3B65E` | `#8A5A00` |

Text contrast is between 5.0:1 and 9.2:1 on its surface in both themes (WCAG AA needs 4.5:1).
Every change also carries its sign (+ or −), so color is never the only cue. Code:
`android/app/src/main/kotlin/.../ui/theme/`.

## 3. Steps

| # | Step | Status |
|---|---|---|
| 1 | Project skeleton, Graphite theme, 4-tab navigation, CI build, signed releases | done, waiting for the signing secrets |
| 2 | Fingerprint unlock, Worker connection (URL + token in the Keystore), Conti screen from `/wallet` with transactions | next |
| 3 | Tracker: snapshot, live prices (Coinbase WS, Finnhub, Yahoo proxy), KPIs, chart in WebView, positions | |
| 4 | Brief section: `/brief` in a WebView, native summary (needs a small summary JSON from the brief plugin) | |
| 5 | Notification backend in the Worker: D1 (devices, seen transactions, alert log), FCM sender, Plaid webhooks on the existing Items, Cron Trigger for Wallet, stale syncs and a missing brief | |
| 6 | Notifications in the app: FCM, one Android channel per type, Avvisi screen, rules screen | |
| 7 | "Riconnetti" from the app with the Plaid Link Android SDK (update mode, only for a login that expired on its own) | |

Calculations (XIRR, TWR, expected shortfall) are ported from `tracker.js` to Kotlin with golden tests:
the same snapshot goes through `tracker.js` in Node and through the Kotlin code, and the results must
match to the cent.

## 4. Build, signing and install

- Workflow: `.github/workflows/android.yml`. Runs on every push that touches `android/` or the
  workflow, on any branch, and on demand (Actions > Android > Run workflow).
- Every run attaches the APK to the run (Artifacts, kept 14 days). On `main`, with the signing secrets
  set, it also creates the release `android-v<run number>`.
- `versionCode` is the workflow run number, so each build installs over the previous one.
- Signing secrets (repository secrets): `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
  `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`. The keystore never enters the repository
  (`*.jks` is ignored). Keep a copy of it and of its password outside GitHub: without the same key
  Android refuses an update, and the app has to be uninstalled (losing its local data) and installed again.
- Without the secrets the workflow builds a debug APK (application id `io.github.brunohp89.portfolio.debug`),
  signed with a throwaway key: fine to try once, but it cannot update itself.
- Versions in use (latest stable on 2026-12-02): Gradle 9.9.3, Android Gradle Plugin 9.5.3, Kotlin 2.4.21,
  Compose BOM 2026.11.01, compileSdk 37.2 (Compose 1.13 requires it), targetSdk 37, minSdk 31.
- Local build (optional, any OS with JDK 21 and the Android SDK): `cd android && ./gradlew assembleDebug`.
