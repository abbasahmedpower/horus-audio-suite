# HORUS R-12 — Step 4/6 (`R12-Fix3`) Security Hardening & Structural Refactoring Closeout

- **Date:** 2026-12-23
- **Work Package:** `R12-Fix3` (Step 4 of 6 — Security Hardening & Clean Structural Refactoring)
- **Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`, `0` staged files)
- **Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion` (`com.horus.audiocompanion`)
- **Connected Physical Device:** Redmi Note 13 Pro (`qwwkus4tca9xvwj7`, model `23117RA68G`, Android 16 / HyperOS 3.0)
- **Overall Status:** `UNIT_TEST_VERIFIED` + `BUILD_VERIFIED` + `ON_DEVICE` launch smoke `VERIFIED` (zero crashes, `PID=26231`).

---

## 1. Finding-by-Finding Closure Table (`R12-SEC01` – `R12-SEC06`)

| ID | Severity | Status | Exact Remediation & Verification |
|---|---|---|---|
| **`R12-SEC01`** | **HIGH** | `VERIFIED` | `HorusApplication.kt` + new `HorusSentryPrivacyPolicy.kt`: Removed `forceDataCollection()` completely; gated `SentryAndroid.init` on explicit persisted opt-in (`opt_in_crash_reporting`, default `false`); set `isSendDefaultPii = false`, `isAttachScreenshot = false`, `isAttachViewHierarchy = false`, `isEnableUserInteractionTracing = false`, `sessionReplay.sessionSampleRate = 0.0`, `sessionReplay.onErrorSampleRate = 0.0`, `isTombstoneEnabled = false`; installed `beforeSend` scrubber stripping credentials, tokens, MAC addresses, sensitive headers, and `/data/user` / `/storage/emulated` paths; wrapped init in `runCatching`. Enforced by `R12SecurityHardeningTest`. |
| **`R12-SEC02`** | **MEDIUM** | `VERIFIED` | `MainActivity.kt`: Preserved `BuildConfig.DEBUG` guard on `EXTRA_START_TRANSPARENCY` AND added caller/referrer verification rejecting external third-party app callers (`callingPackage != packageName` or non-self/non-shell `referrer?.host`), logging `BLOCKED_EXTERNAL_TRANSPARENCY_INTENT`. Enforced by `HorusSecurityAuditTest` + `R12SecurityHardeningTest`. |
| **`R12-SEC03`** | **MEDIUM** | `VERIFIED` | `HorusPlaybackService.kt`: Hardened `onGetSession(controllerInfo)` to enforce `HorusMediaSessionAccessPolicy.classifyController(...)` and return `null` immediately for `MediaControllerTrustTier.REJECTED` (in addition to existing `onConnect` and `onAddMediaItems` guards). Enforced by `R12SecurityHardeningTest`. |
| **`R12-SEC04`** | **MEDIUM** | `VERIFIED` | `ExternalPlayerActivity.kt` & `ExternalAudioIntentResolver`: Confirmed all incoming `content://` / `file://` intents route strictly through `ExternalAudioIntentResolver.resolve(...)` blocking path traversal, `/data/data/...`, `/proc/...`, and unsafe schemes. Enforced by `HorusSecurityAuditTest` + `R12SecurityHardeningTest`. |
| **`R12-SEC05`** | **LOW–MED** | `VERIFIED` | `AndroidManifest.xml`: `android.permission.DUMP` (`tools:ignore="ProtectedPermissions"`) remains documented as owner-authorized `WP-02.01D` only; `R12SecurityHardeningTest` enforces that zero production Kotlin files execute `pm grant` or `su` to self-grant `DUMP`. |
| **`R12-SEC06`** | **LOW** | `VERIFIED` | HAL/reflection catches emit redacted diagnostic codes with zero raw MAC or credential leaks (`HorusSecurityAuditTest` + `R12SecurityHardeningTest`), zero GATT writes across all `app/src/main/java` Kotlin files, and strict 2-module Gradle graph (`:app` + `:earbuds-core`). |

---

## 2. Clean Structural Refactoring Summary (Zero Behavior Loss)

- **Single-Owner Session-0 & External Session Effect Graph (`HorusSessionBrain.kt`):**
  - Hardened `HorusSessionBrain.attachToSession(sessionId, ...)` to refuse `sessionId <= 0` so `HorusVolumeBoostEngine` remains the **exclusive** owner of Session 0.
  - Eliminated duplicate unconfigured `DynamicsProcessing` stacking inside `attachToSession` on non-zero external sessions (now attaches a single `LoudnessEnhancer` capped by `HorusBoostPolicy.dbToMillibelsFor`, releasing any stale `attachedDynamics` entry).
- **Strict 2-Module Graph Preserved:** Zero new Gradle modules (`:app` + `:earbuds-core` only).

---

## 3. Exact Changed Files (Step 4/6 Only)

| File | Change |
|---|---|
| `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/HorusSentryPrivacyPolicy.kt` | **NEW:** Pure-JVM testable Sentry opt-in preference policy & PII/credential/MAC/path/header scrubber |
| `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/HorusApplication.kt` | Privacy-first opt-in Sentry init, removed `forceDataCollection()`, disabled screenshots/viewHierarchy/PII/replay/tombstone, added `beforeSend` scrubber + `runCatching` |
| `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/MainActivity.kt` | Added caller/referrer guard blocking third-party app callers on `EXTRA_START_TRANSPARENCY` even in debug builds |
| `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/service/HorusPlaybackService.kt` | Enforced `HorusMediaSessionAccessPolicy.classifyController` in `onGetSession` (returns `null` for `REJECTED`) |
| `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/HorusSessionBrain.kt` | Single-owner `attachToSession`: rejects `sessionId <= 0` and eliminates stacked unconfigured `DynamicsProcessing` |
| `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/R12SecurityHardeningTest.kt` | **NEW:** 6 deterministic security & structural regression tests enforcing `R12-SEC01`..`R12-SEC06`, zero GATT writes, 2-module graph, and single-owner Session-0 contract |

### Protected Boundaries Verified Untouched
- Step 2 (`R12-Fix1`): `HorusLoudnessEnhancerAdapter.kt`, `HorusVolumeBoostEngine.kt`, `MaxBoostViewModel.kt`, `AudioEffectArbitrator.kt` — untouched.
- Step 3 (`R12-Fix2`): `HorusVideoGestureController.kt`, `HorusVideoPlayerHost.kt`, `HorusVideoScreen.kt` — untouched.
- Step 5 (`R12-Fix4`): AI / ANC files (`HorusAudioIntelligence.kt`, `HorusNoiseCompensationEngine.kt`, `HorusVirtualAncEngine.kt`, etc.) — untouched.
- `BleScannerManager.kt`, `:earbuds-core`, `R11 Waves 1–3`, `HorusSettingsScreen.kt`, `AndroidManifest.xml`, `settings.gradle.kts`, desktop, `.cursor/`, `.gemini/`, `AGENTS.md` — untouched.
- Zero Git writes (`0` staged files), zero GATT writes, zero `gradlew clean`.

---

## 4. Verification Evidence

### 4.1 Unit Tests (`UNIT`) — `VERIFIED`
- Command: `.\gradlew.bat :earbuds-core:test :app:testDebugUnitTest --tests "com.horus.audiocompanion.HorusSecurityAuditTest" --tests "com.horus.audiocompanion.R12SecurityHardeningTest" --tests "com.horus.audiocompanion.audio.*" --tests "com.horus.audiocompanion.media.video.*" --tests "com.horus.audiocompanion.bluetooth.*" --tests "com.horus.audiocompanion.ui.HorusUiArchitectureAuditTest"`
- Exit code: `0` (`BUILD SUCCESSFUL in 3m 51s`)
- `:earbuds-core:test`: **27 / 27 PASS** (`7` suites, `0` failures, `0` errors)
- Focused `:app:testDebugUnitTest`: **284 / 284 PASS** (`62` suites, `0` failures, `0` errors, including **6 / 6** `R12SecurityHardeningTest`, `HorusSecurityAuditTest`, `R12VolumeBoosterRestorationTest`, `R12VideoGestureRestorationTest`, `HorusUiArchitectureAuditTest`)
- Raw log: `docs/evidence/r-12/r12_fix3_tests.txt`

### 4.2 Debug APK Assembly & Binary DEX `class_defs` Proof (`COMPILE` / `STATIC`) — `VERIFIED`
- Command: `.\gradlew.bat :app:assembleDebug` -> `BUILD SUCCESSFUL in 1m 5s` (`ASSEMBLE_EXIT=0`)
- Raw log: `docs/evidence/r-12/r12_fix3_assemble.txt`
- Dist APK: `dist/HORUS-v10.2.1-R12-Fix3-debug.apk`
- Size: `88,421,882` bytes (`2026-12-23 20:05:48`)
- SHA-256: `DA59C3244F83DB05B2D9473FBAA168DAE7E1D55A3EE28349E0C31236F6F340C8`
- `verify_dex_classdefs.py` (`DEX_EXIT=0`):
  - `ZIP testzip(): OK`
  - All `19` `classes*.dex` entries `[OK]` (`TOTAL_CLASS_DEFS=40412`)
  - `Lcom/horus/audiocompanion/HorusApplication;` => `classes16.dex`
  - `Lcom/horus/audiocompanion/MainActivity;` => `classes16.dex`
  - `Lcom/horus/audiocompanion/viewmodel/HorusViewModel;` => `classes11.dex`

### 4.3 Live USB Device Verification (`ON_DEVICE` on `qwwkus4tca9xvwj7`) — `VERIFIED`
- Install: `adb -s qwwkus4tca9xvwj7 install -r -t dist\HORUS-v10.2.1-R12-Fix3-debug.apk` -> `Success` (`INSTALL_EXIT=0`, user data preserved)
- Launch: `am start -W -n com.horus.audiocompanion/.MainActivity` -> `Status: ok`, `WaitTime: 3330 ms`
- Liveness: `pidof com.horus.audiocompanion` -> `PID=26231`
- Crash logcat (`logcat -d -b crash`): `<empty - ZERO crashes>`
- Raw log: `docs/evidence/r-12/r12_fix3_usb_smoke.txt`
