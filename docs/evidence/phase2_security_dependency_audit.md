# Phase 2 — Security Hardening (`S1`–`S3`) & Dependency Hygiene (`D1`–`D3`) Audit

**Date:** `2026-12-16`
**Worktree / Branch:** `D:\projects and VS\projects\buds-ble-lab-omega` (`feat/horus-omega`, base commit `5fc647f`, recovery baseline `a491e30`)
**Scope:** Strictly Phase 2 (`S1`, `S2`, `S3`, `D1`, `D2`, `D3`). Out-of-scope modules (`TransparencyMonitorEngine.kt`, Latency Lab, Rust/Python DSP math, JNI, `jniLibs/*/libhorus_dsp.so`, original `buds-ble-lab`) were NOT modified.

---

## 1. Security Delta Audit (`S1`–`S3`)

### `S1` — Network Security, Redirect Safety & Backup Exclusions
- **Baseline Already Present on `5fc647f`:**
  - `AndroidManifest.xml`: `android:allowBackup="false"`, `android:networkSecurityConfig="@xml/network_security_config"`, zero blanket `usesCleartextTraffic="true"`.
  - `res/xml/network_security_config.xml`: global `<base-config cleartextTrafficPermitted="false">` (HTTPS-only default) with strictly scoped `<domain-config cleartextTrafficPermitted="true">` limited to `localhost`, `127.0.0.1`, `10.0.2.2`, `iptv.local`, `xtream.local`, `m3u.local`, `lan`, and `home.arpa`.
  - `EarbudsImagePersistence.kt` & `EarbudsImageResolver.kt`: HTTPS-only + `instanceFollowRedirects = false`.
- **Remaining Gaps Found & Fixed (Commit `4d74159`):**
  1. `res/xml/data_extraction_rules.xml`: added `<exclude domain="database" path="." />` under both `<cloud-backup>` and `<device-transfer>` so Room IPTV catalog DB (`horus_iptv_catalog.db`, which can store credentialed Xtream stream URLs) is excluded alongside `sharedpref` and `file/datastore/`.
  2. `res/xml/backup_rules.xml` + `AndroidManifest.xml`: added `android:fullBackupContent="@xml/backup_rules"` (excluding `sharedpref`, `database`, `file/datastore/`) for API 28–30 (`minSdk = 28`) completeness.
  3. `HorusIptvScreenState.kt` (`IptvNetworkHelper.fetchM3uText`) & `XtreamCodesClient.kt` (`defaultHttpGet`): replaced `instanceFollowRedirects = true` with `instanceFollowRedirects = false` + bounded (max 3 hops) `IptvNetworkHelper.resolveSafeRedirect(...)` validating every hop via `HorusIptvParser.isSafeStreamUrl` and rejecting **HTTPS → HTTP protocol downgrades** and unsafe schemes (`file://`, etc.).

### `S2` — Privacy & Log Redaction (`Bluetooth MAC`, Credentials, Private URLs)
- **Baseline Already Present on `5fc647f`:**
  - `HorusLog.redactSecrets` already masked `username`/`password`/`token`/`secret`/`authorization`, `Bearer`, Xtream `/live|movie|series/<user>/<pass>/`, and MAC addresses.
  - `BluetoothAutoDetectMonitor.kt`, `SupportBundleRecorder.kt`, and `DashboardScreen.kt` already masked MACs via `BluetoothMacMasker.mask(...)`.
  - Zero raw audio PCM logged anywhere in `app` or `earbuds-core`.
- **Remaining Gaps Found & Fixed:**
  1. `HorusLog.kt`: extended `redactSecrets` to redact URL userinfo (`https://user:pass@host` → `https://[REDACTED]@host`) and `pass=`/`auth=`/`key=` query/key-value secrets.
  2. `HorusIptvScreenState.kt` & `XtreamCodesClient.kt`: caught `IOException` inside `fetchM3uText` and `defaultHttpGet` and rethrew with `HorusLog.redactSecrets(...)` so Java `FileNotFoundException` / `HttpURLConnection` messages cannot leak credentialed URLs.
  3. `MainActivity.kt` & `HorusBoosterForegroundService.kt`: routed error messages through `HorusLog.redactSecrets(...)` and gated raw `Throwable` stack traces behind `BuildConfig.DEBUG`.
  4. `HorusSettingsScreen.kt:457`: masked opt-in feedback Bluetooth address via `BluetoothMacMasker.mask(selectedDeviceAddress)`.
  5. `HorusSecurityAuditTest.kt`: added static source scan over `app/src/main` & `earbuds-core/src/main` failing if any `Log.*` call emits raw `xtreamPass`/`xtreamPassword`/`selectedDeviceAddress`/`device.address`.

### `S3` — Component Export, Intent & Permission Hygiene
- **Merged Debug Manifest Audit (`app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml`):**
  - `HorusAudioService`, `HorusBoosterForegroundService`, `QuickBoostOverlayService`, `InitializationProvider`: `android:exported="false"`.
  - `HorusMediaNotificationListener`: `exported="true"` guarded by `BIND_NOTIFICATION_LISTENER_SERVICE`.
  - `HorusTileService`: `exported="true"` guarded by `BIND_QUICK_SETTINGS_TILE`.
  - `HorusPlaybackService`: `exported="true"` (required by Media3 `MediaSessionService` for SystemUI/Bluetooth AVRCP media controls).
  - `QuickPanelActivity`: `exported="true"` (required by `res/xml/shortcuts.xml`, Tile, and Widget `ACTION_QUICK_PANEL`; reads no untrusted extras).
  - `ExternalPlayerActivity`: `exported="true"` for `ACTION_VIEW` `audio/*` (`content://`/`file://`), validated by `ExternalAudioIntentResolver.resolve(...)` blocking path traversal (`..`), private `/data/data`, `/proc/`, `javascript:`, and `data:`.
  - `HorusDebugVerificationReceiver`: strictly isolated in `app/src/debug/AndroidManifest.xml` + `if (!BuildConfig.DEBUG) return` (never packaged in Release APKs).
  - `MainActivity` debug transparency extras (`EXTRA_START_TRANSPARENCY`, `EXTRA_NS_ENABLED`, `EXTRA_AEC_ENABLED`): strictly gated behind `BuildConfig.DEBUG`, verified by `HorusSecurityAuditTest`.
  - `BLUETOOTH_SCAN`: declares `android:usesPermissionFlags="neverForLocation"` (verified by test).

---

## 2. Dependency Hygiene Audit (`D1`–`D3`)

### `D1` — Deprecated `androidx.security:security-crypto:1.1.0` (`EncryptedSharedPreferences` / `MasterKey`)
- **Current Status:** Pinned to stable `1.1.0` (upgraded from `1.1.0-alpha06` in `6f79f4c`), isolated behind `interface IptvCredentialStore` in `IptvCredentialVault.kt` with `EncryptedIptvCredentialStore` (production) and `InMemoryIptvCredentialStore` (tests) + contract tests in `IptvCredentialVaultTest.kt`.
- **Decision (Safest Option — Zero Unverified Crypto Rewrite):**
  - Retain `security-crypto:1.1.0` strictly as an **interim stable boundary** behind `IptvCredentialStore` in Phase 2 rather than writing custom `Cipher`/Keystore plumbing or introducing new Tink Maven dependencies mid-stabilization.
  - **Concrete Deferred Migration Plan (Target: Post-MVP / Dedicated Crypto Track):**
    1. Add official Google Tink Android (`com.google.crypto.tink:tink-android`) backed by Android Keystore (`AndroidKeysetManager` with `AES256_GCM` AEAD keyset stored in private prefs, master key URI `android-keystore://horus_iptv_master_key`).
    2. Implement `TinkDataStoreIptvCredentialStore : IptvCredentialStore` storing a single encrypted JSON blob in Jetpack DataStore (`horus_iptv_credentials_v2.pb`, already excluded in `data_extraction_rules.xml` & `backup_rules.xml`).
    3. Add deterministic one-time migration on first `load()`: if v2 store is empty and legacy `horus_iptv_credentials_encrypted` exists, read once via legacy `EncryptedIptvCredentialStore`, write to v2 Tink store, verify round-trip decrypt, then wipe legacy file.
    4. Remove `androidx.security:security-crypto` dependency only after instrumented upgrade tests confirm zero credential loss across API 28–36.

### `D2` — Rust Workspace Dependencies (`desktop/horus-desktop`)
- `horus-dsp`, `horus-core`, `horus-ui`: **0 external third-party crates** (pure Rust `std` workspace).
- Vulnerability surface: **0 CVEs**, 0 outdated crates.

### `D3` — Python & Android Dependencies
- **Python (`pyproject.toml`):**
  - Declared: `bleak>=0.22.0,<4.0.0` (installed `3.1.0`), `rich>=13.7.0,<16.0.0` (installed `15.0.0`).
  - `pip-audit` check (`bleak==3.1.0`, `rich==15.0.0`, `markdown-it-py==4.3.0`, `pygments==2.21.0`): **`Exit 0` — `No known vulnerabilities found`**.
- **Android (`android/HorusAudioCompanion/app/build.gradle.kts` & root `build.gradle.kts`):**
  - Safe pinned stack verified compatible with AGP `8.7.2` + Kotlin `2.1.20` + KSP `2.1.20-1.0.32` + Compose BOM `2024.10.01`:
    `core-ktx:1.15.0`, `activity-compose:1.9.3`, `lifecycle:2.8.7`, `coroutines:1.10.2`, `hilt:2.54`, `datastore:1.1.1`, `room:2.6.1`, `security-crypto:1.1.0`, `work:2.10.0`, `glance:1.1.1`, `media3:1.5.1`, `coil:2.7.0`.
  - **Explicitly Deferred Major / High-Risk Upgrades (Documented, Not Forced):**
    - `AGP 8.7.2 -> 9.x` (Gradle/Kotlin/Compose toolchain migration).
    - `Room 2.6.1 -> 2.7+` (KSP & schema migration verification).
    - `Media3 1.5.1 -> 1.6+` (player/session API changes).
    - `security-crypto:1.1.0 -> Tink Android` (tracked under `D1` migration plan above).
