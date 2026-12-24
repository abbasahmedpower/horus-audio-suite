# HORUS R-12 — Step 2/6 (`R12-Fix1`) Volume Booster Restoration Closeout

- **Date:** 2026-12-23
- **Work Package:** `R12-Fix1` (Step 2 of 6 — Volume Booster Restoration)
- **Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`, `0` staged files)
- **Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion` (`com.horus.audiocompanion`)
- **Connected Physical Device:** Redmi Note 13 Pro (`qwwkus4tca9xvwj7`, model `23117RA68G`, Android 16 / HyperOS 3.0)
- **Overall Status:** `DEVICE_VERIFIED` (Redmi Note 13 Pro / Session 0 single-effect stack & zero-crash launch); Vivo/OnePlus physical OEM verification remains `NEEDS_HUMAN` (no Vivo/OnePlus hardware connected).

---

## 1. Root Causes Fixed (from `r12_nano_micro_forensic_audit.md`)

1. **6-Effect Session-0 Stacking & Post-Limiter Clipping (`HorusLoudnessEnhancerAdapter.kt`):**
   - *Before:* `AndroidLoudnessEnhancerFactory.createMultiStageStack` allocated `DynamicsProcessing`, `LoudnessEnhancer`, `Equalizer`, and `BassBoost` simultaneously on Session 0, routing `40%` gain to `DynamicsProcessing` and `60%` gain to `LoudnessEnhancer` **after** the limiter, plus `+2.5 dB` MBC post-gain push. Live `dumpsys media.audio_flinger` showed 6 stacked effects.
   - *After:*
     - Primary Mode (Android 9+ when `DynamicsProcessing` succeeds and `hasControl() == true`): allocates **ONE single `DynamicsProcessing` instance** with AIDL-safe band counts (`10`-band Pre-EQ, `3`-band MBC, `0.0 dB` MBC boost post-gain, brickwall protective Limiter `-1.0 dB` threshold, `1.5 ms` attack, `80.0 ms` release, `25:1` ratio, `0.0 dB` post-gain). Routes 100% of boost inside `DynamicsProcessing` and does **not** instantiate or enable `LoudnessEnhancer`, `Equalizer`, or `BassBoost` alongside it.
     - Fallback Mode (Vivo / OnePlus / OEM devices where `DynamicsProcessing` is unavailable or `hasControl() == false`): cleanly releases `DynamicsProcessing` and falls back to **ONE single `LoudnessEnhancer`** with a smooth anti-clipping perceptual curve (linear `0..12 dB`, soft knee capped at `18.0 dB`).
2. **Binder IPC Storm & Slider Lag (`HorusLoudnessEnhancerAdapter.kt`, `HorusVolumeBoostEngine.kt`, `MaxBoostViewModel.kt`):**
   - *Before:* Every slider drag tick triggered 15+ redundant Binder IPC calls per tick across all stages, plus duplicate synchronous `sessionBrain.syncBoostParameters(...)` calls in `MaxBoostViewModel`.
   - *After:*
     - Added minimal-IPC delta cache in `HorusMultiStageEffectHandle` (`lastDpInputGainDb`, `lastDpEnabled`, `lastDpLimiterConfigured`, `lastDpMbcStateKey`, `lastDpPreEqHash`, `lastLeMb`, `lastLeEnabled`) so steady slider drags emit only the single changed gain IPC.
     - Added latest-wins slider coalescing (`AtomicReference<Int?>` + `AtomicBoolean`) on a single-threaded `ScheduledExecutorService` in `HorusVolumeBoostEngine.setIntensity(percent)` so rapid drags never queue stale ticks and always converge on the final target.
     - Removed duplicate synchronous `sessionBrain.syncBoostParameters(...)` calls from `MaxBoostViewModel.setVolumeBoostEnabled()` and `setVolumeBoostPercent()` (single unified state-flow collector path).
3. **External-App Session Persistence & Control-Loss Recovery (`HorusLoudnessEnhancerAdapter.kt`, `HorusVolumeBoostEngine.kt`):**
   - Added both `OnControlStatusChangeListener` and `OnEnableStatusChangeListener` on active effect handles to detect OEM/external-app control revocation or silent disablement.
   - Added bounded Session-0 control-loss reclaim in `HorusVolumeBoostEngine` (`maxGlobalReclaimAttempts = 3`, linear backoff `250 ms * attempt`, resets to `0` on successful attach; stays completely idle when boost is OFF).

---

## 2. Exact Changed Files (Step 2/6 Only)

| File | Change |
|---|---|
| `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusLoudnessEnhancerAdapter.kt` | Single-effect Primary DP / Fallback LE factory, AIDL-safe band counts & brickwall limiter, zero post-limiter LE stacking, delta-IPC cache, control + enable status listeners |
| `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusVolumeBoostEngine.kt` | `ScheduledExecutorService`, latest-wins slider coalescing, bounded Session-0 control-loss reclaim (idle when boost OFF) |
| `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/viewmodel/MaxBoostViewModel.kt` | Removed duplicate synchronous `sessionBrain.syncBoostParameters(...)` IPC calls |
| `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/boost/HorusExternalBoostHardeningTest.kt` | Updated `multiStageDspMapper_splitsGainAppliesNightModeAndMutesCleanly` for single-engine zero-LE-stacking contract |
| `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/boost/R12VolumeBoosterRestorationTest.kt` | **NEW:** 4 deterministic unit tests (Primary DP zero LE stacking & limiter/band constants, OEM fallback LE anti-clipping curve, 50-tick rapid slider coalescing, bounded control-loss reclaim & idle-when-OFF) |

### Protected Boundaries Verified Untouched
- Video files (`media/video/*`, `HorusVideoPlayerHost.kt`, `HorusVideoScreen.kt`) — untouched (Step 3).
- `HorusApplication.kt`, Sentry config, `AndroidManifest.xml` — untouched (Step 4).
- AI / ANC files (`HorusAudioIntelligence.kt`, `HorusVirtualAncEngine.kt`, etc.) — untouched (Step 5).
- `BleScannerManager.kt`, `:earbuds-core`, `R11 Waves 1–3` contracts/tests, `HorusSettingsScreen.kt`, `settings.gradle.kts`, desktop, `.cursor/`, `.gemini/`, `AGENTS.md` — untouched.
- Zero Git writes (`0` staged files), zero GATT writes, zero `gradlew clean`.

---

## 3. Verification Evidence

### 3.1 Unit Tests (`UNIT`) — `VERIFIED`
- Command: `.\gradlew.bat :earbuds-core:test :app:testDebugUnitTest --tests "com.horus.audiocompanion.audio.*" --tests "com.horus.audiocompanion.bluetooth.*" --tests "com.horus.audiocompanion.ui.HorusUiArchitectureAuditTest" --tests "com.horus.audiocompanion.HorusSecurityAuditTest" --tests "com.horus.audiocompanion.media.video.HorusVideoHotfixRegressionTest"` (C1-only low-RAM profile)
- Exit code: `0` (`BUILD SUCCESSFUL in 7m`)
- `:earbuds-core:test`: **27 / 27 PASS** (`7` suites, `0` failures, `0` errors)
- Focused `:app:testDebugUnitTest`: **237 / 237 PASS** (`51` suites, `0` failures, `0` errors, including **4 / 4** `R12VolumeBoosterRestorationTest`)
- Raw log: `docs/evidence/r-12/r12_fix1_tests.txt`

### 3.2 Debug APK Assembly & Binary DEX `class_defs` Proof (`COMPILE` / `STATIC`) — `VERIFIED`
- Command: `.\gradlew.bat :app:assembleDebug` -> `BUILD SUCCESSFUL in 1m 1s` (`ASSEMBLE_EXIT=0`)
- Raw log: `docs/evidence/r-12/r12_fix1_assemble.txt`
- Dist APK: `dist/HORUS-v10.2.1-R12-Fix1-debug.apk`
- Size: `87,392,882` bytes (`2026-12-23 19:35:04`)
- SHA-256: `9C7DD2E0530DCFC1243C434F3FE27C85607C33899BAF4B5E52E5F937F13C2C83`
- `verify_dex_classdefs.py` (`DEX_EXIT=0`):
  - `ZIP testzip(): OK`
  - All `19` `classes*.dex` entries `[OK]` (Adler32 + SHA-1 + `file_size` valid, `TOTAL_CLASS_DEFS=40405`)
  - `Lcom/horus/audiocompanion/HorusApplication;` => `classes16.dex`
  - `Lcom/horus/audiocompanion/MainActivity;` => `classes16.dex`
  - `Lcom/horus/audiocompanion/viewmodel/HorusViewModel;` => `classes11.dex`
  - `Lcom/horus/audiocompanion/ui/components/ChargingCaseAndDiagnosticsSectionKt;` => `classes9.dex`
  - `Lcom/horus/earbudscore/ChargingCaseIntelligenceEngine;` => `classes2.dex`

### 3.3 Live USB Device Verification (`ON_DEVICE` on `qwwkus4tca9xvwj7`) — `VERIFIED`
- Install: `adb -s qwwkus4tca9xvwj7 install -r -t dist\HORUS-v10.2.1-R12-Fix1-debug.apk` -> `Success` (`INSTALL_EXIT=0`, user data preserved)
- Launch: `am start -W -n com.horus.audiocompanion/.MainActivity` -> `Status: ok`, `LaunchState: COLD`, `TotalTime: 6590`
- Liveness: `pidof com.horus.audiocompanion` -> `PID=9689`
- Crash logcat (`logcat -d -b crash`): `<empty - ZERO crashes>`
- Live `dumpsys media.audio_flinger`:
  ```text
  9689  10720  com.horus.audiocompanion
  1 Effect Chains
      - TYPE: 7261676f-6d75-7369-6364-28e2fd3ac39e
      - name: DynamicsProcessing
  ```
  Confirmed **1 single `DynamicsProcessing` effect** attached (down from **6 stacked effects** in Step 1 baseline; zero `LoudnessEnhancer`, zero `EqualizerBundle`, zero `BassBoost` stacked).
- Raw log: `docs/evidence/r-12/r12_fix1_usb_smoke.txt`

---

## 4. Remaining `NEEDS_HUMAN` Items
- **Auditory / Subjective Listening Test (Redmi Note 13 Pro):** Play music in YouTube/Spotify/local player, drag boost slider across `0% -> 100% -> 200%`, and confirm smooth instant response with zero clipping and persistence across track/app switches.
- **Physical Vivo / OnePlus / OPPO / realme OEM Testing:** `NEEDS_HUMAN` — no Vivo/OnePlus hardware connected; fallback single-`LoudnessEnhancer` path is `UNIT_TEST_VERIFIED` only.
