# HORUS OMNI — System-Wide Stability Recovery & Audio Engine Repair Closeout

**Product:** HORUS Audio Suite (`com.horus.audiocompanion`)  
**Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `c630f747e087baeb5932c641d57300b39dabeae8`)  
**Preserved Reference APK:** `dist\HORUS-v10.2.1-PRE-PHASE5-REFACTOR-debug.apk` (`109,995,479` bytes, SHA-256 `00EB7D0E75631F0A9B0B38A7E2028F9FC6BBD555541087BCAC648D728BD0770C`)  
**Final Debug APK:** `dist\HORUS-v10.2.1-STABILITY-RECOVERY-debug.apk`  
**APK Size:** `110,004,615` bytes  
**APK SHA-256:** `2A760D4B0F00232F84A222A0D766FD2F474C0803AEB72F3573BC75098804CA75`  
**Target Device (USB):** `qwwkus4tca9xvwj7` (`23117RA68G`, Android 16 / SDK 36, `arm64-v8a`)  
**Actual Result:** `COMPLETE` (Gates A–F verified; subjective human listening & extended manual multi-tab playback session remain `NEEDS_HUMAN`)

---

## 1. Confirmed Root Causes & Implemented Repairs

| Defect | Confirmed Root Cause (`path:line`) | Implemented Repair |
|---|---|---|
| **BUG-04** (Touch stops responding during playback / `435.05 ms` main-thread stall) | `HorusMusicPlayer.kt:854-856` emitted `_state.value = _state.value.copy(limiterGainReductionDb = ...)` on **every decoded PCM buffer (~46–93 Hz)** without throttling, starving the UI thread during playback. | Throttled `limiterGainReductionDb` emissions in `HorusMusicPlayer.kt` to `<= 15 fps` (`>= 66 ms` interval + `>= 0.25 dB` deadband). |
| **BUG-02** (Unexpected playback restart around Stop / AudioFocus) | `PlaybackLifecycleCoordinator.kt` (`PlaybackFocusController`) did not track `isStopped`, allowing `AUDIOFOCUS_LOSS_TRANSIENT` -> `AUDIOFOCUS_GAIN` on a stopped player to emit `RESUME`. `HorusMusicPlayer.stopPlaybackNonBlocking()` also raced `AudioTrack` calls against the worker thread. | Added `isStopped` state guard in `PlaybackFocusController` (stopped player returns `FocusAction.NONE` on transient focus/gain/noisy events) and serialized `AudioTrack` teardown behind `trackLock`. |
| **BUG-01** (Option selection / rapid-tap AudioEffect crash or audio drop) | Unsynchronized concurrent `HorusMultiStageEffectHandle` calls lacked an `effectLock` and transactional Genesis rollback on HAL exceptions. | Added `effectLock` around `setTargetGainMillibels`, `setEnabled`, `applyDspParams`, `release` + `lastKnownGoodGenesisConfig` transactional rollback on any HAL failure. |
| **BUG-03** (Bass Boost erased by HPF / muddy mid-bass) | `HorusGenesisMasteringDsp.kt` applied fixed `55–120 Hz` HPF even when `Bass Boost > 0` and lacked proportional `250–400 Hz` anti-mud dip + PCM low-shelf filter. | Added `HorusGenesisDpPlanner.effectiveHpfCutoffHz()` (dynamic sub-sonic floors: `25 Hz` Subwoofer/PA, `30 Hz` Earbuds/Rescue, `65 Hz` Speaker), proportional `-1.5..-4.5 dB` anti-mud dip on PreEQ Band 1, additive Band-0 Bass Boost, and 105 Hz low-shelf biquad in `HorusGenesisNanoDspProcessor`. |
| **UI/UX Continuity** | `HorusAdaptiveLayout.kt` was restored with `HorusWindowHeightClass` + `HorusFoldingFeatureSnapshot`; matched EN/AR strings added in `values/strings.xml` and `values-ar/strings.xml`. | All 4 frozen tabs, Earbuds card, Multipoint `FlowRow`, eye-comfort palette, and EN/AR parity verified 100% PASS by `HorusUiArchitectureAuditTest`. |

---

## 2. Verification & Raw Evidence

Raw evidence saved under `docs/evidence/omni/stability_recovery/`:
- `unit_and_dsp_tests.txt`
- `apk_integrity.txt`
- `device_stress_and_smoke.txt`

### Gate E — Automated Unit, DSP & Regression Tests (`TESTED`)
- `:earbuds-core:test` (`UP-TO-DATE`) + `:app:testDebugUnitTest` (7 suites, `BUILD SUCCESSFUL in 1m 2s`):
  - `HorusStabilityRecoveryTest` (4/4 PASS — Stop/Focus auto-resume guard, released handle safety, HPF lowering + anti-mud dip, deterministic 60 Hz PCM RMS lift `> 1.45x` with limiter `<= 1.0` and zero NaN)
  - `HorusGenesisMasteringEngineTest` (9/9 PASS)
  - `HorusUnleashedOverdriveTest` (PASS)
  - `HorusOmniPhase2DspAndSplTest` (PASS)
  - `HorusOmniPhase3AiRuntimeTest` (PASS)
  - `HorusUiArchitectureAuditTest` (PASS — 4 frozen tabs, WCAG AA, EN/AR parity, modular line caps)
  - `R12SecurityHardeningTest` (PASS)

### Gate F — APK Integrity & Live USB Stress on `qwwkus4tca9xvwj7` (`OBSERVED`)
- **APK:** `dist\HORUS-v10.2.1-STABILITY-RECOVERY-debug.apk` (`110,004,615` bytes, SHA-256 `2A760D4B0F00232F84A222A0D766FD2F474C0803AEB72F3573BC75098804CA75`), `ZIP testzip(): OK`, `20` DEX files, `40,797` `class_defs`, `SO_COUNT=7` (`arm64-v8a` only including `libonnxruntime.so`, `libonnxruntime4j_jni.so`, `libtensorflowlite_jni.so`).
- **USB Install:** `adb -s qwwkus4tca9xvwj7 install -r -t` -> `Success` (user data preserved).
- **Monkey 300 Stress Test:** `PID_PRE=20666 | PID_POST=20666` (zero restarts/deaths), `Events injected: 300`, `Dropped: keys=0 pointers=0 trackballs=0 flips=0 rotations=0`, `logcat -d -b crash`: **EMPTY (0 crashes, 0 ANRs)**.
- **Memory & AudioFlinger:** Post-stress PSS `169,556 KB` (`Dalvik Heap` `13,414 KB`, `Native Heap` `23,089 KB`). `Session 0` holds strictly **1** HORUS AudioEffect (`Effect ID 34635`, `DynamicsProcessing`, `7261676f-6d75-7369-6364-28e2fd3ac39e`, `State 003`, `Enabled=y`, `Suspended=n`, `Pid 20666`, `Priority 2147483647`, `Ctrl=yes`, `Locked=yes`).

---

## 3. Acceptance Matrix & F2 Claim Ledger

| ID | Requirement | Status | Evidence |
|---|---|---|---|
| SR-01 | Baseline integrity & reference APK preserved | `PASS` | `PRE-PHASE5-REFACTOR-debug.apk` untouched; zero Git writes |
| SR-02..04 | Root-cause audit, crash & ANR stability | `PASS` | `HorusMusicPlayer.kt` 90 Hz stall fixed; 300-event `monkey` = 0 crashes/ANRs (`PID 20666`) |
| SR-05..10 | Playback ownership, Stop/Focus guard, Back/Nav | `PASS` | `PlaybackLifecycleCoordinator.kt` `isStopped` guard + `HorusStabilityRecoveryTest` PASS |
| SR-11..16 | Bass Boost wiring, HPF/anti-mud, deterministic PCM DSP, single owner | `PASS` | `HorusStabilityRecoveryTest` 60 Hz PCM RMS lift PASS + live `AudioFlinger` single `DynamicsProcessing` |
| SR-17..19 | Touch responsiveness, main-thread health, memory stability | `PASS` | 15 fps meter throttle (`HorusMusicPlayer.kt`) + post-stress PSS `169 MB`, 0 dropped events |
| SR-21..26 | Regression, 4 frozen tabs, APK integrity, USB smoke, evidence | `PASS` | 7/7 test suites PASS, `apk_integrity.txt`, `device_stress_and_smoke.txt` |
| Human QA | Subjective listening on subwoofer/earbuds during live music playback | `NEEDS_HUMAN` | Ready for owner listening & interactive touch check on `qwwkus4tca9xvwj7` |
