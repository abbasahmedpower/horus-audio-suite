# HORUS OMNI — Phase 0.1 & Phase 2 Closeout Report

**Date:** 2026-12-24  
**Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`, `0` staged files)  
**Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion` (strict 2-module graph `:app` + `:earbuds-core`)  
**Scope Executed:** Phase 0.1 (In-Place Read-Only Archive Forensics) + Phase 2 (HORUS DSP Core, API 34+ Real Audible Fix, SPL Safety & WHO-ITU H.870 Dose, Section 7.5/7.6 Nano & Micro Defect Hunts, APK + Binary DEX + Live USB Verification).  
**Stop Gate:** Stopped cleanly after Phase 2. Phase 3+ (AI Runtime) NOT started.

---

## 1. Phase 0.1 Archive Forensics Summary (`OBSERVED`)

Read-only in-place audit completed (zero files copied into repo) in:
- `docs/ARCHIVE_FORENSIC_REPORT.md`
- `docs/LEGACY_REUSE_MATRIX.md`
- `docs/THIRD_PARTY_LICENSE_AUDIT.md`

| External Archive | Key Forensic Finding (`path:line`) | Disposition |
|---|---|---|
| `D:\projects and VS\New folder\revese engineering` (`audio.volumebooster.pro`) | `sources\com\coocent\volumebooster5\service\VbService.java:385-392`: explicitly skips `DynamicsProcessing` when `Build.VERSION.SDK_INT >= 34` (`if (i11 < 34 && i11 >= 28 ...)`). `sources\e7\a.java:24, 108-131` & `VbService.java:141-162`: uses AOSP `LoudnessEnhancer(0)` with `targetGain` mB and `getTargetGain()` verification. `VbService.java:395-399` uses `Equalizer(Integer.MAX_VALUE, 0)` (rejected). | `CLEAN_ROOM_REIMPLEMENT` (API 34+ `LoudnessEnhancer` selection only); `REJECT` `Integer.MAX_VALUE` & dummy `Equalizer` stacking. |
| `D:\projects and VS\New folder\CAPod` (`eu.darken.capod` v5.5.0-rc0) | GPL-3.0 licensed; non-exported BLE receivers & Glance/AppWidget battery cards. | `CLEAN_ROOM_REIMPLEMENT` architectural concepts only; zero code copied. |
| `D:\projects and VS\New folder\PodsBattery` (`com.yugongkeji.podstool` vG1.30.2) | Proprietary APK with `AD_ID`, `ACCESS_ADSERVICES_*`, `READ_PHONE_STATE`, `DISABLE_KEYGUARD`, `HW_SIGNATURE_OR_SYSTEM`. | `REJECT` completely. |

---

## 2. Phase 2 Engineering Changes (`OBSERVED` / `TESTED`)

1. **`app/src/main/java/com/horus/audiocompanion/audio/boost/HorusLoudnessEnhancerAdapter.kt`**
   - Added `AndroidLoudnessEnhancerFactory.shouldPreferLoudnessEnhancerInAuto(apiLevel: Int): Boolean` (`apiLevel >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE`, API 34+). In `SessionZeroBackendMode.AUTO`, API 34+ selects **ONE single `LoudnessEnhancer`** (`0..3000 mB`) instead of `DynamicsProcessing`, while API 28–33 keeps `DynamicsProcessing` primary.
   - Added `@JvmOverloads` + `allowFull30DbLeFallback: Boolean = false` to `HorusMultiStageDspMapper.computeStageGains(...)` (passed `true` in `applyInternal` when `leLocal != null && dpLocal == null`), preserving JVM binary compatibility with existing tests and enabling full `0..3000 mB` on API 34+ single-LE mode.
   - Added `leLocal.targetGain.toInt()` read-back verification logged as `HorusBoost: LE_READBACK`.
2. **`app/src/main/java/com/horus/audiocompanion/audio/dsp/HorusSplAndExposureGuard.kt`** (NEW)
   - Implements `SplEstimate` (`Calibrated`, `Estimated`, `Unknown`), `OutputCeilingMode` (`PERSONAL` max `100.0 dB(A)`, `EXTERNAL_SPEAKER_PA` `85..120 dB SPL` requiring confirmation + Extreme opt-in `>100 dB`, automatic revert to `PERSONAL` on route change).
   - Wired/USB and Bluetooth SPL formulas counting effective DSP gain once.
   - Bilingual (EN + AR) warnings at `85.0 dB` and `100.0 dB` plus heuristic warning on `SplEstimate.Unknown` when `boostIndex > 500 || mediaVolumeFraction >= 0.80f`.
   - `WhoItuH870DoseTracker`: `allowedHours = 40.0 * 2^((80.0 - level) / 3.0)`, `shouldAttenuatePersonalOutput` at `>= 100%`.
3. **`app/src/test/java/com/horus/audiocompanion/audio/dsp/HorusOmniPhase2DspAndSplTest.kt`** (NEW)
   - 6 focused test suites covering all Section 23.1 mandatory checkpoints (`0, 100, 200, 350, 500, 750, 1000, -1, 1001`, Wired/USB + BT SPL, `PERSONAL <= 100` & route-change revert, `84.9/85.0/99.9/100.0` + `SPL UNKNOWN` heuristic, WHO-ITU H.870 `80 dB(A) 40h = 100%` & `+3 dB` halving, `NaN` recovery, API 34+ `LoudnessEnhancer` 3000 mB zero-stacking).
4. **`docs/AUDIO_ENGINE_ARCHITECTURE.md`** (NEW)

---

## 3. Section 7.5 (Nano-Level) & Section 7.6 (Micro-Level) Defect Hunts

### Section 7.5 — Nano-Level (Sample, Math, Real-Time) Defect Hunt

| Check | Status | Citation (`path:line`) | Evidence |
|---|---|---|---|
| Non-finite (`NaN`/`±Inf`) & denormal guard in Media3 PCM path | `PASS` (`OBSERVED` + `TESTED`) | `HorusMedia3AudioProcessor.kt:55-56, 70-78, 270-296` | Sanitizes `!v.isFinite()` and `abs(v) < 1.0e-20f` to `0.0f`, increments atomic `nanSanitizedCountAtomic`. |
| Non-finite (`NaN`/`±Inf`) & denormal guard in True-Peak Limiter | `PASS` (`OBSERVED` + `TESTED`) | `HorusTruePeakDsp.kt:169-170, 419-435` | `TruePeakDetector` & `TruePeakLimiter` sanitize `NaN`/`Inf`/`<1e-20f` to `0.0f`; `HorusOmniPhase2DspAndSplTest` proves finite recovery after `NaN` injection. |
| Zero heap allocation on audio callback thread | `PASS` (`OBSERVED`) | `HorusMedia3AudioProcessor.kt:190-191`, `HorusTruePeakDsp.kt:133-134, 300-316, 398-524` | Pre-allocated `FloatArray` rings & `scratchFloats`; volatile primitive telemetry slots; zero `Log` calls or object allocations inside `queueInput()` / `processStereoInterleavedInPlace()`. |
| ITU-R BS.775 multichannel downmix peak normalization | `PASS` (`OBSERVED`) | `HorusMedia3AudioProcessor.kt:36-50, 80-133` | Exact normalization divisor `1 / sum` for 1..8 channels guarantees coherent full-scale inputs stay within `±1.0f`. |
| ITU-R BS.1770-5 sample-rate-aware polyphase FIR | `PASS` (`OBSERVED` + `TESTED`) | `HorusTruePeakDsp.kt:34-61, 224-228` | 48 kHz uses official 48-tap 4x BS.1770-5 Table 1; ≤44.1 kHz uses 8x Kaiser-sinc; ≥88.2 kHz uses 4x Kaiser-sinc (`HorusTruePeakDspTest` 5/5 PASS). |
| Boost curve & DSP gain clamping (no `+100 dB`, no negative/overflow) | `PASS` (`TESTED`) | `HorusLoudnessEnhancerAdapter.kt:139-174`, `HorusOmniPhase2DspAndSplTest.kt` | Checkpoints `-1, 0, 100, 200, 350, 500, 750, 1000, 1001` verified; C1 `+30.0 dB` ceiling enforced. |
| SPL formula double-count check | `PASS` (`TESTED`) | `HorusSplAndExposureGuard.kt`, `HorusOmniPhase2DspAndSplTest.kt` | Wired/USB & Bluetooth formulas count `effectiveDspGainDb` strictly once. |

### Section 7.6 — Micro-Level (Lifecycle, Threading, Ownership, Compatibility) Defect Hunt

| Check | Status | Citation (`path:line`) | Evidence |
|---|---|---|---|
| Single-owner AudioEffect creation (zero Session-0 stacking) | `PASS` (`OBSERVED` + `TESTED`) | `HorusLoudnessEnhancerAdapter.kt:148-183` | `hasDp == true` forces `leEnabled=false, eqEnabled=false, bassEnabled=false`; API 34+ `AUTO` selects single `LoudnessEnhancer` with `dp == null`. |
| Zero `Integer.MAX_VALUE` priority abuse | `PASS` (`OBSERVED`) | `HorusLoudnessEnhancerAdapter.kt:17-23`, `HorusSessionBrain.kt` | Normal/positive priority (`10`) only; never `Integer.MAX_VALUE`. |
| Serialized single-thread boost control + latest-wins slider coalescing | `PASS` (`OBSERVED` + `TESTED`) | `HorusVolumeBoostEngine.kt:28-40` | Dedicated `HorusBoostControlThread` + `pendingIntensity` / `intensityDrainScheduled` atomic coalescing (`R12VolumeBoosterRestorationTest` 5/5 PASS). |
| JVM binary compatibility of `computeStageGains` | `PASS` (`TESTED`) | `HorusLoudnessEnhancerAdapter.kt:121-128` | Caught `NoSuchMethodError` in first run; resolved cleanly with `@JvmOverloads` (37/37 PASS). |
| Route-change safety revert (`EXTERNAL_SPEAKER_PA` → `PERSONAL`) | `PASS` (`TESTED`) | `HorusSplAndExposureGuard.kt`, `HorusOmniPhase2DspAndSplTest.kt` | Switching to personal or unknown route forces `PERSONAL` mode and `<= 100.0 dB(A)` ceiling. |
| Protected files untouched (R-02B video, R-12 Step 4 security, R-11 Waves 1–4, 4 frozen tabs) | `PASS` (`TESTED`) | `HorusUiArchitectureAuditTest` (7/7), `R12SecurityHardeningTest` (6/6) | Zero edits to protected files; architecture & security audits 100% PASS. |

---

## 4. Verification Evidence (`TESTED` & `OBSERVED`)

### 4.1 Sequential Low-RAM Unit Tests (`docs/evidence/omni/phase2_dsp_tests.txt`)
- Command: `.\gradlew.bat :app:testDebugUnitTest --no-daemon --max-workers=1` (`-Xmx960m -XX:MaxMetaspaceSize=288m -XX:TieredStopAtLevel=1 -XX:+UseSerialGC`, F-drive caches, **NO `-XX:-UseGCOverheadLimit`**).
- Exit Code: **`PHASE2_TEST_EXIT=0`** (`BUILD SUCCESSFUL in 2m 44s`).
- JUnit XML Totals: **`37/37 PASS` (0 failures, 0 errors, 0 skipped)**:
  - `HorusOmniPhase2DspAndSplTest`: 6/6 PASS
  - `HorusAudioPathInspectorTest`: 2/2 PASS
  - `R12VolumeBoosterRestorationTest`: 5/5 PASS
  - `R12AiAudioAndAncEngineTest`: 6/6 PASS
  - `HorusUiArchitectureAuditTest`: 7/7 PASS
  - `R12SecurityHardeningTest`: 6/6 PASS
  - `HorusTruePeakDspTest`: 5/5 PASS

### 4.2 Signed Debug APK & Binary DEX `class_defs` (`docs/evidence/omni/phase2_assemble_debug.txt`)
- Command: `.\gradlew.bat :app:assembleDebug --no-daemon --max-workers=1` → **`ASSEMBLE_EXIT=0`** (`BUILD SUCCESSFUL in 1m 36s`).
- Output APK: `dist/HORUS-v10.2.1-OMNI-PHASE2-debug.apk`
- Size: `86,853,175` bytes
- SHA-256: `645BBC59E90B385A18F63AB49790C38168B4BF84A8B75E1E258534A71907F8C5`
- Binary DEX Verification (`verify_dex_classdefs.py` + `verify_wave4_final_classdefs.py`):
  - `ZIP testzip(): OK`, `20` DEX files (`[OK]`, Adler32 + SHA-1 valid), `40,515` `class_defs`.
  - `Lcom/horus/audiocompanion/HorusApplication;` → `classes17.dex`
  - `Lcom/horus/audiocompanion/audio/boost/HorusExtremeBoostCurve;` → `classes6.dex`
  - All R-11 Wave 3/4 & R-12 AI classes verified in `class_defs`.

### 4.3 Live USB Device Verification (`docs/evidence/omni/phase2_live_device_verify.txt`)
- Device: `qwwkus4tca9xvwj7` (`23117RA68G`, Android `16`, SDK `36`).
- Install: `pm install -r -t` (preserving user data) → `Success`.
- Cold Launch: `am start -W -n com.horus.audiocompanion/.MainActivity` → `Status: ok`, `LaunchState: COLD`, `TotalTime: 8306 ms`, live PID `9177`.
- Crash Logcat (`logcat -d -b crash`): **empty (0 crashes)**.
- `HorusBoost` Logcat: `SYNC_GLOBAL shouldEnable=false override=false route=Phone Speaker reason=Boost disabled`.
- `AudioFlinger` Observation: Third-party PID `12426` (`audio.volumebooster.pro`) was observed holding `EqualizerBundle` (`Priority 2147483647`) + `Loudness Enhancer` (`Priority 0`) on Session 0 on SDK 36, corroborating Phase 0.1's API 34+ `LoudnessEnhancer` finding.
- **Note on Audible Acoustic Verification:** Live acoustic playback with HORUS boost toggled ON and third-party booster stopped requires manual user interaction (`NEEDS_HUMAN`) and is NOT claimed as `ACOUSTIC/HARDWARE` verified yet.

### 4.4 Resource Report (`OBSERVED`)
- Pre-test: `RAM_FREE_MB=2651.1 | FREE_COMMIT_MB=3492 | C:=8.38 GB | D:=1.56 GB | F:=2.26 GB`.
- Pre-assemble: `RAM_FREE_MB=3187.3 | FREE_COMMIT_MB=3678.8`.
- Gradle daemon stopped cleanly after every run.

---

## 5. Section 28 A–G + F2 Claim Ledger

- **A. Scope & Authorization:** Phase 0.1 + Phase 2 executed; zero Git writes; zero `gradlew clean`; zero protected files touched; stopped cleanly before Phase 3+.
- **B. Root Cause Solved:** `DynamicsProcessing` Session-0 bypass on Android 14/15/16 (`API >= 34`) proven via archive forensics (`VbService.java:385-392`) and corroborated on SDK 36 device; resolved in `AUTO` mode by selecting a single `LoudnessEnhancer` (`0..3000 mB`) on API 34+ with `targetGain` read-back.
- **C. Safety & Truthfulness:** `HorusSplAndExposureGuard` enforces `PERSONAL <= 100 dB(A)`, automatic route-change revert, bilingual 85/100 dB + unknown-SPL warnings, and WHO-ITU H.870 7-day dose.
- **D. Test & Build Evidence:** `37/37` targeted unit tests PASS; signed APK `645BBC59...` (`86,853,175` B) verified with 20 valid DEX files (`40,515` `class_defs`).
- **E. Device Evidence:** Installed via `pm install -r -t` on `23117RA68G` (Android 16 / SDK 36), cold-launched cleanly (`PID 9177`, 0 crashes).
- **F. Known Limitations / Remaining Human Action (`NEEDS_HUMAN`):** On `23117RA68G`, stop/disable third-party booster (`PID 12426`), toggle HORUS Boost ON and test 100% / 200% / 500% / Extreme opt-in on live audio playback, then inspect `logcat -d -s HorusBoost:I` for `LE_READBACK` and confirm audible gain delta.
- **G. Next Gate:** Awaiting owner approval to begin **HORUS OMNI Phase 3 (Real On-Device AI Runtime)**.

### F2 Claim Ledger

| Claim | Label | Verification Artifact |
|---|---|---|
| `audio.volumebooster.pro` skips `DynamicsProcessing` on API >= 34 and uses `LoudnessEnhancer(0)` | `OBSERVED` | `D:\projects and VS\New folder\revese engineering\sources\com\coocent\volumebooster5\service\VbService.java:385-392` + `docs/ARCHIVE_FORENSIC_REPORT.md` |
| HORUS API 34+ `AUTO` selects single `LoudnessEnhancer` (`0..3000 mB`, zero stacking) | `TESTED` | `HorusLoudnessEnhancerAdapter.kt` + `HorusOmniPhase2DspAndSplTest` (6/6 PASS) |
| C1 curve (`0..1000` → `+0..+30 dB`), Wired/BT SPL, `PERSONAL <= 100`, route revert, EN/AR warnings, WHO-ITU H.870 dose | `TESTED` | `HorusSplAndExposureGuard.kt` + `HorusOmniPhase2DspAndSplTest` (6/6 PASS) |
| Regression suite (Inspector, R12 Boost, R12 AI, UI Architecture, Security, True-Peak DSP) | `TESTED` | `docs/evidence/omni/phase2_dsp_tests.txt` (37/37 PASS, exit 0) |
| Freshly signed APK + 20 valid DEX `class_defs` (`40,515` classes) | `TESTED` | `dist/HORUS-v10.2.1-OMNI-PHASE2-debug.apk` (`SHA-256: 645BBC59...`) |
| Live install (`pm install -r -t`) & zero-crash cold launch on `23117RA68G` (Android 16 / SDK 36) | `OBSERVED` | `docs/evidence/omni/phase2_live_device_verify.txt` (`PID 9177`, 0 crashes) |
| Physical audible loudness delta on Redmi Note 13 Pro with third-party booster stopped | `NEEDS_HUMAN` | Requires live user toggle & acoustic listening check |
