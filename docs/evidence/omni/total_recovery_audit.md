# HORUS OMNI — Gate 0 Full-App Deep Nano & Micro Forensic Audit

**Mode:** STRICTLY READ-ONLY AUDIT (`Gate 0`) — ZERO source, manifest, Gradle, or APK modifications performed.  
**Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `c630f747e087baeb5932c641d57300b39dabeae8`, `113` dirty/untracked entries preserved)  
**Verified Android Application ID:** `com.horus.audiocompanion` (`android/HorusAudioCompanion/app/build.gradle.kts:20,24`)  
**Host Resources (`OBSERVED`):** `C: 6.20 GB | D: 14.88 GB | F: 2.39 GB | RAM_FREE_MB=2818.5 | FREE_COMMIT_MB=2273.1`  
**Live USB Device (`OBSERVED`):** `qwwkus4tca9xvwj7` (`23117RA68G`, Android 16 / SDK 36, `LIVE_PID=27842`, crash buffer empty, foreground app during passive audit: `app.revanced.android.youtube` — zero input injected)

---

## 1. Executive Summary of Confirmed Root Causes

| ID | Severity | Subsystem | Exact `path:line` | Confirmed Root Cause (`OBSERVED`) |
|---|---|---|---|---|
| **AUD-01** | **P0** | Control Plane / Wiring | `HorusSessionBrain.kt:639,1561,1870`; `MaxBoostViewModel.kt:30-46,70-78`; `HorusViewModel.kt:140-260`; `PlayerViewModel.kt:160-221`; `DspViewModel.kt:68-158` | **Split 4-ViewModel Control Plane & Double-Dispatch:** `HorusControlCoordinator` is wired to only 2 paths (`syncExtremeBoostIndex`, `updateGenesisMasteringConfig`), while `MaxBoostViewModel`, `HorusViewModel`, `PlayerViewModel`, and `DspViewModel` mutate `sessionBrain` / `maxBoostController` directly with zero revision ordering. `MaxBoostViewModel.setBoostIndex` fires `syncExtremeBoostIndex` **twice** per slider drag (once via `controller.state` collector at `:40`, once directly at `:74`). `HorusViewModel.splGuardState` mutates `_genesisMasteringConfig` and calls `sessionBrain.updateGenesisMasteringConfig` as a side-effect inside a `combine` collector. |
| **AUD-02** | **P0** | Audio Engine / DSP | `HorusGenesisMasteringDsp.kt`; `HorusProBassAndHapticEngine.kt`; `HorusMusicPlayer.kt:850`; `HorusMedia3AudioProcessor.kt` | **Unwired Internal PCM DSP & Smart Bass Limiter (`0` Production Call Sites):** `HorusGenesisNanoDspProcessor`, `HorusSmartBassLimiter`, and `HorusHapticBassSyncEngine.analyzeBuffer()` have **ZERO callers** in `HorusMusicPlayer.kt` or `HorusMedia3AudioProcessor.kt`. HORUS-owned PCM playback runs legacy `SoftwarePcmProcessor` without `DEEP_SUB` / `PUNCHY_KICK` / `CLEAN_WARM`, `HorusSmartBassLimiter`, or live haptic analysis. |
| **AUD-03** | **P0** | Session-0 Live Ownership | Live `dumpsys media.audio_flinger` on `qwwkus4tca9xvwj7` (`LIVE_PID=27842`) | **Session-0 Effect Dropped in Background / Competing Booster (`Pid 25464`):** While `app.revanced.android.youtube` played in foreground, `Session 0` had 4 effects (`DAP`, `MiSound`, `EqualizerBundle` owned by third-party `Pid 25464` at `Priority 2147483647`, `Loudness Enhancer` owned by `Pid 25464`) and **ZERO (`0`) effects owned by HORUS (`Pid 27842`)**. When a third-party booster holds Session 0 or an audio patch changes, HORUS loses Session 0 without surfacing the exact competing-owner / reclaim state to the user. |
| **AUD-04** | **P1** | Control Traceability | `HorusViewModel.kt:230-260`; `PlayerViewModel.kt:160-221` | **Untraced Control Callbacks:** `selectEnhancementMode`, `selectPreferredBluetoothCodec`, `selectOutputDeviceClass`, `setBassStrength`, `setPreampDb`, `updateCustomBand`, `selectSoundProfile`, and `resetEqToFlat` bypass `HorusControlCoordinator`, producing zero `HorusControlPlane` events and no revision/route-generation protection. |
| **AUD-05** | **P1** | Haptics / Protected Manifest | `AndroidManifest.xml` (`Select-String "VIBRATE"` = `0` matches) | **Protected Manifest Dependency:** `android.permission.VIBRATE` is not declared in `AndroidManifest.xml`. Per protected-file rules, `AndroidManifest.xml` was NOT edited; hardware vibration must remain truthfully reported as `UNAVAILABLE_PERMISSION_NOT_DECLARED` unless the owner explicitly authorizes a separate Manifest edit. |
| **AUD-06** | **P2** | Adaptive UI & OEM Copy | `HorusApp.kt:535-580`; `OemBatteryGuidance.kt:47-63`; `HorusUnleashedOverdriveCard.kt` | **Incomplete Adaptive Wiring & Legacy Component:** `HorusApp.kt` does not yet pass `showListDetail = adaptiveSpec.useListDetailLayout` and `hingeGapDp = adaptiveSpec.hingeGapDp` to `LibraryHubScreen`. `OemBatteryGuidance.kt` still contains Xiaomi-specific copy instead of neutral OEM guidance. `HorusUnleashedOverdriveCard.kt` is an unused legacy component (`0` callers). |

---

## 2. Six-Subsystem Audit Findings

### 2.1 Control-Plane & State Wiring Audit (Micro + Nano)
- **Active Production Controls Traced (`BOOST`, `EARBUDS`, `LIBRARY`, `LAB_SETTINGS`):**
  - `BoostHeroScreen.kt`: Boost Master Toggle + Boost Index Slider (`MaxBoostViewModel` -> `MaxBoostController` -> double-calls `HorusSessionBrain.syncExtremeBoostIndex`), System Volume Slider, `HorusGenesisMasteringCard` (`HorusViewModel.updateGenesisMasteringConfig` -> `HorusSessionBrain.updateGenesisMasteringConfig`), `HorusAudioPathAndSplCard` (`HorusViewModel.selectOutputDeviceClass` + `togglePinCurrentDeviceAsExternalPa`), `HorusAiEnhancementCard` (`HorusViewModel.selectEnhancementMode`), `BoostEqAccordion` -> `SoundStudioScreen` (`PlayerViewModel` -> `HorusMusicPlayer` + `HorusSessionBrain.updateStudioDsp`).
  - **Defect:** Four separate ViewModels (`MaxBoostViewModel`, `HorusViewModel`, `PlayerViewModel`, `DspViewModel`) mutate audio state independently without routing through `HorusControlCoordinator`.
  - **Already Fixed in Prior Pass (`OBSERVED`):** `PID 4709` `enabled=false` @ `boostIndex=1000` contradiction was patched in `HorusSessionBrain.kt:1553,1866`, and `HorusControlPlane: STATE_COMMITTED` was observed on `PID 27842` for `boost_index_slider`.

### 2.2 Audio Engine & DSP Signal-Path Audit (Nano)
- **Single-Effect Session-0 Contract:** `HorusLoudnessEnhancerAdapter.kt` creates strictly 1 `DynamicsProcessing` (5-stage) on Session 0 with `effectLock`, `isReleased` guard, and `lastKnownGoodGenesisConfig` transactional rollback.
- **Unwired Nano PCM Path (`AUD-02`):** `HorusMusicPlayer.kt` calls `SoftwarePcmProcessor.processStereoInterleavedRange(...)` and never invokes `HorusGenesisNanoDspProcessor` or `HorusSmartBassLimiter`.
- **Mutual Exclusion Risk:** When `HorusMusicPlayer` plays internally, `HorusSessionBrain.setHorusOwnPlaybackActive(true)` is notified, but `Session 0` `DynamicsProcessing` can still remain active simultaneously unless explicitly gated/muted for HORUS-owned PCM streams.

### 2.3 Playback, AudioFocus & Lifecycle Audit (Micro + Nano)
- **Already Fixed in Prior Pass (`OBSERVED`):** `PlaybackFocusController` (`PlaybackLifecycleCoordinator.kt:16-95`) now tracks `isStopped`, preventing `AUDIOFOCUS_LOSS_TRANSIENT` -> `AUDIOFOCUS_GAIN` or `BECOMING_NOISY` from auto-resuming a stopped player; `HorusMusicPlayer.kt` serializes `AudioTrack` teardown behind `trackLock`.
- **Remaining Check:** `HorusMusicPlayer.kt:789` uses `Thread.sleep(25)` inside its paused worker thread (background thread, safe) and `HorusBoostPoc.kt` / `ActiveMicCoordinator.kt` / `HorusLanMultipointEngine.kt` use `Thread.sleep` on worker threads (zero `runBlocking` found anywhere in `app/src/main`!).

### 2.4 Touch, Main-Thread & Performance Audit (Nano)
- **Already Fixed in Prior Pass (`OBSERVED`):** `HorusMusicPlayer.kt:854-863` now throttles `limiterGainReductionDb` emissions to `<= 15 fps` (`>= 66 ms`, `>= 0.25 dB` deadband), eliminating the 90 Hz full-app recomposition storm.
- **Remaining Risk:** `HorusViewModel.splGuardState` (`HorusViewModel.kt:140-165`) triggers `sessionBrain.updateGenesisMasteringConfig(...)` inside a `combine` collector on `viewModelScope` (Main dispatcher!) whenever `maxBoostController.state` or `sessionBrain.state` emits — this must be moved out of the reactive `combine` block in Gate 1!

### 2.5 UI, Typography, Truthful Data & Adaptive/Foldable Audit (Micro)
- **Already Fixed in Prior Pass (`OBSERVED`):**
  - `EarbudsBatteryHeroSection.kt` (`322/325` lines): full-width `maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis` + `FlowRow` actions + truthful `Generic / Unidentified Bluetooth Audio` when unmatched or `< 60%` confidence.
  - `MultipointScreen.kt`: `FlowRow` topology & action buttons (no vertical `OS Bluetooth` collapse), `wrapContentHeight()`, zero `AirPods Pro #2` mock strings in `app/src/main`.
  - `Color.kt`, `HorusApp.kt` TopAppBar & 4 single-line nav tabs, `HorusPersistentMiniPlayer.kt`, `HorusAdaptiveLayout.kt` (full `HorusWindowHeightClass` + `HorusFoldingFeatureSnapshot`).
- **Remaining in Gate 3 (`AUD-06`):** Wire `showListDetail = adaptiveSpec.useListDetailLayout` + `hingeGapDp = adaptiveSpec.hingeGapDp` into `HorusApp.kt` -> `LibraryHubScreen(...)`, neutralize `OemBatteryGuidance.kt` copy, and clean up unused `HorusUnleashedOverdriveCard.kt` references.

### 2.6 Claim Ledger (`Gate 0`)
| # | Claim | Classification | Evidence |
|---|---|---|---|
| 1 | `applicationId` is `com.horus.audiocompanion` | `OBSERVED` | `app/build.gradle.kts:24` |
| 2 | `HorusGenesisNanoDspProcessor` & `HorusSmartBassLimiter` have `0` production callers | `OBSERVED` | `Select-String` across `app/src/main/java` |
| 3 | `HorusControlCoordinator` is only wired in 2 methods; 4 ViewModels mutate state directly | `OBSERVED` | `Select-String` + `MaxBoostViewModel.kt:30-78` |
| 4 | `MaxBoostViewModel.setBoostIndex` double-dispatches `syncExtremeBoostIndex` | `OBSERVED` | `MaxBoostViewModel.kt:40` + `:74` |
| 5 | Live `qwwkus4tca9xvwj7` (`PID 27842`) had 0 HORUS effects on Session 0 while third-party `Pid 25464` held `EqualizerBundle` at `Priority 2147483647` | `VERIFIED ON DEVICE` | Live `dumpsys media.audio_flinger` |
| 6 | `android.permission.VIBRATE` is NOT declared in `AndroidManifest.xml` | `OBSERVED` | `Select-String "VIBRATE"` = 0 matches |
| 7 | Zero `runBlocking` calls exist in `app/src/main/java` | `OBSERVED` | `Select-String "runBlocking"` = 0 matches |

---

## 3. Proposed Gate 1 Plan (Awaiting Explicit Owner Approval)
Upon your approval of **Gate 1**, I will execute ONLY Gate 1 (no Gate 2/3/4 yet):
1. Remove the `MaxBoostViewModel.setBoostIndex` duplicate double-dispatch (`:74`) and remove the side-effect inside `HorusViewModel.splGuardState`'s `combine` collector.
2. Route ALL remaining control groups (`selectEnhancementMode`, `selectPreferredBluetoothCodec`, `selectOutputDeviceClass`, `setBassStrength`, `setPreampDb`, `resetPreamp`, `updateCustomBand`, `selectSoundProfile`, `resetEqToFlat`) through `HorusSessionBrain.controlCoordinator.dispatch(...)` with monotonic revision & route-generation protection.
3. Wire `HorusGenesisNanoDspProcessor` + `HorusSmartBassLimiter` into `HorusMusicPlayer.kt` (owned PCM path) with strict mutual exclusion against Session-0 `DynamicsProcessing` so owned playback is never double-processed.
4. Surface truthful Session-0 competing-owner / reclaim diagnostics when a third-party booster (`Pid 25464`) holds Session 0.
5. Run Gate 1 focused tests + regression suite and report results before asking for Gate 2 approval.
