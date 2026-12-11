# HORUS Audio Suite 9.0.0 — Phase 0 Device & Repository Baseline

- **Captured at:** 2026-12-11
- **Repository root:** `D:\projects and VS\projects\buds-ble-lab`
- **Branch:** `main`
- **Version (`VERSION`):** `9.0.0`

## 1. Authorized Physical Android Device (ADB Preflight)

Targeted explicitly with `adb -s qwwkus4tca9xvwj7`:

| Property | Measured Value |
|---|---|
| Serial / Transport | `qwwkus4tca9xvwj7` (`transport_id:8`, authorized) |
| Manufacturer / Model | `Xiaomi` / `23117RA68G` (Redmi Note 13 Pro) |
| Device / Product | `emerald` / `emerald_global` |
| Android Release / SDK | Android `16` / API `36` |
| ROM / HyperOS | `OS3.0.308.0.WNFMIXM` (`OS3.0`) |
| Primary ABI | `arm64-v8a` |
| Build Fingerprint | `Redmi/emerald_global/emerald:16/BP2A.250605.031.A3/OS3.0.308.0.WNFMIXM:user/release-keys` |
| Installed HORUS Package | `com.horus.audiocompanion` (`versionName=9.0.0`, `versionCode=90000`, `minSdk=28`, `targetSdk=35`) |
| Battery Optimization (Doze Whitelist) | `NOT_WHITELISTED` (`dumpsys deviceidle whitelist` has no `horus` entry) |
| Runtime Permissions (`com.horus.audiocompanion`) | `POST_NOTIFICATIONS=granted`, `READ_MEDIA_AUDIO=granted`, `READ_MEDIA_VIDEO=granted`, `READ_MEDIA_VISUAL_USER_SELECTED=granted`, `RECORD_AUDIO=granted`, `BLUETOOTH_CONNECT=granted`, `BLUETOOTH_SCAN=granted`, `MODIFY_AUDIO_SETTINGS=granted` |
| Relevant Installed Media / Reference Apps | `com.google.android.youtube`, `com.spotify.music`, `com.android.chrome`, `com.mxtech.videoplayer.pro`, `audio.volumebooster.pro` |
| Not Installed on Phone | VLC (`org.videolan.vlc`), Shizuku (`moe.shizuku.privileged.api`) |

## 2. Connected / Paired Bluetooth Earbuds Baseline

From sanitized live dump (`docs/evidence/boost/bt_dump_baseline.txt`):

| Field | Measured Value |
|---|---|
| Device Name | `Redmi Buds 4 Lite` (`M2231E1`) |
| Sanitized Address | `XX:XX:XX:XX:6B:DE` |
| Connection State at Preflight | `STATE_DISCONNECTED` (paired; human action required to physically connect earbuds for A2DP/BLE live captures) |
| Fast Pair Model ID / SDP | `0x08C750` / `0B:02B0:042C` / `0xFE2C` |
| Profiles | `A2DP:103` (SBC), `HFP:0107:1F3F`, `AvrcpController:0106:0003` |
| `persist.bluetooth.btsnooplogmode` | Empty (disabled — `NEEDS_HUMAN` to enable in Developer Options for Classic HCI snoop) |

## 3. Live AudioFlinger Session-0 Baseline (Critical Finding)

From sanitized live dump (`docs/evidence/boost/flinger_dump_baseline.txt`):

- Primary MIXER output thread `AudioOut_D` (`48000 Hz`, `1024 frames`, `AUDIO_FORMAT_PCM_FLOAT`) already hosts **two OEM effects on Session 0**:
  - `Effect ID 11`: **`MiSound`** (`UUID 5b8e36a5-144a-4c38-b1d7-0002a5d5c51b`, `MiSound Audio Effect`, `Enabled=n`)
  - `Effect ID 19`: **`DAP`** (`UUID 9d4921da-8225-4f29-aefa-39537a04bcaa`, `Dolby Laboratories`, **`Enabled=y`**)
- Other output threads (`AudioOut_15`, `AudioOut_1D`, `AudioOut_25`, `AudioOut_2D`) had `0 Effect Chains` at idle baseline.
- Note on `D:\horus_logs`: only contained `android_ver.txt` (10 bytes); `audio_dump.txt`, `flinger_dump.txt`, and `bt_dump.txt` were absent there, so fresh sanitized baseline dumps were captured directly from `qwwkus4tca9xvwj7` into `docs/evidence/boost/{audio_dump_baseline.txt,flinger_dump_baseline.txt,bt_dump_baseline.txt}`.

## 4. Baseline Test & Toolchain Inventory

| Suite / Tool | Baseline Result | Evidence File |
|---|---|---|
| Rust `cargo fmt --check` | `PASS` (exit 0) | `docs/evidence/tests/rust_baseline.txt` |
| Rust `cargo test --workspace --offline` | `36/36 PASS` (`14 horus-core` + `22 horus-dsp`) | `docs/evidence/tests/rust_baseline.txt` |
| Python unit suite (excluding `test_release_zip_denylist_and_checksum`) | `58/58 PASS` (`52` + `6` in `test_safety.py`) | `docs/evidence/tests/python_baseline.txt` |
| Python `test_safety.test_release_zip_denylist_and_checksum` | `FAILED(timeout/bloat)`: `scripts/package_release.py` omits `"dist"` (173 MB) from `EXCLUDE_DIRS` (to be fixed in Phase 7) | `scripts/package_release.py` |
| Android `:app:lintDebug` | `0 errors` (verified prior to Phase 0; zero code changes since) | Prior Phase 11/10 gate |
| Android `:app:assembleDebug` | `PASS` (installed on `qwwkus4tca9xvwj7` via `adb install -r` -> `Success`) | `app-debug.apk` |
| Android `:app:testDebugUnitTest` | `153/154 PASS` (1 host timing failure: `HorusPerformanceBenchmarkTest` `5.55 ms` vs `2.0 ms` budget on throttled Windows JVM) | Recorded honestly |
| WiX Toolset CLI | Present: `C:\Program Files\WiX Toolset v7.0\bin\wix.exe` | Verified on host |
| nFPM | Present: `F:\Android\Tools\nfpm\nfpm.exe` (`v2.37.1`) | Verified on host |
| `tshark` | Absent on host (Wireshark manual filter guidance will be documented) | Verified on host |
| Android Release Keystore | Absent (`KEYSTORE_FILES=0`) — signed APK/AAB will stop at `NEEDS_HUMAN` | Verified on host |
