# HORUS Audio Suite — Master Engineering Baseline Audit (`M0`)

**Timestamp:** `2026-12-10T14:15:28+02:00`  
**Workspace Root:** `D:\projects and VS\projects\buds-ble-lab`  
**Git Branch / HEAD:** `main...origin/main` at `67b80e1` (clean working tree)  
**Baseline Version:** `9.0.0` (consistent across `VERSION`, `pyproject.toml`, `horus-core`, `horus-dsp`, `horus-ui`, `packaging/nfpm.yaml`, `packaging/windows/HorusAudioSuite.wxs`, and `app/build.gradle.kts`)

---

## 1. Verified Host Build & Inspection Environment

| Tool / Component | Verified Path / Version | Status |
|---|---|---|
| **Rust / Cargo / Clippy** | `rustc 1.99.1`, `cargo 1.99.1`, `clippy 0.1.99` (`RUSTUP_HOME=F:\rustup`, `CARGO_HOME=F:\cargo`) | `VERIFIED` |
| **Java / JDK** | `Java 20.0.1` | `VERIFIED` |
| **Android SDK / ADB** | `F:\Android\Sdk\platform-tools\adb.exe` (v1.0.41 / 37.0.3), NDK `25.1.8937393` | `VERIFIED` |
| **Connected Android Phone** | Xiaomi Redmi Note 13 Pro (`23117RA68G`, `emerald_global`), **Android 16 (SDK 36)**, **HyperOS 3.0 (`OS3.0.308.0.WNFMIXM`)**, ADB authorized | `VERIFIED` |
| **Connected Bluetooth Headset** | Xiaomi **Redmi Buds 4 Lite** (`M2231E1`), Fast Pair Model `0x08C750`, A2DP + HFP active on phone | `VERIFIED` |
| **Python** | `Python 3.14.7` (`C:\Python314\python.exe`) | `VERIFIED` |
| **nFPM** | `v2.37.1` (`F:\Android\Tools\nfpm\nfpm.exe`) | `VERIFIED` |
| **WiX Toolset** | `v7.0.1+642f1a0` (`C:\Program Files\WiX Toolset v7.0\bin\wix.exe`) | `BLOCKED` (OSMF EULA `WIX7015` requires explicit user consent) |
| **Wireshark / tshark** | Not installed on host PATH | `UNAVAILABLE` |
| **Stitch UI Reference** | `D:\projects and VS\New folder\stitch_horus_audio_super_app_system(4)\stitch_horus_audio_super_app_system` (26 screen dirs + `horus_audio_design_system.md`) | `VERIFIED` |

---

## 2. Codebase Inventory & Verified Defects (Pre-Edit Baseline)

### 2.1 Android Application (`android/HorusAudioCompanion`)
- **Packages:** `audio` (19 files), `audio.boost` (8 files), `audio.engine` (1 file), `audio.guards` (10 files), `bluetooth`, `data`, `di`, `engine`, `media.iptv`, `media.video`, `multipoint`, `service`, `ui`, `ui.components`, `ui.theme`, `viewmodel`, `widget`.
- **Verified P0/P1 Baseline Defects Found:**
  1. **Session-0 Contradiction (`P0`):**
     - `HorusVolumeBoostEngine.ensureGlobalHandleLocked()` invokes `effectFactory.createForSession(AudioSessionId(0))`, which `AndroidLoudnessEnhancerFactory` explicitly rejects (`Session ID must be nonzero (0)`).
     - `HorusSessionBrain.probeTier3GlobalSessionZero()` instantiates and immediately releases `Equalizer(0, 0)` and returns **`SessionEffectResult.APPLIED`** — falsely equating constructor success with active processing.
     - `HorusBoostProbeSuite.kt` marks `LoudnessEnhancer(0)`, `DynamicsProcessing(0,0)`, and `Equalizer(0,0)` as **`ProbeTierStatus.SUPPORTED`** based solely on `hasControl()`, without any measured digital or acoustic delta.
  2. **True-Peak Limiter Claim Mismatch (`P0`):**
     - `SoftwarePcmProcessor` (`HorusPcmPlayer.kt:198`) explicitly uses an instantaneous sample-peak limiter (`// Instantaneous sample-peak ceiling guard (NOT oversampled true-peak)`), while `HorusBoostPolicy.kt`, `HorusBoostStatusMapper.kt`, and UI labels advertise `-1.0 dBTP` (True-Peak).
  3. **Missing Real PCM Boost Probe (`P0`):**
     - `HorusBoostProbeSuite` lacks a deterministic HORUS-owned PCM measurement probe (`997 Hz` sine at `-30 dBFS`, testing `0 / +3 / +6 dB` with measured input/output RMS, peak, true-peak, limiter GR, and delta error).
  4. **Consumer Boost Ceiling (`P1`):**
     - `MaxBoostMath.MAX_GAIN_DB = 64.0f` is exposed directly in the default consumer slider instead of separating **Consumer (`0..+6 dB`)**, **Advanced (`0..+15 dB`)**, and **Engineering Lab (`0..+36 dB`)** policy tiers.
  5. **Competing Boost State Owners (`P1`):**
     - `MaxBoostController`, `HorusVolumeBoostEngine`, `HorusSessionBrain`, and `HorusPcmPlayer` hold overlapping gain/status fields without one authoritative `BoostTruthSnapshot` separating Requested Gain, Applied Digital Gain, Limiter GR, Measured Digital RMS Delta, and Acoustic SPL Measurement.
  6. **Host-Processed Virtual ANC Subsystem Missing (`P0` Primary Mission):**
     - `TransparencyMonitorEngine` only provides experimental single-mic passthrough; there is no `DualMicrophoneAcquisition`, `LatencyLab`, or physically grounded `FxLMS` / Secondary Path Estimation controller with automatic divergence bypass and explicit degraded-mode reporting.

### 2.2 Rust Workspace (`desktop/horus-desktop`)
- **Crates:** `horus-dsp` (DSP + IPTV + C ABI FFI), `horus-core` (FE2C decoder, HFP guard, GT911 touch diagnostics, APO text generator), `horus-ui` (44-line **CLI demonstration binary**, NOT a GUI window).
- **Baseline Checks:** `cargo fmt --check` = PASS; `cargo test --workspace --offline` = `29/29` PASS; `cargo clippy --workspace --all-targets --offline` = exit `0` with `10` warnings (`type_complexity`, `manual_is_multiple_of`, `derivable_impls`, `needless_range_loop`, `missing_safety_doc`).

### 2.3 Python Desktop & Engineering Lab (`src/buds_lab/`)
- Real desktop GUI lives in `src/buds_lab/desktop_gui.py` (Tkinter).
- Baseline unit tests: `62/62` PASS (`python -m unittest discover -s tests -v`).

### 2.4 Packaging (`packaging/` & `dist/`)
- **Defect in `packaging/nfpm.yaml`:** Hard-coded Windows paths `F:/Temp/horus_nfpm_stage/src` and `F:/Temp/horus_nfpm_stage/devices` break reproducibility outside this host.
- **Historical releases preserved untouched:** `dist/9.0.0/` and `dist/HORUS-Desktop-Windows/`.
