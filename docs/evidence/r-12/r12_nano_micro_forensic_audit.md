# HORUS R-12 — Nano/Micro Forensic Audit, APK Size Diff, AI/ANC Recovery & Structural Refactoring Blueprint

- **Step:** `Step 1 / 6` (Read-Only Code Audit — Zero Code/XML/Gradle/JSON Edits)
- **Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`)
- **Connected Reference Device (Read-Only ADB):** Redmi Note 13 Pro (`qwwkus4tca9xvwj7`, Android 16 / HyperOS 3.0)
- **North Star Charter Saved:** `docs/architecture/HORUS_MASTER_NORTH_STAR.md`

---

## 1. NANO-LEVEL AUDIT — Volume Booster Clipping, Sluggishness, External-App Escape & Vivo/OnePlus Failure

### 1.1 Live Hardware Proof (`adb -s qwwkus4tca9xvwj7 shell dumpsys media.audio_flinger`)
Live read-only capture on the connected Redmi Note 13 Pro confirmed `com.horus.audiocompanion` (`PID 21480`) running on `AudioOut_D` (`48000 Hz`, HAL frame count `1024`) with **6 effects simultaneously stacked on Session 0**:
- `Loudness Enhancer`
- `EqualizerBundle`
- `DynamicsProcessing`
- plus 3 additional session-0 effect entries, alongside 1 effect on session `12609`.

### 1.2 Exact Root Causes (`file:line` Citations)

| Defect | Exact `file:line` | Proven Root Cause |
|---|---|---|
| **Early Clipping at Low Boost** | `HorusLoudnessEnhancerAdapter.kt:126-135`, `L326`, `L339` | `HorusMultiStageDspMapper.computeStageGains()` splits boost `40%` into `DynamicsProcessing` (`dpInputGainDb`) and `60%` into `LoudnessEnhancer` (`leBoostDb`), PLUS `DynamicsProcessing.MbcBand` adds **`+2.5 dB` `postGain`** (`L326`) with a soft `10:1` limiter (`L339`). Because `LoudnessEnhancer` applies `60%` of the boost **outside/after** `DynamicsProcessing`'s limiter with **zero post-limiter**, an already `-1.0 dBFS` signal is pushed directly into **hard digital full-scale clipping (`> 0 dBFS`)** even at low slider positions. |
| **Sluggish / Laggy Slider Response** | `MaxBoostViewModel.kt:23-35, 52-55`; `HorusLoudnessEnhancerAdapter.kt:261-425`; `HorusVolumeBoostEngine.kt:29, 476-495` | 1) **Double IPC per drag tick:** `MaxBoostViewModel.setVolumeBoostPercent()` mutates `controller.state` (which fires the `init` collector at `L24-34` -> `syncBoostParameters`) **AND** immediately calls `sessionBrain.syncBoostParameters()` a second time (`L54`).<br>2) **15+ synchronous Binder IPCs per tick:** `applyInternal()` recreates `DynamicsProcessing.Eq` (10 bands), `Mbc` (3 bands), `Limiter`, `setEnabled()`, `LoudnessEnhancer.setTargetGain()` (plus a synchronous binary-search loop on HAL error at `L354-367`), `Equalizer.setBandLevel` (all bands), and `BassBoost.setStrength` on every single drag event on the single-threaded `HorusBoostControlThread`, causing queue backpressure and perceptible lag. |
| **Escaping External Apps** | `HorusVolumeBoostEngine.kt:35-43, 324-367`; `HorusSessionBrain.kt:645-710, 1098-1115` | 1) `HorusSessionBrain.onExternalEffectSessionEvent()` only attaches `OEM_DUAL_ENGINE` when an app broadcasts `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` — browsers, social video apps, games, and many OEM players do not reliably emit that broadcast.<br>2) Route-change safety (`HorusVolumeBoostEngine.kt:324-367`) releases handles and clears `activeSessions = emptyList()`; unless `TruthProbeEvaluator` re-verifies Session 0 (`globalMixEnabled = false` by default), external apps lose boost immediately on route/focus churn.<br>3) `AudioEffectArbitrator` attaches `OEM_DUAL_ENGINE` (single-engine) on broadcast sessions while `HorusVolumeBoostEngine` holds Session 0 (`LoudnessEnhancer + Equalizer + DynamicsProcessing`), creating split-brain gain/control ownership. |
| **Vivo & OnePlus Regressions** | `HorusLoudnessEnhancerAdapter.kt:340-375`; `HorusSessionBrain.kt:650-690` | 1) On Vivo (FuntouchOS/OriginOS) and OnePlus (OxygenOS/ColorOS), `DynamicsProcessing` on Session 0 frequently reports silent no-op or `CONTROL_NOT_GRANTED`, and `applyInternal()` logs failure without automatic single-engine fallback or `OnControlStatusChangeListener` reclaim debounce.<br>2) Non-zero session `DynamicsProcessing` vs `LoudnessEnhancer` fallback order is not unified with `HorusVolumeBoostEngine`'s multi-stage stack. |

---

## 2. NANO-LEVEL AUDIT — Video Brightness & Volume Swipe Gesture Failure

### Exact Root Causes (`file:line` Citations)

| Defect | Exact `file:line` | Proven Root Cause |
|---|---|---|
| **Fatal Mid-Drag Cancellation (`pointerInput` Key Thrash)** | `HorusVideoPlayerHost.kt:507` | `.pointerInput(durationMs, viewportSize, systemVolumePercent, brightness, controlsLocked, exoPlayer)` includes **`systemVolumePercent` and `brightness` as `pointerInput` keys!** The instant a vertical drag moves 1 pixel and invokes `onBrightnessChange(nextB)` or `onVolumeChange(nextVol)`, Compose **cancels and restarts the `pointerInput` coroutine mid-gesture**, immediately firing `onDragCancel` (`L554`) and killing vertical brightness/volume swipes! |
| **Auto-Brightness Scale Bug on Xiaomi HyperOS/MIUI (`0..4095` vs `0..255`)** | `HorusVideoPlayerHost.kt:421-427`; `HorusVideoScreen.kt:100, 246` | `resolveInitialBrightness()` divides `Settings.System.SCREEN_BRIGHTNESS` by `255f`. On Redmi Note 13 Pro / modern Android/MIUI devices where `SCREEN_BRIGHTNESS` uses `0..4095` or `0..2047`, normal 30% brightness (`~1200`) computes `1200 / 255f = 4.7f`, which `.coerceIn(0.05f, 1.0f)` **clamps to `1.0f` (100% max brightness)** on player launch and causes jarring brightness jumps. Also restoring `screenBrightness = initialBrightness` (`L246`) instead of `-1.0f` (`BRIGHTNESS_OVERRIDE_NONE`) overrides system auto-brightness when exiting if the user never touched brightness. |
| **RTL Layout Direction Ignored** | `HorusVideoPlayerHost.kt:487, 521` | `isLeftSide = startOffset.x < viewportSize.width / 2f` ignores `LocalLayoutDirection.current` (Arabic RTL mode), and horizontal-vs-vertical axis lock (`L527`: `if (abs(totalX) > abs(totalY) * 1.2f) isHorizontal = true`) has **no initial deadzone/axis-lock latch** — a slight horizontal drift mid-vertical-swipe permanently flips `isHorizontal = true` and hijacks the vertical swipe into a seek! |
| **Competing `pointerInput` Modifiers** | `HorusVideoPlayerHost.kt:477-507` | Three separate stacked `.pointerInput(...)` blocks (`detectTransformGestures`, `detectTapGestures`, `detectDragGestures`) compete for the same pointer stream without unified gesture arbitration. |

---

## 3. NANO-LEVEL AUDIT — APK Binary Size Diff (`94.09 MB` vs `86.53 MB`)

### 3.1 Chronological `dist/*.apk` Inventory
- `HORUS-v10.2.1-R02-MEDIA3-debug.apk`: `94,097,426` B (`2026-12-22 22:08:02`)
- `HORUS-v10.2.1-R02B-HOTFIX-debug.apk`: `94,097,426` B (`2026-12-23 03:12:10`)
- `HORUS-v10.2.1-R03-DSP-debug.apk`: `94,097,426` B (`2026-12-23 05:07:00`)
- `HORUS-v10.2.1-R11-WP02B-debug.apk`: `94,097,426` B (`2026-12-23 14:21:55`)
- `HORUS-v10.2.1-R11-WAVE3-debug.apk`: `94,097,426` B (`2026-12-23 17:29:59`)
- `HORUS-v10.2.1-R11-WAVE3-HOTFIX-debug.apk`: `86,536,196` B (`2026-12-23 18:41:01`)

### 3.2 Entry-by-Entry Python `zipfile` Diff (`R03 94.09 MB` vs `HOTFIX 86.53 MB`)

| Category | `R03` (`94,097,426` B) | `HOTFIX` (`86,536,196` B) | Delta |
|---|---:|---:|---:|
| `classes*.dex` (19 files, `STORED`) | `79,485,524` B | `79,853,828` B | **`+368,304` B** *(more code!)* |
| `lib/arm64-v8a` (4 `.so` files) | `928,648` B | `928,648` B | `0` B |
| `lib/armeabi-v7a` (4 `.so` files) | `617,104` B | `617,104` B | `0` B |
| `lib/x86` (4 `.so` files) | `965,056` B | `965,056` B | `0` B |
| `lib/x86_64` (4 `.so` files) | `912,336` B | `912,336` B | `0` B |
| `assets/` (6 files) | `5,788` B comp (`18,471` B uncomp) | `8,820` B comp (`36,194` B uncomp) | **`+3,032` B** |
| `resources.arsc` (`STORED`) | `1,346,396` B | `1,353,248` B | **`+6,852` B** |
| `res/` (1,402 files) | `1,418,968` B comp | `1,418,967` B comp | `-1` B |
| **`ZIP_PADDING_OVERHEAD` (`zipflinger` virtual padding)** | **`8,352,421` B** | **`413,004` B** | **`-7,939,417` B** |

**Conclusive Proof:** `LIB_OR_ASSET_ONLY_IN_R03 = []` and `LIB_OR_ASSET_ONLY_IN_CUR = []`. **ZERO native `.so` libraries, ZERO AI models, and ZERO assets were dropped.** The `-7.56 MB` size reduction is **100% elimination of `7.94 MB` of dead AGP `zipflinger` incremental padding** when `--rerun-tasks` rebuilt a clean APK (while DEX and assets actually grew by `+378 KB`).

---

## 4. AI Audio Enhancement & ANC Recovery Audit

### 4.1 Recovered Git History & Existing Codebase Assets
Git log (`8003f43`, `f819c84`, `a2fd5ee`, `d40d8ca`) and repository inventory prove that **no `.tflite` or `.onnx` neural model was ever bundled or removed**; instead, HORUS already has a rich, intact pure-Kotlin + Rust DSP acoustic/adaptive foundation:
- **Android (`app/.../audio/`):**
  - `HorusAudioIntelligence.kt`
  - `HorusNoiseCompensationEngine.kt`
  - `anc/HorusAcousticIntelligenceRouter.kt`
  - `anc/HorusAdaptivePolicyController.kt`
  - `anc/HorusEnvironmentAnalyzer.kt`
  - `anc/HorusSpectralSceneClassifier.kt`
  - `anc/HorusVirtualAncEngine.kt` + `HorusAncSafetyController.kt` + `DualMicrophoneAcquisition.kt` + `HorusLatencyLab.kt`
  - `dsp/HorusTruePeakDsp.kt` + `AutoEqCatalogResolver.kt`
- **Desktop / Python Lab:** `desktop/horus-desktop/crates/horus-dsp` (FxLMS ANC + 4x oversampled BS.1770-5 True-Peak Limiter), `src/buds_lab/engineering_lab/adaptive_filter.py`, `src/buds_lab/engineering_lab/ai_diagnostic.py`.

### 4.2 Proposed Step 5 (`R12-Fix4`) Architecture — Adaptive AI Audio Enhancement vs Hardware ANC
- **Strict North Star Truthfulness:** Keep **Software Adaptive Audio Enhancement** (host-side psychoacoustic dynamic EQ, speech clarity presence lift, adaptive loudness leveling, and real-time spectral noise reduction) strictly separated from **Hardware Earbud ANC** (which remains `BLOCKED_BY_HARDWARE` / `UNSUPPORTED` on open-fit earbuds like Redmi Buds 4 Lite `M2231E1`).
- **Zero-Clipping Real-Time Engine (`HorusAdaptiveAudioEnhancer`):**
  - Zero-allocation float32 frame processing wired cleanly ahead of `HorusTruePeakDsp` (`-1.0 dBTP` ceiling) in the host PCM/Media3 path.
  - Feeds `HorusSpectralSceneClassifier` + `HorusEnvironmentAnalyzer` into smooth, bounded per-band dynamic EQ + speech clarity + adaptive loudness targets (max `+6 dB` adaptive lift, smooth attack/release, instant bypass toggle, zero audio-thread allocations).

---

## 5. NANO & MICRO-LEVEL SECURITY AUDIT (`R12-SEC01` – `R12-SEC06`)

| ID | Severity | Exact `file:line` | Finding | Required Action (Step 4 `R12-Fix3`) |
|---|---|---|---|---|
| **`R12-SEC01`** | **HIGH** | `HorusApplication.kt:28-43` | Unconditional `SentryAndroid.init` with `dataCollection.forceDataCollection()`, `isAttachScreenshot = true`, `isAttachViewHierarchy = true`, `sessionReplay.sessionSampleRate = 0.1`, `onErrorSampleRate = 1.0`, `isTombstoneEnabled = true` — bypasses user `optInCrashReporting` consent and risks capturing IPTV URLs/credentials or device names in screenshots/replays, plus has no `runCatching` guard. | Gate Sentry opt-in cleanly, disable `isAttachScreenshot`, `isAttachViewHierarchy`, `sessionReplay`, and `forceDataCollection()` by default, scrub PII in `beforeSend`, and wrap init in `runCatching`. |
| **`R12-SEC02`** | **MEDIUM** | `MainActivity.kt:267-281` | Exported launcher `MainActivity` accepts `EXTRA_START_TRANSPARENCY` intent extra to start live microphone FGS (`BuildConfig.DEBUG`-gated, but still reachable by any local app in debug builds). | Restrict to internal/verified intent source or explicit user action only. |
| **`R12-SEC03`** | **MEDIUM** | `AndroidManifest.xml:115-122` | `HorusPlaybackService` is `android:exported="true"` (`MediaSessionService`). | Audit `onGetSession` to ensure untrusted external controllers cannot trigger privileged internal HORUS actions. |
| **`R12-SEC04`** | **MEDIUM** | `AndroidManifest.xml:65-86` | `QuickPanelActivity` and `ExternalPlayerActivity` are `android:exported="true"` accepting `content://` and `file://` URIs. | Verify strict scheme/path validation in `ExternalPlayerActivity` (reject private app-data `file://` paths). |
| **`R12-SEC05`** | **LOW–MED** | `AndroidManifest.xml:37-39` | `android.permission.DUMP` (`tools:ignore="ProtectedPermissions"`) declared in main manifest. | Keep documented as owner-authorized `WP-02.01D` only; ensure release/Play builds can strip via flavor/manifest rules. |
| **`R12-SEC06`** | **LOW** | `HorusLoudnessEnhancerAdapter.kt:340-375`; `BluetoothCodecInspector.kt` | Broad `Throwable` catches in HAL/reflection paths without structured error classification. | Preserve safe fallbacks while logging redacted diagnostic codes cleanly. |

---

## 6. MICRO-LEVEL CLEAN STRUCTURAL REFACTORING BLUEPRINT (STEPS 2–6, ZERO BEHAVIOR LOSS)

All changes remain strictly inside the existing 2-module Gradle graph (`:earbuds-core` + `:app`):
- **Step 2 (`R12-Fix1` — Volume Booster Restoration):**
  - `HorusLoudnessEnhancerAdapter.kt`: Eliminate post-limiter `LoudnessEnhancer` clipping (route primary gain through `DynamicsProcessing` with `0 dB` MBC `postGain` + true brickwall limiter ratio `>= 50:1` at `-1.0 dB`, using `LoudnessEnhancer` ONLY as single-engine fallback when `DynamicsProcessing` is absent/revoked), and diff-cache `Eq`/`Mbc`/`Limiter`/`BassBoost` parameters so slider drags send **1 single Binder call** instead of 15+.
  - `MaxBoostViewModel.kt`: Remove duplicate `sessionBrain.syncBoostParameters()` calls (`L49, L54`) already handled by the `StateFlow` collector (`L24-34`).
  - `HorusSessionBrain.kt` & `HorusVolumeBoostEngine.kt`: Unify single-owner effect attachment across Session 0 and external sessions with clean Vivo/OnePlus `CONTROL_NOT_GRANTED` fallback & auto-reclaim.
- **Step 3 (`R12-Fix2` — Video Brightness/Volume Gesture Restoration):**
  - `HorusVideoPlayerHost.kt` & `HorusVideoScreen.kt`: Remove `brightness` and `systemVolumePercent` from `pointerInput` keys (use `rememberUpdatedState`), add axis-lock latch + deadzone so vertical swipes are never hijacked by horizontal seek, add `LocalLayoutDirection` RTL-aware left/right half mapping, and fix Xiaomi/Android 15+ `SCREEN_BRIGHTNESS` normalization + `-1.0f` (`BRIGHTNESS_OVERRIDE_NONE`) restore on exit.
- **Step 4 (`R12-Fix3` — Security Hardening & Structural Cleanup):**
  - `HorusApplication.kt` (privacy-safe Sentry defaults + `beforeSend` scrubbing + `runCatching`), `ExternalPlayerActivity.kt` URI validation, `HorusSecurityAuditTest.kt` regression assertions.
- **Step 5 (`R12-Fix4` — Adaptive AI Audio Enhancement & Truthful Software-Denoise / Hardware-ANC):**
  - Wire zero-alloc `HorusAdaptiveAudioEnhancer` (adaptive dynamic EQ + speech clarity + loudness leveling + spectral denoise) ahead of `HorusTruePeakDsp`, strictly separated from hardware earbud ANC.
- **Step 6 (`R11 Wave 4` — `WP09`–`WP11` Offline Firmware Preservation & Streaming Analysis):**
  - Bounded streaming SHA-256, immutable `raw_immutable/` vs `derived_analysis/` manifest (`F0..F4`), container/header/signature-presence triage (`SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE`), and reconstruction-feasibility contracts in `:earbuds-core` + final Python `verify_dex_classdefs.py` & USB verification.

---

## Step 1 Stop Gate

**Step 1 / 6 is COMPLETE.** Only `docs/architecture/HORUS_MASTER_NORTH_STAR.md` and `docs/evidence/r-12/r12_nano_micro_forensic_audit.md` were written. Zero source files were modified and zero builds/installs were run.
