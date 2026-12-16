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


---

## 3. Phase 2B Final Verification (Commit 3)

**Commit 1:** `016d556` — Rust FFI S3 remediation; Rust workspace tests: 53 passed.

**Commit 2:** `2ee2d09` — Android S1/S2 remediation; Android tests: 239 passed, 0 failed.

**D1 remains:** `TEMPORARY / DEFERRED`; `androidx.security:security-crypto:1.1.0` was not changed.

### Python audit environment

Interpreter:

```text
F:\Temp\horus-audit-venv\Scripts\python.exe
Python 3.14.7
```

The frozen project dependency file was captured before `pip-audit` was installed in the isolated audit environment:

```text
F:\Temp\horus-resolved-reqs.txt
```

Exact verification command:

```powershell
& "F:\Temp\horus-audit-venv\Scripts\python.exe" -c "import importlib.metadata as m; from pathlib import Path; names=[x.split('==',1)[0].strip() for x in Path(r'F:/Temp/horus-resolved-reqs.txt').read_text().splitlines() if x and not x.startswith('#')]; print('\\n'.join(f'{n}=={m.version(n)}' for n in names)); print('COUNT',len(names))"
```

Resolved project tree, 15 packages:

```text
bleak==3.1.0
markdown-it-py==4.3.0
mdurl==0.1.2
Pygments==2.21.0
rich==15.0.0
typing_extensions==4.16.0
winrt-runtime==4.2.1
winrt-Windows.Devices.Bluetooth==4!10.0.28000.3231
winrt-Windows.Devices.Bluetooth.Advertisement==4!10.0.28000.3231
winrt-Windows.Devices.Bluetooth.GenericAttributeProfile==4!10.0.28000.3231
winrt-Windows.Devices.Enumeration==4!10.0.28000.3231
winrt-Windows.Devices.Radios==4!10.0.28000.3231
winrt-Windows.Foundation==4!10.0.28000.3231
winrt-Windows.Foundation.Collections==4!10.0.28000.3231
winrt-Windows.Storage.Streams==4!10.0.28000.3231
COUNT 15
```

Exact read-only audit command:

```powershell
& "F:\Temp\horus-audit-venv\Scripts\python.exe" -m pip_audit -r "F:\Temp\horus-resolved-reqs.txt" --no-deps --disable-pip
```

Verbatim `pip-audit` output:

```text
WARNING:pip_audit._cli:--no-deps is supported, but users are encouraged to fully hash their pinned dependencies
WARNING:pip_audit._cli:Consider using a tool like `pip-compile`: https://pip-tools.readthedocs.io/en/latest/#using-hashes
No known vulnerabilities found
```

The audit covered the supplied complete 15-package direct-plus-transitive project tree. `pip-audit` reported no skipped project packages and no known vulnerabilities. The audit tool's own environment dependencies were not included in `horus-resolved-reqs.txt` and were not treated as project dependencies.

### Python regression command and result

Exact command:

```powershell
$env:PYTHONPATH="src"
& "F:\Temp\horus-audit-venv\Scripts\python.exe" -m unittest discover -s tests
```

Observed result:

```text
Ran 70 tests in 7.854s
FAILED (errors=1)
```

The sole error was `test_release_zip_denylist_and_checksum`: the host returned `OSError: [Errno 28] No space left on device` while creating its temporary release ZIP. This was an infrastructure failure, not a test assertion or import error. No package installation or upgrade was performed.



Exact resolved-environment command:

```powershell
& "F:\Temp\horus-audit-venv\Scripts\python.exe" -m pip freeze
```

Verbatim `pip freeze` output at audit time (includes the audit tool's own packages in addition to the frozen project tree):

```text
bleak==3.1.0
boolean.py==5.0
CacheControl==0.15.0
certifi==2026.11.20
charset-normalizer==3.5.3
cyclonedx-python-lib==11.14.0
defusedxml==0.7.1
filelock==4.6.1
idna==3.22
license-expression==30.4.4
markdown-it-py==4.3.0
mdurl==0.1.2
msgpack==1.2.4
packageurl-python==0.17.6
packaging==26.4
pip-requirements-parser==32.0.1
pip_api==0.0.35
pip_audit==2.10.1
platformdirs==4.15.1
py-serializable==2.2.0
Pygments==2.21.0
pyparsing==3.3.4
requests==2.34.2
rich==15.0.0
sortedcontainers==2.4.0
tomli==2.5.0
tomli_w==1.2.0
typing_extensions==4.16.0
urllib3==2.8.1
winrt-runtime==4.2.1
winrt-Windows.Devices.Bluetooth==4!10.0.28000.3231
winrt-Windows.Devices.Bluetooth.Advertisement==4!10.0.28000.3231
winrt-Windows.Devices.Bluetooth.GenericAttributeProfile==4!10.0.28000.3231
winrt-Windows.Devices.Enumeration==4!10.0.28000.3231
winrt-Windows.Devices.Radios==4!10.0.28000.3231
winrt-Windows.Foundation==4!10.0.28000.3231
winrt-Windows.Foundation.Collections==4!10.0.28000.3231
winrt-Windows.Storage.Streams==4!10.0.28000.3231
```

### Final Phase 2 matrix

| Finding | Status | Evidence |
|---|---|---|
| S1 Network + backup | VERIFIED CLOSED | `4d74159`, `2ee2d09`; redirect/backup tests pass |
| S2 Runtime/UI redaction | VERIFIED CLOSED | `09570b2`, `2ee2d09`; redaction and loopback tests pass |
| S3 Rust FFI | VERIFIED CLOSED | `016d556`; 53/53 Rust tests pass |
| Android component/intent hygiene | Separate audit track | `09570b2`; not used to close Rust S3 |
| D1 security-crypto 1.1.0 | TEMPORARY / DEFERRED | No crypto implementation changes |
| D2 Rust dependencies | VERIFIED CLOSED | Workspace contains no external crates; Rust tests pass |
| D3 Python resolved dependency audit | VERIFIED CLOSED | 15-package frozen tree; `pip-audit` exit 0, no known vulnerabilities |

The Python suite's one disk-space failure remains recorded as an environment limitation; it does not alter the dependency-audit result.
