# HORUS Audio Suite — Verification & Device Test Matrix (`v9.0.0`)

**Generated:** 2026-12-09  
**Branch:** `work/horus-next-integration-2026-12-08`  
**Honesty Rule:** Every automated test count below comes from real command execution in this workspace. Any physical Android device test not executed against a connected ADB device is explicitly marked `NEEDS_DEVICE`.

---

## 1. Automated Verification Matrix (Executed & Verified Locally)

| Test Suite | Command | Result | Scope Verified |
|---|---|---|---|
| **Android JVM Unit Tests** | `gradlew --no-daemon --max-workers=1 testDebugUnitTest --rerun-tasks` | **PASS (110/110, 0 failures, 34 suites)** | P0 Honesty (`PENDING -> APPLIED/FAILED`), Permissions/MediaStore/Android 14 partial access, Arabic normalization (`أحمد==احمد`, `مدرسة==مدرسه`, `كِتَاب==كتاب`), AudioFocus & `ACTION_AUDIO_BECOMING_NOISY`, 3-Tier `HorusVolumeBoostEngine`, 8 Safety Guards, Xtream Codes loopback HTTP API & 7-case M3U fuzzing, `ExternalPlayerActivity` URI/routing, Fast Pair official spec vectors + `earbuds_catalog.json` honesty, `HorusAdaptiveLayout` & `HorusSettingsBackupCodec` |
| **Android Lint** | `gradlew --no-daemon --max-workers=1 lintDebug --rerun-tasks` | **PASS (0 errors)** | Manifest, Compose rules, resource integrity, API compatibility (`minSdk 28`, `targetSdk 35`) |
| **Android Debug APK** | `gradlew --no-daemon --max-workers=1 assembleDebug --rerun-tasks` | **PASS** | Packs verified `arm64-v8a` & `armeabi-v7a` `libhorus_dsp.so` |
| **Android Release APK & AAB (R8)** | `gradlew --no-daemon --max-workers=1 assembleRelease bundleRelease` | **PASS (R8 + Resource Shrinker, unsigned)** | `minifyReleaseWithR8`, `shrinkReleaseRes`, `optimizeReleaseResources`, JNI/Rust/Room/Hilt keep rules verified (`RELEASE_EXIT=0`) |
| **Rust DSP & Core Tests** | `cargo test --workspace --offline` | **PASS (29/29, 0 failures)** | `horus-dsp` (`15/15`: NaN/Inf, monotonic gain, sine sweep, impulse, white noise, `-0.3 dBFS` limiter ceiling, sample-rate change, lock-free thread bridge, M3U parser) + `horus-core` (`14/14`: IPTV, GT911 touch diagnostics, safety gates) |
| **Android Rust Cross-Compile** | `scripts/build_android_rust_dsp.ps1` (NDK `25.1.8937393`) | **PASS (`llvm-readelf` verified)** | `arm64-v8a/libhorus_dsp.so` (`0.36 MB`, ELF64 AArch64) & `armeabi-v7a/libhorus_dsp.so` (`0.25 MB`, ELF32 ARM) |
| **Python Engineering Lab Tests** | `python -m unittest discover -s tests -v` | **PASS (62/62, 0 failures)** | Adaptive filter ring buffer, audio lab loopback, firmware triage, BLE safety allowlist/redaction, version consistency, security hardening |

---

## 2. Physical Hardware & Host Device Matrix

### 2.1 Windows Host & Paired Bluetooth Headset (Read-Only System Inspection)

| Device | Transport | Observed Identity (Redacted MAC) | Observed Status |
|---|---|---|---|
| **Windows 11/10 Host PC** | Local Host | `wix.exe` v7, `nfpm.exe`, `cargo 1.99.1`, `Python 3.14`, Android SDK/NDK `25.1.8937393` | **VERIFIED** |
| **Xiaomi Redmi Buds 4 Lite** | Bluetooth Classic (`BTHENUM`) | FriendlyName: `Redmi Buds 4 Lite`, AVRCP Transport `VID=0x02B0`, Address: `54:2F:**:**:**:DE` | **OBSERVED (Read-Only)** — Classic AVRCP present; BLE GATT battery not exposed via Windows Classic stack (honestly reported, zero writes performed) |

### 2.2 Android Physical Device Matrix (`adb devices` = 0 connected)

| Target Device | OS / Skin | Android API | Tier A PCM | Tier B 3rd-Party Session | Tier C Session 0 | Status |
|---|---|---|---|---|---|---|
| **Xiaomi Redmi Note 13 Pro** | HyperOS | Android 14 / 15 | — | — | — | `NEEDS_DEVICE` |
| **OnePlus (Nord / Flagship)** | OxygenOS | Android 14 / 15 | — | — | — | `NEEDS_DEVICE` |
| **vivo (V / X / Y Series)** | FuntouchOS / OriginOS | Android 12 / 14 | — | — | — | `NEEDS_DEVICE` |
| **Legacy Reference** | AOSP / OEM | Android 9 (API 28) | — | — | — | `NEEDS_DEVICE` |
| **Mid-Gen Reference** | AOSP / OEM | Android 12 (API 31) | — | — | — | `NEEDS_DEVICE` |
| **Modern Reference** | AOSP / Pixel | Android 14 (API 34) | — | — | — | `NEEDS_DEVICE` |
| **Latest Reference** | AOSP / Pixel | Android 15+ (API 35) | — | — | — | `NEEDS_DEVICE` |

### 2.3 Linux Packaging Validation

| Artifact | Packager | Build Status | Target Install Test |
|---|---|---|---|
| `horus-audio-suite_9.0.0_amd64.deb` | `nfpm.exe` | Packaged on Windows | `PACKAGED_NOT_INSTALL_TESTED` (no Linux container/WSL present on host) |
| `horus-audio-suite-9.0.0-1.x86_64.rpm` | `nfpm.exe` | Packaged on Windows | `PACKAGED_NOT_INSTALL_TESTED` (no Linux container/WSL present on host) |
| `HORUS-Audio-Suite-9.0.0-windows-x64.msi` | `wix.exe` v7 | `BLOCKED(WIX7015)` | Requires explicit user acceptance of WiX v7 OSMF EULA (`wix eula accept wix7`); portable ZIP + `horus-ui.exe` + `horus_dsp.dll` built & hashed |
