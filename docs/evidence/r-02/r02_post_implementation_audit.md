# HORUS R-02B — Post-Implementation Audit Report (Live Video Playback Failure)

**Product:** HORUS Audio Suite (`com.horus.audiocompanion`)  
**Work Package:** `R-02B` — Post-Implementation Audit & Live Video Hotfix  
**Device Under Test (Live Evidence):** Xiaomi Redmi Note 13 Pro (`23117RA68G`) / Android 15 (SDK 35/36)  
**Audited APK:** `app-debug.apk` (`SHA-256: E67285E29EF9E26765C1C576D6E5035CA88BF3522BB4AECD24508F9AA0FF9DBD`)  
**Primary Live Evidence:** `docs/evidence/r-02/r02_live_video_logcat.txt`  
**Audit Classification:** `E4` (Physical Device Logcat + Static Source Trace + APK DEX Inspection)

---

## 1. Executive Summary of Proven Root Causes

Every reported live-device symptom on the R-02 APK was traced to concrete, verifiable code defects corroborated line-by-line by `docs/evidence/r-02/r02_live_video_logcat.txt`:

| # | Symptom Observed on Redmi Note 13 Pro | Proven Root Cause (Exact Code & Logcat Citation) | Evidence Tier |
|---|---|---|---|
| **RC-1** | **Black screen (`Render: 0, Drop: 196`)** on BOTH HW and SW decoders while audio plays normally (`session 6793`) | **`TextureView.SurfaceTextureListener` Hijack:** `HorusVideoScreen.kt:422-427` binds `player = exoPlayer` (which causes Media3 `PlayerView` to install `ExoPlayerImpl`'s internal `ComponentListener` on `textureView.surfaceTextureListener`), and on the very next line calls `installTextureSurfaceListener(it)` (`HorusVideoPlayerHost.kt:172-179`), **overwriting** `textureView.surfaceTextureListener` without delegating to ExoPlayer's listener. ExoPlayer never receives `onSurfaceTextureAvailable`, stays bound to `PlaceholderSurface` (`isTextureView 0`), drops 100% of decoded video frames, and never fires `onRenderedFirstFrame()`. | `E4` (`r02_live_video_logcat.txt:10538, 10610, 11032`) |
| **RC-2** | **Hardware `c2.mtk.avc.decoder` killed after 2.5s & automatic switching to software `c2.android.avc.decoder`** | **Runaway 2.5s No-Frame Watchdog + Broken Surface Feedback:** `c2.mtk.avc.decoder` initialized and started cleanly at `02:46:49.340` (`L10414, L10481`). Because RC-1 prevented `onRenderedFirstFrame()`, the 2500 ms `onStartNoFrameWatchdog` coroutine (`HorusVideoScreen.kt:260-281`, also passing hardcoded `hasRenderedFrame = false` at `L270`) fired at `02:46:52.220` (`L10610-10619`), killed the working HW player, and forced `decoderPref = SW` (`c2.android.avc.decoder`, `L10816, L10906`). Each mode switch re-ran `AndroidView(factory)` via `key(playerGeneration)`, re-hijacking the new `TextureView`'s listener so SW also produced `Render: 0, Drop: 196`. | `E4` (`r02_live_video_logcat.txt:10414, 10481, 10610, 10619, 10816, 10906, 11032`) |
| **RC-3** | **`VideoDecoderTruthBadge` overlaps top-bar icons & displays `V:Likely Hardware` / `A:Likely Software` on API 35+** | **Overlap:** `HorusVideoScreen.kt:579-587` positioned `VideoDecoderTruthBadge` as a sibling in the root `Box` at `Alignment.TopStart` with hardcoded `statusBarsPadding().padding(top = 56.dp)`, colliding directly with `VideoTopControlBar` (which contains `48.dp` touch-target action buttons plus optional `HorusCollapsibleQuickActionsRow`, exceeding `56.dp`). **Truthfulness:** `HorusVideoDecoderTelemetry.kt:46, 63` unconditionally called `DecoderClassifier.classifyByNameBelowApi29(decoderName)` even on Android 15 (API 35) instead of querying platform `MediaCodecInfo` (`isHardwareAccelerated` / `isSoftwareOnly`), and lacked generation guards against stale callbacks from released players. | `E4` (`HorusVideoScreen.kt:579-587`, `HorusVideoDecoderTelemetry.kt:40-70`) |
| **RC-4** | **Severe UI jank (`fps=6.90`, `max=260ms`, `Slow main thread 359ms`)** | **High-Frequency Root Recomposition + Fullscreen Inset Thrash:** (a) `HorusVideoScreen.kt:375-394` ran a `250ms` loop mutating BOTH `positionMs` AND `studioState` (`liveOutputPeakDbfs`/`liveGainReductionDb`) inside the root composable even when HUD and audio drawer were closed, causing 4 Hz full-screen + `AndroidView(update)` recompositions (`max=252-260ms`); (b) `DisposableEffect(exoPlayer)` (`L308, L313`) toggled `setImmersiveFullscreen(context, true/false)` on every player switch instead of screen mount/unmount, triggering MIUI `InsetsController` hide/show/hide thrash (`Slow main thread 76ms / 164ms`). | `E4` (`r02_live_video_logcat.txt:10704-10799, 11016-11032`) |
| **RC-5** | **R-02 Policy Engine & Fallback State Machine Disconnected at Runtime** | All 6 R-02 classes were compiled and packaged into `app-debug.apk` DEX (`19` DEX files, `IN_DEX=True`), but `HorusMedia3FeatureFlags.enableDecoupledMedia3Policies` defaulted to `false` (`HorusMedia3DecoderPolicies.kt:11`) and `DecoderFallbackStateMachine`, `HorusPlaybackStateSnapshot`, and `PlaybackStateRestorationCoordinator` had **zero live call sites** in `app/src/main/java`. Additionally, `HorusPlayerReleaseGuard` detached `playerView()?.player = null` unconditionally without checking `playerView?.player === target`. | `E1/E2` (DEX + static call-site trace) |

---

## 2. Exact Logcat Timeline & Smoking-Gun Evidence (`r02_live_video_logcat.txt`)

- **`L10402` (`02:46:49.310`)**: `TextureView` created surface, but `ExoPlayerImpl` never received it because `installTextureSurfaceListener` had replaced `textureView.surfaceTextureListener`.
- **`L10414` / `L10481` (`02:46:49.340–02:46:49.410`)**: Hardware AVC decoder `c2.mtk.avc.decoder` created and configured cleanly.
- **`L10461`**: Audio decoder `c2.android.aac.decoder` initialized; audio session `6793` active and advancing through `HorusAudioDsp`.
- **`L10538`**: `C2MtkVdec: updateRuntimeInfo: isTextureView 0, mConsumerUsage 2307` — definitive proof that MediaCodec was NOT rendering to the `TextureView` (it was running against Media3's `PlaceholderSurface`).
- **`L10610` (`02:46:52.220`, ~2.5s after start)**:
  ```text
  12-23 02:46:52.220 28108 28108 W ExoPlayerImpl: SurfaceTextureListener already unset or replaced.
  ```
  Smoking-gun proof emitted by `ExoPlayerImpl.removeSurfaceCallbacks()` during player teardown that HORUS had overwritten ExoPlayer's `SurfaceTextureListener`.
- **`L10619`**: `ExoPlayerImpl: Release 8535fae` — the 2.5s `onStartNoFrameWatchdog` killed the healthy hardware player and triggered a rebuild in `SW` mode.
- **`L10704–10799`**: `DisposableEffect(exoPlayer)` toggled `setImmersiveFullscreen(false)` → `true`, provoking MIUI `InsetsController` animation stalls (`Slow main thread 76ms / 164ms`).
- **`L10816 / L10906`**: Software AVC decoder `c2.android.avc.decoder` started on the rebuilt player — whose new `TextureView` was *again* hijacked by `installTextureSurfaceListener` inside `key(playerGeneration) { AndroidView(factory = ...) }`.
- **`L11016–11032`**:
  ```text
  MediaCodec [video-debug-dec] Component: c2.android.avc.decoder, Qin: 212, DQin: 0/0, Render: 0, Drop: 196
  BufferQueueProducer [MainActivity]: fps=6.90, max=260ms
  ```

---

## 3. R-02 Dead-Code & DEX Packaging Audit

APK inspected: `android/HorusAudioCompanion/app/build/outputs/apk/debug/app-debug.apk` (`19` DEX files).

| R-02 Component | Present in APK DEX (`IN_DEX`) | Live Call Sites in `app/src/main/java` (Pre-R-02B) | R-02B Action |
|---|---|---|---|
| `HorusMedia3FeatureFlags` | `True` | `HorusVideoExoPlayerHolder.kt:96` (`default = false`) | Set default to `true` (retaining `@Volatile var` for instant rollback). |
| `Media3DecoupledDecoderPolicy` | `True` | `HorusVideoExoPlayerHolder.kt:85, 109`, `HorusVideoScreen.kt:130, 140` | Active live via `enableDecoupledMedia3Policies = true` + pass per-track overrides from fallback state machine. |
| `DecoderClassifier` | `True` | `HorusVideoDecoderTelemetry.kt:46, 63` (misused `classifyByNameBelowApi29`) | Add API-29+ `classifyRuntimeCodec(...)` using platform `MediaCodecList` / guaranteed software classification for `c2.android.*`. |
| `DecoderFallbackStateMachine` & `PlaybackErrorClassifier` | `True` | **0 live call sites** (unit-test only) | Wire live into `HorusVideoScreen.kt` `onDecoderFailure` and `HorusVideoPlayerHost.kt` per-track policy overrides; remove runaway 2.5s auto-switch watchdog. |
| `HorusPlaybackStateSnapshot` & `PlaybackStateRestorationCoordinator` | `True` | **0 live call sites** (unit-test only) | Wire live capture/restore across player rebuilds in `HorusVideoPlayerHost.kt` & `HorusVideoScreen.kt` (preserving speed, repeat, shuffle, volume, mute, semantic audio/subtitle track remapping). |
| `HorusAudioSessionRebindCoordinator` | `True` | `HorusVideoScreen.kt:146-151, 215, 287, 309`, `HorusVideoExoPlayerHolder.kt:184-191` | Retain live (verified working; `session 6793` active). |
| `HorusPlayerReleaseGuard` | `True` | `HorusVideoPlayerHost.kt:48-66, 100, 122, 163` | Guard `detachView` so it only detaches `PlayerView` when `view.player === target` (never clears a newly bound player). |

---

## 4. Phase B Remediation Blueprint

1. **Surface Ownership (`HorusVideoScreen.kt`, `HorusVideoPlayerHost.kt`):**
   - Stop overwriting `PlayerView`'s internal `TextureView.surfaceTextureListener` in `HorusVideoScreen.kt` so Media3 `PlayerView` natively delivers `onSurfaceTextureAvailable` to `ExoPlayerImpl`.
   - Upgrade `installTextureSurfaceListener` in `HorusVideoPlayerHost.kt` to wrap and delegate all 4 `SurfaceTextureListener` callbacks (`HorusDelegatingSurfaceTextureListener`) so even external callers can never clobber an existing listener.
   - Guard `HorusPlayerReleaseGuard` view-detachment with `playerView()?.takeIf { it.player === target }?.player = null` and remove the artificial `surfaceReady` preparation gate so Media3 attaches and renders the first frame cleanly on initial mount and after every mode switch.
2. **Eliminate Auto-Switch Loop & Wire Live R-02 Engine (`HorusMedia3DecoderPolicies.kt`, `HorusVideoPlayerHost.kt`, `HorusVideoScreen.kt`):**
   - Remove the runaway 2.5s `onStartNoFrameWatchdog` auto-switcher in `HorusVideoScreen.kt` (preserving pure helper `HorusSurfaceRebindPolicy.shouldTriggerNoFrameFallback` for existing unit tests).
   - Flip `HorusMedia3FeatureFlags.enableDecoupledMedia3Policies = true` (retaining `@Volatile var` for rollback).
   - Wire `DecoderFallbackStateMachine` + `PlaybackErrorClassifier` + `HorusPlaybackStateSnapshot` + `PlaybackStateRestorationCoordinator` live so mode changes occur ONLY on explicit user tap or bounded typed `PlaybackException` (DRM never retries; audio failure preserves HW video; surface failure rebinds surface only; AudioSink failure disables passthrough without flipping video decoder).
3. **HUD Overlap, Telemetry Truthfulness & UI Jank (`HorusVideoScreen.kt`, `HorusVideoDecoderTelemetry.kt`):**
   - Stack `VideoTopControlBar` and `VideoDecoderTruthBadge` vertically inside a single top-aligned `Column` when `controlsVisible` is true (zero hardcoded `56.dp` overlap; auto-hides with controls; `maxLines = 1, TextOverflow.Ellipsis`).
   - Upgrade `HorusVideoDecoderTelemetry.kt` to use `DecoderClassifier.classifyRuntimeCodec(...)` + generation guards so `c2.android.avc.decoder` is NEVER mislabeled as hardware and stale player callbacks are ignored.
   - Move `setImmersiveFullscreen` and brightness restoration to `DisposableEffect(Unit)` and avoid unnecessary 250ms `studioState` / `positionMs` recompositions when drawers/HUD/subtitles are inactive.
