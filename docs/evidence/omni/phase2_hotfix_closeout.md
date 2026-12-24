# HORUS OMNI — Phase 2 Hotfix Closeout Report

**Date:** 2026-12-24  
**Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`, `0` staged files)  
**Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion`  
**Connected Device (USB):** `qwwkus4tca9xvwj7` (`23117RA68G`, Android 16 / SDK 36)  
**Stop Gate:** Stopped cleanly after Phase 2 Hotfix for user listening verification. Phase 3 NOT started.

---

## 1. Root-Cause Trace (`OBSERVED`)

1. `BoostHeroScreen.kt:507-513` & `L765-804`: `HorusSlimHorizontalSlider` was hardcoded to `0f..100f` and passed `boostState.volumeBoostPercent` (`0..100`) to `onBoostPercentChange` instead of a direct `0..500`/`0..1000` boost index.
2. `MaxBoostViewModel.kt:23-35` & `L54-63`: `setBoostIndex(Int)` existed but had **zero UI callers**; `HorusApp.kt:389` → `MainActivity.kt:470` called `maxBoostVm.setVolumeBoostPercent(0..100)`, and `MaxBoostViewModel.init` collected `(volumeBoostEnabled, volumeBoostPercent, policyTier)` into legacy `sessionBrain.syncBoostParameters(...)` instead of `sessionBrain.syncExtremeBoostIndex(...)`.
3. `HorusVolumeBoostEngine.kt`: `applyAllHandlesLocked(...)` did not propagate `readBackTargetGainMillibels()` / `isVendorClamped()` / `hasControl()` into `BoostEngineUiState` or emit the per-move `boostIndex=... requestedGainDb=... targetGainMb=... readBackGainMb=... hasControl=...` log line.
4. `VbService.java` comparison (`D:\projects and VS\New folder\revese engineering\sources\com\coocent\volumebooster5\service\VbService.java:385-399`, `e7/a.java:24, 108-131`): On API >= 34, `audio.volumebooster.pro` skips `DynamicsProcessing` and uses `LoudnessEnhancer(0)` with `getTargetGain()` verification, plus `Equalizer(Integer.MAX_VALUE, 0)` (rejected in HORUS — HORUS keeps strictly ONE single `LoudnessEnhancer` on Session 0 with normal priority `0` and zero `Equalizer` stacking).

---

## 2. Surgical Fixes Applied (`OBSERVED` / `TESTED`)

1. **`HorusAudioEffectState.kt`**: Added default `readBackTargetGainMillibels(): Int? = null` and `isVendorClamped(): Boolean = false` to `HorusEffectHandle`; added `boostIndex`, `readBackGainMb`, `vendorClamped`, `hasControl` to `BoostEngineUiState`.
2. **`HorusLoudnessEnhancerAdapter.kt`**: Captured `enhancer.targetGain.toInt()` read-back and `clampedByVendor` on both `HorusLoudnessEnhancerHandle` and `HorusMultiStageEffectHandle`; logged `HorusBoost: LE_READBACK ...`.
3. **`HorusVolumeBoostEngine.kt`**: Updated `setBoostIndex(...)` and `applyAllHandlesLocked(...)` to update `boostIndex`, `readBackGainMb`, `vendorClamped`, `hasControl` and emit `Log.i("HorusBoost", "boostIndex=... requestedGainDb=... targetGainMb=... readBackGainMb=... hasControl=...")`.
4. **`HorusSessionBrain.kt`**: Mirrored `lastReadBackGainMb`, `vendorGainClamped`, `effectHasControl` into `SessionBrainUiState` and passed real `readBackGainMb` + `hasControl` into `HorusAudioPathInspector.inspect(...)` inside `inspectAudioPath()` so `OEM_GAIN_CLAMPED` is surfaced automatically.
5. **`MaxBoostController.kt` & `MaxBoostViewModel.kt`**: Added `MaxBoostUiState.boostIndex` and `MaxBoostController.setBoostIndex(rawIndex)` using `HorusExtremeBoostCurve` (`200 -> 12.0 dB`, `500 -> 20.0 dB`, `1000 -> 30.0 dB`). Wired `MaxBoostViewModel.setVolumeBoostPercent(...)` → `setBoostIndex(...)` and `MaxBoostViewModel.init` collector → `sessionBrain.syncExtremeBoostIndex(...)` without touching protected `MainActivity.kt`.
6. **`BoostHeroScreen.kt`**: Updated `HorusSlimHorizontalSlider` to accept `valueRange = 0f..sliderMaxIndex` (`500f` Standard/Pro, `1000f` Extreme ON), bound directly to `boostState.boostIndex`, and surfaced `lastReadBackGainMb` / `vendorGainClamped` in the status card using existing localized string resources.
7. **`HorusOmniPhase2DspAndSplTest.kt`**: Added `phase2Hotfix_setBoostIndexDrivesSessionZeroLoudnessEnhancerTo1200_2000_3000Mb` verifying exact `1200 mB` (200), `2000 mB` (500), `3000 mB` (1000) with `enabled = true` plus vendor clamping detection (`readBack = 1500 < 2800`).

---

## 3. Verification Evidence (`TESTED` & `OBSERVED`)

### 3.1 Unit Tests (`docs/evidence/omni/phase2_hotfix_tests.txt`)
- Command: `.\gradlew.bat :app:testDebugUnitTest --no-daemon --max-workers=1` (`-Xmx960m`, F-drive caches, NO `-XX:-UseGCOverheadLimit`).
- Result: **`HOTFIX_TEST_EXIT=0`** (`BUILD SUCCESSFUL in 3m 52s`), **`27/27 PASS`** (`0` failures, `0` errors, `0` skipped):
  - `HorusOmniPhase2DspAndSplTest`: 7/7 PASS
  - `HorusAudioPathInspectorTest`: 2/2 PASS
  - `R12VolumeBoosterRestorationTest`: 5/5 PASS
  - `HorusUiArchitectureAuditTest`: 7/7 PASS
  - `R12SecurityHardeningTest`: 6/6 PASS

### 3.2 Signed APK & Binary DEX `class_defs` (`docs/evidence/omni/phase2_hotfix_assemble.txt`)
- Artifact: `dist/HORUS-v10.2.1-OMNI-PHASE2-HOTFIX-debug.apk`
- Size: `86,853,175` bytes
- SHA-256: `E7881E8F83D6A552A99833C3335E5C4B07FA892BB890784C07E5AA2B8EDB0CE2`
- DEX Verification: `ZIP testzip(): OK`, `20` valid DEX files, `40,516` `class_defs` (`HorusApplication` in `classes17.dex`, `HorusExtremeBoostCurve` in `classes6.dex`).

### 3.3 Live USB Device Proof on `23117RA68G` (Android 16 / SDK 36) (`docs/evidence/omni/phase2_hotfix_live_verify.txt`)
- Install: `pm install -r -t` (preserving data) → `Success`.
- Cold Launch: `MainActivity` → `Status: ok`, `LaunchState: COLD`, `TotalTime: 7668 ms`, live `PID 20501`, **`0` crashes**.
- Live Slider Drag Logcat (`PID 20501`):
  - `12-24 03:15:52.006 I HorusBoost: LE_READBACK sid=0 reqMb=1464 appliedMb=1464 readBackMb=1464 clamped=false`
  - `12-24 03:15:52.007 I HorusBoost: boostIndex=299 requestedGainDb=14.6 targetGainMb=1464 readBackGainMb=1464 hasControl=true`
  - `12-24 03:15:52.233 I HorusBoost: LE_READBACK sid=0 reqMb=2608 appliedMb=2608 readBackMb=2608 clamped=false`
  - `12-24 03:15:52.234 I HorusBoost: boostIndex=804 requestedGainDb=26.1 targetGainMb=2608 readBackGainMb=2608 hasControl=true`
  - `12-24 03:15:52.377 I HorusBoost: LE_READBACK sid=0 reqMb=3000 appliedMb=3000 readBackMb=3000 clamped=false`
  - `12-24 03:15:52.378 I HorusBoost: boostIndex=1000 requestedGainDb=30.0 targetGainMb=3000 readBackGainMb=3000 hasControl=true`
- Live `dumpsys media.audio_flinger` (`PID 20501`):
  - Output thread: **`AudioOut_15` (`I/O handle: 21`, `MIXER`, `Standby: no`)**
  - **`Effect ID 26587`**: `Session 00000`, `State 003`, `Registered=y`, `Enabled=y`, `Suspended=n`, `name: Loudness Enhancer` (AOSP), **`Pid 20501`**, `Priority 0`, `Ctrl=yes`, `Locked=yes`.
  - Strictly **ONE** HORUS effect on Session 0 (zero `Equalizer` or `DynamicsProcessing` stacking).

---

## 4. F2 Claim Ledger

| Claim | Label | Evidence |
|---|---|---|
| `BoostHeroScreen` slider drives `0..500`/`0..1000` through `MaxBoostViewModel.setBoostIndex` → `HorusSessionBrain.syncExtremeBoostIndex` → `HorusVolumeBoostEngine.setBoostIndex` | `TESTED` + `OBSERVED` | `BoostHeroScreen.kt`, `MaxBoostViewModel.kt`, `HorusOmniPhase2DspAndSplTest` (7/7), live PID `20501` logs |
| Exact `1200 mB` (200), `2000 mB` (500), `3000 mB` (1000) with `enabled = true` + vendor clamp detection | `TESTED` | `docs/evidence/omni/phase2_hotfix_tests.txt` (27/27 PASS, exit 0) |
| Live `LoudnessEnhancer` on `23117RA68G` (Android 16 / SDK 36) reaches `readBackMb=3000` (`clamped=false`, `hasControl=true`, `Enabled=y`) on `AudioOut_15` Session 0 | `OBSERVED` | `docs/evidence/omni/phase2_hotfix_live_verify.txt` (`Effect ID 26587`, `PID 20501`) |
| Freshly signed APK + 20 valid DEX `class_defs` (`40,516` classes) | `TESTED` | `dist/HORUS-v10.2.1-OMNI-PHASE2-HOTFIX-debug.apk` (`SHA-256: E7881E8F...`) |
| Subjective audible loudness judgment during music/video playback | `NEEDS_HUMAN` | Ready for user listening test on `23117RA68G` |
