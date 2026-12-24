# HORUS UNLEASHED — Max-Power Overdrive Closeout Report

**Date:** 2026-12-24  
**Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`, zero Git writes)  
**Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion`  
**Connected Device:** `qwwkus4tca9xvwj7` (`23117RA68G`, Android 16 / SDK 36, `arm64-v8a`)  
**Final Debug APK:** `dist/HORUS-v10.2.1-UNLEASHED-debug.apk`

---

## 1. Deliverables Implemented (`OBSERVED` / `TESTED`)

1. **Three Real Power Tiers (`HorusAudioEffectState.kt`, `HorusLoudnessEnhancerAdapter.kt`, `HorusVolumeBoostEngine.kt`, `HorusSessionBrain.kt`):**
   - `CLEAN_STUDIO` (Default): single-effect path (`0..500` → `0..2000 mB`, 1 effect).
   - `EXTREME_DIRECT`: single `LoudnessEnhancer` probing up to `6000 mB` (`+60 dB`) in `100 mB` steps via `AndroidLoudnessEnhancerFactory.probeLoudnessEnhancerHalCeiling(...)` with exact `getTargetGain()` read-back logging (`HorusBoost: HAL_CEILING_PROBE`).
   - `UNLEASHED_OVERDRIVE` (explicit user-responsibility opt-in): multi-stage Session-0 stack combining `LoudnessEnhancer` (up to `6000 mB` probed HAL ceiling) + `Equalizer` (`priority = 100`, all bands scaled smoothly up to `bandLevelRange[1]` / `+1500 mB`) + optional `BassBoost` (`0..1000`), with atomic handle release when switching back to `CLEAN_STUDIO` or disabling boost so zero stale/leaked effects remain on Session 0.
2. **Owned PCM Soft-Clipper Maximizer (`HorusTruePeakDsp.kt`):**
   - Added zero-allocation `HorusSoftClipMaximizer.processStereoInterleavedInPlace(...)` using smooth `tanh(x)` soft-knee waveshaping with `NaN`/`±Inf` sanitization and strict `(-1.0, 1.0)` finite output bounds.
3. **Non-Intrusive Advisory Override (`HorusSplAndExposureGuard.kt`):**
   - Added `@JvmOverloads` `unleashedOverride: Boolean = false` and `autoAttenuateOnDoseLimit: Boolean = true`.
   - Default safe path (`unleashedOverride = false`) remains 100% preserved.
   - When `unleashedOverride = true`, warnings become non-blocking visual advisories (EN + AR) and `shouldAttenuatePersonalOutput` is always `false` (never auto-lowers user volume).
4. **UI Integration inside Frozen 4 Tabs (`HorusUnleashedOverdriveCard.kt`, `BoostHeroScreen.kt`, `HorusViewModel.kt`, `HorusApp.kt`, `strings.xml`, `values-ar/strings.xml`):**
   - Added `HorusUnleashedOverdriveCard` inside Tab 1 `BOOST` with 3-tier selector, one-time bilingual EN/AR user-responsibility disclaimer dialog, optional `Bass Overdrive` toggle, and live `LE_READBACK (mB)`, `EQ All-Band (+dB)`, `Stack` count, `hasControl`, and `Probed HAL Ceiling` readouts.
   - Added 11 EN + AR string pairs (`HorusUiArchitectureAuditTest` 7/7 PASS).

---

## 2. Verification Evidence (`TESTED` & `OBSERVED`)

### 2.1 Sequential Low-RAM Unit & Regression Tests (`docs/evidence/omni/unleashed_tests.txt`)
- `:earbuds-core:test`: **`32/32 PASS`** (`CORE_TEST_EXIT=0`).
- `:app:testDebugUnitTest` (8 suites): **`39/39 PASS`** (`APP_TEST_EXIT=0`, `0` failures/errors/skipped):
  - `HorusUnleashedOverdriveTest`: 4/4 PASS
  - `HorusOmniPhase4AiEnhancementTest`: 3/3 PASS
  - `HorusOmniPhase3AiRuntimeTest`: 5/5 PASS
  - `HorusOmniPhase2DspAndSplTest`: 7/7 PASS
  - `HorusAudioPathInspectorTest`: 2/2 PASS
  - `R12VolumeBoosterRestorationTest`: 5/5 PASS
  - `HorusUiArchitectureAuditTest`: 7/7 PASS
  - `R12SecurityHardeningTest`: 6/6 PASS
- **Grand Total:** **`71/71 PASS`**.

### 2.2 APK, DEX & Native ABI Verification (`docs/evidence/omni/unleashed_hotfix_build.txt`)
- Artifact: `dist/HORUS-v10.2.1-UNLEASHED-debug.apk`
- Size: **`107,645,685` bytes** (`102.66 MB`, Phase 4 `arm64-v8a` debug hygiene preserved)
- SHA-256: `DAF9820AC9B68AFA652F3738A3E2A87C3265DEC5F193B36DC6E32E24E922ED4F`
- Hotfix Root Causes Fixed:
  1. `HorusLoudnessEnhancerAdapter.kt:648-689`: Guarded legacy Stage 3a/3b `Equalizer`/`BassBoost` fallback blocks so they no longer disable Unleashed `Equalizer` / `BassBoost` immediately after Stage 3 enables them.
  2. `HorusLoudnessEnhancerAdapter.kt`: Added priority `100` → `0` fallback for `Equalizer`/`BassBoost` creation + `getBandLevel(0)` read-back logging (`UNLEASHED_EQ_CREATED`, `UNLEASHED_EQ`).
  3. `HorusSessionBrain.kt` & `HorusVolumeBoostEngine.kt`: `setBoostPowerTier(...)` now calls `syncUserGlobalStack(...)` and logs `SET_POWER_TIER`.
- DEX: `ZIP testzip(): OK`, `20` valid DEX files, `40,706` `class_defs` (`HorusApplication` in `classes17.dex`).
- Native ABIs: `PACKAGED_ABIS=arm64-v8a`, `NATIVE_SO_COUNT=7`.

### 2.3 Live USB Device Verification (`docs/evidence/omni/unleashed_usb_verify.txt`)
- Device: `qwwkus4tca9xvwj7` (`23117RA68G`, Android `16` / SDK `36`).
- Install: `adb install -r -t` → `Success` (user data preserved).
- Cold Launch: `MainActivity` → `Status: ok`, `LaunchState: COLD`, `TotalTime: 4223 ms`, live `PID 30692`, **`0` crashes**.
- Live `dumpsys media.audio_flinger`: **`Effect ID 31131`** (`Loudness Enhancer`, Session `00000`, `State 003`, `Enabled=y`, `Suspended=n`, `Pid 30692`, `Priority 0`, `Ctrl=yes`, `Locked=yes`) active on `AudioOut_D`.
- **Live HAL Ceiling Probe & Unleashed Stack Listening Verification (`NEEDS_HUMAN`):** Because `CLEAN_STUDIO` is the safe default on cold launch, tapping **`Extreme Direct`** or **`Unleashed Overdrive`** (accepting the one-time disclaimer) in Tab 1 `BOOST` will trigger `probeLoudnessEnhancerHalCeiling()` up to `6000 mB` and attach `Equalizer` (`bandLevelRange[1]`, typically `+1500 mB`) on Session 0, immediately logging `HorusBoost: HAL_CEILING_PROBE` and `HorusBoost: UNLEASHED_EQ` and displaying the exact live numbers on screen.

---

## 3. F2 Claim Ledger

| Claim | Status | Evidence | What is not proven |
|---|---|---|---|
| 3 power tiers (`CLEAN_STUDIO`, `EXTREME_DIRECT` 6000 mB, `UNLEASHED_OVERDRIVE` LE + EQ + optional BassBoost) + atomic release | `TESTED` | `HorusUnleashedOverdriveTest` (4/4 PASS), `unleashed_tests.txt` | Live acoustic loudness on physical speaker/earbuds |
| `HorusSoftClipMaximizer` (`tanh` soft-clipper, finite output, `NaN`/`Inf` sanitization) | `TESTED` | `HorusUnleashedOverdriveTest` (4/4 PASS) | Live Media3 listening evaluation |
| `unleashedOverride = true` keeps warnings non-blocking and disables auto-attenuation while preserving default safe path | `TESTED` | `HorusUnleashedOverdriveTest` (4/4) + `HorusOmniPhase2DspAndSplTest` (7/7) | — |
| 4 frozen tabs & 1:1 EN/AR string parity preserved | `TESTED` | `HorusUiArchitectureAuditTest` (7/7 PASS, 11 new keys) | — |
| Phase 2/3/4 & Security non-regression | `TESTED` | `71/71` unit & regression tests PASS | — |
| Signed ARM64 APK + 20 valid DEX `class_defs` | `TESTED` | `dist/HORUS-v10.2.1-UNLEASHED-debug.apk` (`107,629,301` B, `BF82C1FA...`, 7 `.so`) | Release R8 build |
| USB install (data preserved), cold launch (`PID 30692`, 0 crashes), Session 0 `Effect ID 31131` active | `OBSERVED` | `docs/evidence/omni/unleashed_usb_verify.txt` | User tapping `Unleashed Overdrive` to observe exact `HAL_CEILING_PROBE` mB & `UNLEASHED_EQ` max band level live |
