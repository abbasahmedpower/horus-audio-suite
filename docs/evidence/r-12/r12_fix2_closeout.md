# HORUS R-12 — Step 3/6 (`R12-Fix2`) Video Brightness & Volume Gesture Restoration Closeout

- **Date:** 2026-12-23
- **Work Package:** `R12-Fix2` (Step 3 of 6 — Video Brightness & Volume Swipe Gesture Restoration)
- **Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`, `0` staged files)
- **Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion` (`com.horus.audiocompanion`)
- **Connected Physical Device:** Redmi Note 13 Pro (`qwwkus4tca9xvwj7`, model `23117RA68G`, Android 16 / HyperOS 3.0)
- **Overall Status:** `UNIT_TEST_VERIFIED` + `BUILD_VERIFIED` + `ON_DEVICE` launch smoke `VERIFIED` (zero crashes); interactive touch swipe verification on live video playback remains `NEEDS_HUMAN`.

---

## 1. Root Causes Fixed (from `r12_nano_micro_forensic_audit.md`)

1. **Mid-Drag Coroutine Cancellation (`HorusVideoPlayerHost.kt`):**
   - *Before:* `.pointerInput(durationMs, viewportSize, systemVolumePercent, brightness, controlsLocked, exoPlayer)` restarted the pointer-input coroutine on every `brightness` or `systemVolumePercent` update, cancelling `detectDragGestures` mid-swipe. Additionally, `detectTransformGestures` ran ahead of `detectDragGestures` and could consume single-finger pan deltas.
   - *After:* Converted `Modifier.horusVideoGestures(...)` to `@Composable` using `rememberUpdatedState(...)` for all dynamic state & callbacks (`brightness`, `systemVolumePercent`, `durationMs`, `speed`, `viewportSize`, lambdas). All three `.pointerInput(...)` blocks now key strictly on `(controlsLocked, exoPlayer)` only. Pinch-to-zoom only consumes when `pressedCount >= 2`, so single-finger brightness/volume/seek drags are never stolen.
2. **Xiaomi / MIUI / HyperOS High-Range Brightness Clamping & Stuck Manual Brightness (`HorusVideoGestureController.kt`, `HorusVideoPlayerHost.kt`, `HorusVideoScreen.kt`):**
   - *Before:* `Settings.System.SCREEN_BRIGHTNESS / 255f` clamped HyperOS/MIUI `0..4095` mid-range values (e.g., `2048 / 255 = 8.03f`) straight to `1.0f` (`100%`), and `HorusVideoScreen.kt` `DisposableEffect.onDispose` wrote `initialBrightness` back to `window.attributes.screenBrightness` instead of restoring system auto-brightness.
   - *After:*
     - `HorusVideoGestureController.normalizeInitialBrightness(...)` preserves explicit window brightness (`0.01f..1.0f`) across consecutive swipes, and when `window.attributes.screenBrightness < 0f` (system auto-brightness), normalizes `Settings.System.SCREEN_BRIGHTNESS` against Android's `config_screenBrightnessSettingMaximum` resource (with OEM range heuristics `255` / `2047` / `4095` / `16383` when max is unavailable) and safe `0.5f` fallback.
     - `HorusSurfaceRebindPolicy.restoreSystemBrightness(context)` restores `WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE` (`-1f`) in `HorusVideoScreen.kt`'s `DisposableEffect.onDispose`.
3. **Physical-Side RTL/LTR Parity, Edge Margin Guard & Strict Axis-Lock Latching (`HorusVideoGestureController.kt`, `HorusVideoPlayerHost.kt`):**
   - Physical screen X coordinates (independent of Arabic `LayoutDirection.Rtl`): Left (`< 42%` width) = Brightness, Right (`> 58%` width) = Volume, Center (`42%..58%`) / horizontal win = Seek; `20.dp` edge margin protects system back/nav gestures.
   - `12.dp` touch-slop axis lock latches `BRIGHTNESS`, `VOLUME`, or `SEEK` immutably for the pointer gesture so diagonal drift never switches brightness into seeking mid-swipe.
   - Continuous fractional volume accumulator dispatches integer `onVolumeChange` only on step changes (eliminating redundant `AudioManager` IPC while keeping smooth fractional HUD feedback).

---

## 2. Exact Changed Files (Step 3/6 Only)

| File | Change |
|---|---|
| `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoGestureController.kt` | **NEW:** Pure-JVM gesture controller (`VideoGestureZone`, `VideoGestureAxisLock`, `normalizeInitialBrightness`, `classifyPhysicalZone`, `resolveAxisLock`, `computeBrightnessForDrag`, `computeVolumeNormalizedForDrag`, `volumeNormalizedToPercent`) |
| `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoPlayerHost.kt` | `@Composable Modifier.horusVideoGestures` with stable `(controlsLocked, exoPlayer)` keys + `rememberUpdatedState`, multi-touch-only pinch zoom, HyperOS brightness resolution, `restoreSystemBrightness` (`BRIGHTNESS_OVERRIDE_NONE`), physical-side zones & axis-lock latching |
| `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoScreen.kt` | Replaced stuck `initialBrightness` exit restore with `HorusSurfaceRebindPolicy.restoreSystemBrightness(context)` (`+1/-4` lines) |
| `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/media/video/R12VideoGestureRestorationTest.kt` | **NEW:** 5 deterministic unit & static regression tests (HyperOS/MIUI `0..4095` normalization, drag clamp `[0.01f, 1.0f]` & NaN safety, LTR/RTL physical zone parity + edge guard, strict axis-lock latching, static check forbidding `brightness`/`systemVolumePercent`/`durationMs`/`viewportSize` as `.pointerInput` keys) |

### Protected Boundaries Verified Untouched
- All Step 2 (`R12-Fix1`) audio booster files (`HorusLoudnessEnhancerAdapter.kt`, `HorusVolumeBoostEngine.kt`, `MaxBoostViewModel.kt`, `HorusSessionBrain.kt`, `AudioEffectArbitrator.kt`, `HorusPlaybackService.kt`) and `R-03` DSP files — untouched.
- `HorusApplication.kt`, Sentry config, `AndroidManifest.xml` (Step 4) — untouched.
- AI / ANC files (Step 5) — untouched.
- `BleScannerManager.kt`, `:earbuds-core`, `R11 Waves 1–3`, `HorusSettingsScreen.kt`, `settings.gradle.kts`, desktop, `.cursor/`, `.gemini/`, `AGENTS.md` — untouched.
- Zero Git writes (`0` staged files), zero GATT writes, zero `gradlew clean`.

---

## 3. Verification Evidence

### 3.1 Unit Tests (`UNIT`) — `VERIFIED`
- Command: `.\gradlew.bat :earbuds-core:test :app:testDebugUnitTest --tests "com.horus.audiocompanion.media.video.*" --tests "com.horus.audiocompanion.audio.*" --tests "com.horus.audiocompanion.bluetooth.*" --tests "com.horus.audiocompanion.ui.HorusUiArchitectureAuditTest" --tests "com.horus.audiocompanion.HorusSecurityAuditTest"` (C1-only low-RAM profile)
- Exit code: `0` (`BUILD SUCCESSFUL in 4m 9s`)
- `:earbuds-core:test`: **27 / 27 PASS** (`7` suites, `0` failures, `0` errors)
- Focused `:app:testDebugUnitTest`: **278 / 278 PASS** (`61` suites, `0` failures, `0` errors, including **5 / 5** `R12VideoGestureRestorationTest`, `HorusVideoHotfixRegressionTest`, `R12VolumeBoosterRestorationTest`, `HorusUiArchitectureAuditTest`, `HorusSecurityAuditTest`)
- Raw log: `docs/evidence/r-12/r12_fix2_tests.txt`

### 3.2 Debug APK Assembly & Binary DEX `class_defs` Proof (`COMPILE` / `STATIC`) — `VERIFIED`
- Command: `.\gradlew.bat :app:assembleDebug` -> `BUILD SUCCESSFUL in 57s` (`ASSEMBLE_EXIT=0`)
- Raw log: `docs/evidence/r-12/r12_fix2_assemble.txt`
- Dist APK: `dist/HORUS-v10.2.1-R12-Fix2-debug.apk`
- Size: `88,421,882` bytes (`2026-12-23 19:49:34`)
- SHA-256: `23F5AFFBE8BE8C7D5920748E24EFB5AD136EEE619F6D7DB12D913CDFAC36DA97`
- `verify_dex_classdefs.py` (`DEX_EXIT=0`):
  - `ZIP testzip(): OK`
  - All `19` `classes*.dex` entries `[OK]` (`TOTAL_CLASS_DEFS=40410`)
  - `Lcom/horus/audiocompanion/HorusApplication;` => `classes16.dex`
  - `Lcom/horus/audiocompanion/MainActivity;` => `classes16.dex`
  - `Lcom/horus/audiocompanion/viewmodel/HorusViewModel;` => `classes11.dex`

### 3.3 Live USB Device Verification (`ON_DEVICE` on `qwwkus4tca9xvwj7`) — `VERIFIED` (Launch Smoke)
- Install: `adb -s qwwkus4tca9xvwj7 install -r -t dist\HORUS-v10.2.1-R12-Fix2-debug.apk` -> `Success` (`INSTALL_EXIT=0`, user data preserved)
- Launch: `am start -W -n com.horus.audiocompanion/.MainActivity` -> `Status: ok`, `LaunchState: COLD`, `TotalTime: 5253`
- Liveness: `pidof com.horus.audiocompanion` -> `PID=17068`
- Crash logcat (`logcat -d -b crash`): `<empty - ZERO crashes>`
- `dumpsys media.audio_flinger` observation (truthful raw record): `1 Effect Chains` (`EqualizerBundle` + `Loudness Enhancer` on idle cold launch before toggling Max Boost; single-owner audio graph consolidation across `HorusSessionBrain` is scheduled for Step 4 `R12-Fix3`).
- Raw log: `docs/evidence/r-12/r12_fix2_usb_smoke.txt`

---

## 4. Remaining `NEEDS_HUMAN` Items
- **Interactive Video Gesture Verification on Redmi Note 13 Pro (EN + AR):** Open a local video in HORUS Video Player, perform continuous vertical drags on the physical left side (brightness, smooth without jumping to 100% or cancelling mid-drag) and physical right side (volume), verify slight diagonal drift stays locked on brightness/volume, and verify exiting the video player restores system auto-brightness.
