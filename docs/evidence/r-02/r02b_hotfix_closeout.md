# HORUS R-02B — Live Video Hotfix Closeout Report

**Product:** HORUS Audio Suite (`com.horus.audiocompanion`)  
**Work Package:** `R-02B` — Post-Implementation Audit & Live Video Hotfix  
**Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main`)  
**Status Summary:**
- **Phase A Audit:** `VERIFIED` (`STATIC` + `E4` live logcat + DEX inspection) — `docs/evidence/r-02/r02_post_implementation_audit.md`
- **Phase B Source & Regression Tests:** `VERIFIED` (`COMPILE` + `UNIT`: **89/89 PASS**, 0 failures, 0 errors, 0 skipped) — `docs/evidence/r-02/r02b_unit_tests.txt`
- **Phase C Debug APK Packaging (`:app:assembleDebug`):** `NEEDS_HUMAN` — Host drive `C:` reached 0 bytes free immediately after `:app:testDebugUnitTest` succeeded (`failed to write plugin CLI shims: open C:\Users\A-ONE\.gemini\antigravity\plugin_cli_shims\...\gmail.cmd: There is not enough space on the disk.`). Per safety rules, zero files/caches were deleted. All R-02B source changes and test results remain intact.
- **Physical Device Verification (Redmi Note 13 Pro):** `NEEDS_HUMAN` (pending owner APK build & live smoke test after freeing space on `C:`).
- **R-03 Status:** NOT STARTED (stopped cleanly at R-02B gate).

---

## 1. Proven Root Causes Fixed (From Live Logcat `r02_live_video_logcat.txt`)

1. **Black Screen (`Render: 0, Drop: 196`) — `TextureView.SurfaceTextureListener` Hijack (`L10538`, `L10610`, `L11032`):**
   - **Cause:** `HorusVideoScreen.kt` bound `player = exoPlayer` on `PlayerView` (installing ExoPlayer's internal `ComponentListener`), then immediately called `installTextureSurfaceListener(textureView)` which overwrote `textureView.surfaceTextureListener` without delegating. ExoPlayer never received `onSurfaceTextureAvailable` (`W ExoPlayerImpl: SurfaceTextureListener already unset or replaced.`, `C2MtkVdec: isTextureView 0`), rendering into `PlaceholderSurface` and dropping 100% of frames.
   - **Fix:**
     - Removed `installTextureSurfaceListener` hijacking and the artificial `surfaceReady` preparation gate from `HorusVideoScreen.kt` so Media3 `PlayerView` natively owns and delivers `TextureView` surface lifecycle callbacks to `ExoPlayer`.
     - Upgraded `installTextureSurfaceListener` in `HorusVideoPlayerHost.kt` to use `HorusDelegatingSurfaceTextureListener`, which preserves and forwards all 4 `SurfaceTextureListener` callbacks to any existing listener.
     - Guarded `HorusPlayerReleaseGuard` view detachment with `detachPlayerViewIfBound(playerView(), target)` so releasing an old player NEVER clears a newly attached active player's `PlayerView`.

2. **Endless Auto-Switch Loop & Disconnected R-02 Engine (`L10414`, `L10481`, `L10619`, `L10816`, `L10906`):**
   - **Cause:** Because the hijacked `TextureView` never rendered a first frame, the 2500 ms `onStartNoFrameWatchdog` coroutine in `HorusVideoScreen.kt` killed working hardware `c2.mtk.avc.decoder` and forced `SW` (`c2.android.avc.decoder`), where `key(playerGeneration)` recreated `AndroidView` and re-hijacked the new `TextureView`. Meanwhile `HorusMedia3FeatureFlags.enableDecoupledMedia3Policies` was `false`, and `DecoderFallbackStateMachine` / `HorusPlaybackStateSnapshot` had zero runtime call sites.
   - **Fix:**
     - Removed the runaway 2.5s `onStartNoFrameWatchdog` auto-switcher from `HorusVideoScreen.kt` (preserving `HorusSurfaceRebindPolicy.shouldTriggerNoFrameFallback` pure helper for backward-compatible unit tests).
     - Activated `HorusMedia3FeatureFlags.enableDecoupledMedia3Policies = true` (retaining `@Volatile var` for instant rollback).
     - Wired `DecoderFallbackStateMachine` + `PlaybackErrorClassifier` + `HorusPlaybackStateSnapshot` + `PlaybackStateRestorationCoordinator` live into `HorusVideoScreen.kt`, `HorusVideoPlayerHost.kt`, and `HorusVideoExoPlayerHolder.kt` so decoder changes occur ONLY on explicit user tap or bounded typed `PlaybackException` (independent audio vs video overrides, DRM never retries, surface failure rebinds surface only, AudioSink failure disables passthrough without flipping video decoder, semantic audio/subtitle track restoration across rebuilds).

3. **`VideoDecoderTruthBadge` Overlap & Software Codec Mislabeling (`HorusVideoScreen.kt`, `HorusVideoDecoderTelemetry.kt`, `HorusMedia3DecoderPolicies.kt`):**
   - **Cause:** `VideoDecoderTruthBadge` was placed at `Alignment.TopStart` with hardcoded `top = 56.dp`, colliding with `VideoTopControlBar` icons/quick actions. `HorusVideoDecoderTelemetry` called `classifyByNameBelowApi29` unconditionally on API 35+ without generation guards.
   - **Fix:**
     - Stacked `VideoTopControlBar` and `VideoDecoderTruthBadge` inside a single top-aligned `Column` when `controlsVisible` is true (zero overlap, auto-hides with controls, `maxLines = 1`, `TextOverflow.Ellipsis`), and added 1800 ms auto-dismiss for transient center `gestureHudText` notices.
     - Added `DecoderClassifier.classifyRuntimeCodec(...)` (queries platform `MediaCodecList` `isHardwareAccelerated`/`isSoftwareOnly` on API 29+ and guarantees `c2.android.*` / `omx.google.*` / `ffmpeg*` NEVER classify as hardware) + `boundGeneration` staleness guard in `createHorusDecoderAnalyticsListener`.

4. **UI Jank (`fps=6.90`, `max=260ms`, `Slow main thread 76–359ms`):**
   - **Cause:** `DisposableEffect(exoPlayer)` toggled `setImmersiveFullscreen(true/false)` on every player switch (MIUI `InsetsController` thrash), and the 250 ms polling loop mutated `positionMs` and `studioState` even when HUD and audio drawer were closed.
   - **Fix:**
     - Moved `setImmersiveFullscreen` and brightness restoration to screen-scoped `DisposableEffect(Unit)`.
     - Stopped mutating `studioState` metering when `!panels.showAudioDrawer`, skipped Compose `positionMs` state writes when HUD/subtitles/A-B repeat are inactive (still saving `resumePositions`), and skipped redundant `AndroidView(update)` property writes.

---

## 2. Files Created & Modified (Strict R-02B Scope)

### Created
- `docs/evidence/r-02/r02_post_implementation_audit.md`
- `docs/evidence/r-02/r02b_unit_tests.txt`
- `docs/evidence/r-02/r02b_hotfix_closeout.md`
- `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/media/video/HorusVideoHotfixRegressionTest.kt`

### Modified
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusMedia3DecoderPolicies.kt`
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoDecoderTelemetry.kt`
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoExoPlayerHolder.kt`
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoPlayerHost.kt`
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoScreen.kt`
- `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/media/video/Media3DecoderPolicyTest.kt`

### Protected Surface Confirmation
Zero edits made to: WP-02 (`HorusSessionBrain`, `HorusVolumeBoostEngine`, `HorusOemSessionOrchestrator`, `HorusEnhancedSessionTracker`, `HorusPlaybackService`, `HorusMedia3AudioProcessor`, `HorusPcmPlayer`, `horus-dsp`), WP-03 (`:earbuds-core`, `BleScannerManager`, `UniversalCompanionBridge`, `UniversalDeviceHeroStrip`, `HorusBudsWidget`, `EarbudsBatteryHeroSection`), `HorusSettingsScreen.kt`, desktop, Sentry, `.cursor`, `.gemini`, `AGENTS.md`, `r02_closeout.md`, `r02_execution_closeout.md`. Zero Git write commands, zero ADB commands, zero cache deletions, zero FFmpeg additions.

---

## 3. Verified Unit Test Results (`E2` — C1-Only JVM Profile)

- **Command:** `.\gradlew.bat :app:testDebugUnitTest --tests "com.horus.audiocompanion.media.*" --tests "com.horus.audiocompanion.ui.HorusUiArchitectureAuditTest" --tests "com.horus.audiocompanion.HorusSecurityAuditTest" --tests "com.horus.audiocompanion.audio.boost.HorusOemSessionOrchestratorTest" --tests "com.horus.audiocompanion.bluetooth.UniversalCompanionBridgeTest" --no-daemon --max-workers=1 "-Pkotlin.compiler.execution.strategy=in-process" "-Djava.io.tmpdir=F:\Temp" "-Dorg.gradle.jvmargs=-Xmx1024m -XX:MaxMetaspaceSize=288m -XX:TieredStopAtLevel=1 -XX:+UseSerialGC -XX:-UseGCOverheadLimit -Djava.io.tmpdir=F:\Temp" --console=plain`
- **Outcome:** `BUILD SUCCESSFUL in 6m 4s` (`TEST_EXIT=0`), raw log at `docs/evidence/r-02/r02b_unit_tests.txt`.
- **Verified JUnit XML Totals (`2026-12-23T01:02:36–01:02:41`, 21 test suites):** **89 / 89 PASS** (`0` failures, `0` errors, `0` skipped):
  - `HorusVideoHotfixRegressionTest`: **6 / 6 PASS** (NEW)
  - `Media3DecoderPolicyTest`: **5 / 5 PASS**
  - `DecoderFallbackStateMachineTest`: **3 / 3 PASS**
  - `HorusDecoderSwitchTest`: **8 / 8 PASS**
  - `HorusPlaybackStateSnapshotTest`: **2 / 2 PASS**
  - `HorusAudioSessionRebindCoordinatorTest`: **1 / 1 PASS**
  - `HorusVideoAndPlaybackSecurityTest`: **4 / 4 PASS**
  - `HorusVideoControllerTest`: **6 / 6 PASS**
  - `Media3HlsAndDashSupportTest`: **1 / 1 PASS**
  - `VideoPlayerModeAndHudTest`: **6 / 6 PASS**
  - `HorusIptvParserTest` (4) + `IptvCredentialVaultTest` (2) + `IptvMultiProfileTest` (1) + `IptvUiStateStoreConcurrencyTest` (3) + `IptvUniversalParserTest` (4) + `XtreamCodesClientTest` (2) + `XtreamCustomPortTest` (4): **20 / 20 PASS**
  - `HorusUiArchitectureAuditTest`: **7 / 7 PASS** (EN/AR parity, structural boundaries, `HorusPlayerReleaseGuard` detach-before-release invariant)
  - `HorusSecurityAuditTest`: **10 / 10 PASS**
  - `HorusOemSessionOrchestratorTest`: **6 / 6 PASS**
  - `UniversalCompanionBridgeTest`: **4 / 4 PASS**

---

## 4. Exact `NEEDS_HUMAN` Next Action (Package & Verify R-02B APK)

Because host drive `C:` currently has 0 bytes free (preventing the agent runner from writing its temporary shell shim under `C:\Users\A-ONE\.gemini\antigravity\plugin_cli_shims\`), please free at least ~500 MB on `C:` and run the following command from your host PowerShell terminal to package the R-02B debug APK and compute its SHA-256:

```powershell
$env:TEMP="F:\Temp"; $env:TMP="F:\Temp"; $env:GRADLE_USER_HOME="F:\.gradle"; $env:JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=F:\Temp -XX:TieredStopAtLevel=1"
Set-Location "D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion"
.\gradlew.bat :app:assembleDebug --no-daemon --max-workers=1 "-Pkotlin.compiler.execution.strategy=in-process" "-Djava.io.tmpdir=F:\Temp" "-Dorg.gradle.jvmargs=-Xmx1024m -XX:MaxMetaspaceSize=288m -XX:TieredStopAtLevel=1 -XX:+UseSerialGC -XX:-UseGCOverheadLimit -Djava.io.tmpdir=F:\Temp" --console=plain 2>&1 | Tee-Object -FilePath "D:\projects and VS\projects\buds-ble-lab\docs\evidence\r-02\r02b_assemble_debug.txt"
.\gradlew.bat --stop
$apk = "D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion\app\build\outputs\apk\debug\app-debug.apk"
Get-Item $apk | Select-Object FullName, Length, LastWriteTime
Get-FileHash $apk -Algorithm SHA256
```

Then install with `adb install -r` on Redmi Note 13 Pro and verify on-device:
1. Video renders smoothly (`Render > 0`, `isTextureView 1`, `c2.mtk.avc.decoder` stays active in `HW` mode without auto-switching).
2. Zero `ExoPlayerImpl: SurfaceTextureListener already unset or replaced.` warnings in logcat.
3. `VideoDecoderTruthBadge` sits cleanly below the top bar (zero overlap with icons), auto-hides with controls, and reports `HW` for `c2.mtk.avc.decoder` / `SW` for `c2.android.*`.
4. Smooth playback UI frame pacing without 260 ms main-thread stalls.
