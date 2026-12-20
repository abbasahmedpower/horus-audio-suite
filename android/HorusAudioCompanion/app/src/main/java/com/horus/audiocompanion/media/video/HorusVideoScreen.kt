package com.horus.audiocompanion.media.video
import android.app.Activity
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import android.view.LayoutInflater
import android.view.TextureView
import androidx.media3.common.C
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor
import com.horus.audiocompanion.media.iptv.HorusIptvRepository
import com.horus.audiocompanion.media.iptv.IptvStreamConnectionState
import com.horus.audiocompanion.media.iptv.StreamFailoverCoordinator
import com.horus.audiocompanion.ui.theme.DarkColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
@OptIn(UnstableApi::class)
@Composable
fun HorusVideoPlayerScreen(
    videoUri: Uri?,
    subtitleCues: List<SubtitleCue>,
    horusAudioProcessor: HorusMedia3AudioProcessor,
    systemVolumePercent: Int,
    onSystemVolumeChange: (Int) -> Unit,
    onPickVideo: () -> Unit,
    onPickSubtitle: () -> Unit,
    onBack: () -> Unit,
    onSelectStreamUri: (Uri) -> Unit = {},
    onAudioSessionBound: (Int) -> Unit = {},
    externalBoostEnabled: Boolean = !horusAudioProcessor.fullDryBypass,
    externalBoostDb: Float = 0f,
    onExternalBoostEnabledChange: (Boolean) -> Unit = {},
    onExternalBoostDbChange: (Float) -> Unit = {},
    videoQueue: List<Uri> = emptyList(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val iptvState by HorusIptvRepository.state.collectAsState()
    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var positionMs by rememberSaveable { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var speed by rememberSaveable { mutableFloatStateOf(1.0f) }
    var decoderPref by rememberSaveable { mutableStateOf(VideoDecoderPreference.HW) }
    var zoomScale by remember { mutableFloatStateOf(1.0f) }
    var subtitleDelayMs by rememberSaveable { mutableLongStateOf(0L) }
    var subtitleFontSizeSp by rememberSaveable { mutableFloatStateOf(18f) }
    var subtitleBgAlpha by rememberSaveable { mutableFloatStateOf(0.65f) }
    var subtitleBottomOffsetDp by rememberSaveable { mutableFloatStateOf(44f) }
    var btAvSyncMs by rememberSaveable { mutableLongStateOf(0L) }
    var aspectMode by rememberSaveable { mutableStateOf(VideoAspectMode.FIT) }
    var activeAudioSessionId by remember { mutableIntStateOf(0) }; var panels by remember { mutableStateOf(VideoOverlayPanelFlags()) }
    var studioState by remember { mutableStateOf(VideoStudioDspState(dspEnabled = externalBoostEnabled, boostDb = externalBoostDb)) }
    var audioTracks by remember { mutableStateOf<List<MediaTrackOption>>(emptyList()) }; var textTracks by remember { mutableStateOf<List<MediaTrackOption>>(emptyList()) }
    val initialBrightness = remember(context) { HorusSurfaceRebindPolicy.resolveInitialBrightness(context) }
    var brightness by remember { mutableFloatStateOf(initialBrightness) }
    var verticalGestureSide by remember { mutableStateOf<String?>(null) }; var verticalGestureFraction by remember { mutableFloatStateOf(0.5f) }
    var muted by rememberSaveable { mutableStateOf(false) }; var bgAudioActive by rememberSaveable { mutableStateOf(false) }
    var nightModeActive by rememberSaveable { mutableStateOf(false) }; var sleepMinutes by rememberSaveable { mutableIntStateOf(0) }
    var isSeekingPreview by remember { mutableStateOf(false) }; var seekPreviewMs by remember { mutableLongStateOf(0L) }
    var errorMsg by remember { mutableStateOf<String?>(null) }; var gestureHudText by remember { mutableStateOf<String?>(null) }
    var viewportSize by remember { mutableStateOf(IntSize(1080, 720)) }; var isLandscapeLocked by rememberSaveable { mutableStateOf(false) }
    var showQuickActions by remember { mutableStateOf(false) }
    var repeatMode by rememberSaveable { mutableStateOf(VideoRepeatMode.OFF) }
    var abRepeatStartMs by remember { mutableStateOf<Long?>(null) }; var abRepeatEndMs by remember { mutableStateOf<Long?>(null) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }; var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var surfaceReady by remember { mutableStateOf(false) }
    var pendingSwitchSnapshot by remember { mutableStateOf<DecoderSwitchSnapshot?>(null) }
    var decoderFallbackTried by remember(videoUri) { mutableStateOf(false) }
    HorusVideoBackHandler(context, panels, showQuickActions, { panels = it }, { showQuickActions = false }) {
        isLandscapeLocked = false; onBack()
    }
    val supportedDecoders = remember { DeviceCodecInspector.listSupportedVideoDecoders() }
    val outputSettings by remember(context) { com.horus.audiocompanion.data.HorusPreferencesRepository(context).videoOutputSettings }.collectAsState(initial = VideoOutputSettings())
    var decoderPrefManuallyChanged by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(outputSettings.defaultDecoderMode) { if (!decoderPrefManuallyChanged) decoderPref = outputSettings.defaultDecoderMode }
    val resumePositions = remember { mutableMapOf<String, Long>() }
    val failoverCoordinator = remember(videoUri, iptvState.backupStreamUrl) {
        StreamFailoverCoordinator(videoUri?.toString().orEmpty(), listOfNotNull(iptvState.backupStreamUrl))
    }
    fun pushStudioDsp(next: VideoStudioDspState) {
        val passthrough = outputSettings.hdmiAudioMode == HdmiAudioOutputMode.HDMI_PASSTHROUGH
        studioState = HorusSurfaceRebindPolicy.syncBoostToProcessor(horusAudioProcessor, next, externalBoostEnabled, next.boostDb, passthrough)
        if (next.dspEnabled != externalBoostEnabled && next.boostDb > 0.05f) onExternalBoostEnabledChange(next.dspEnabled)
        if (kotlin.math.abs(next.boostDb - externalBoostDb) > 0.05f) onExternalBoostDbChange(next.boostDb)
    }

    fun applyBrightness(norm: Float) { brightness = norm; HorusSurfaceRebindPolicy.applyWindowBrightness(context, norm) }

    val (exoPlayer, playerGeneration) = rememberSwitchableExoPlayer(context, horusAudioProcessor, iptvState.customUserAgent, decoderPref, { playerViewRef }, { textureViewRef }) { pendingSwitchSnapshot = it }
    LaunchedEffect(externalBoostEnabled, externalBoostDb, outputSettings.hdmiAudioMode, exoPlayer) {
        val passthrough = outputSettings.hdmiAudioMode == HdmiAudioOutputMode.HDMI_PASSTHROUGH
        studioState = HorusSurfaceRebindPolicy.syncBoostToProcessor(horusAudioProcessor, studioState, externalBoostEnabled, externalBoostDb, passthrough)
    }

    DisposableEffect(exoPlayer) {
        var watchdogJob: kotlinx.coroutines.Job = kotlinx.coroutines.Job()
        val listener = HorusVideoExoPlayerFactory.createListener(
            exoPlayer = exoPlayer, videoUri = { videoUri }, isIptvActive = { iptvState.activeChannel != null },
            failoverCoordinator = failoverCoordinator, scope = scope, onPlayingChanged = { isPlaying = it },
            onAudioSessionBound = { sid -> activeAudioSessionId = sid; onAudioSessionBound(sid) },
            onTracksUpdated = { a, t -> audioTracks = a; textTracks = t },
            onDurationReady = { durationMs = it }, onErrorNotice = { errorMsg = it }, onBufferingChanged = { isBuffering = it },
            onDecoderFailure = {
                if (outputSettings.seamlessAutoFallback && !decoderFallbackTried) {
                    decoderFallbackTried = true
                    val failed = decoderPref; val nextPref = HorusDecoderSwitch.fallbackFor(failed)
                    decoderPref = nextPref; gestureHudText = HorusDecoderSwitch.fallbackNotice(failed, nextPref); true
                } else false
            },
            onStartNoFrameWatchdog = {
                watchdogJob.cancel()
                watchdogJob = scope.launch {
                    delay(2500)
                    val hasVideo = exoPlayer.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                    if (HorusSurfaceRebindPolicy.shouldTriggerNoFrameFallback(hasVideo, isPlaying, exoPlayer.playWhenReady, exoPlayer.playbackState, false, decoderFallbackTried) && outputSettings.seamlessAutoFallback) {
                        decoderFallbackTried = true
                        val failed = decoderPref; val nextPref = HorusDecoderSwitch.fallbackFor(failed)
                        decoderPref = nextPref
                        gestureHudText = "No video frame — ${HorusDecoderSwitch.fallbackNotice(failed, nextPref)}"
                    }
                }
            },
            onCancelNoFrameWatchdog = { watchdogJob.cancel() },
            onFirstFrameRendered = { exoPlayer.setSeekParameters(androidx.media3.exoplayer.SeekParameters.DEFAULT) },
            onMediaItemTransition = { nextUri -> if (nextUri != null && nextUri != videoUri) onSelectStreamUri(nextUri) },
        )
        val analyticsListener = createHorusDecoderAnalyticsListener({ decoderPref }, { playerGeneration }) { gestureHudText = it }
        registerHorusVideoListeners(exoPlayer, listener, analyticsListener)
        HorusVideoExoPlayerFactory.setImmersiveFullscreen(context, true)
        if (exoPlayer.audioSessionId > 0) { activeAudioSessionId = exoPlayer.audioSessionId; onAudioSessionBound(exoPlayer.audioSessionId) }
        onDispose {
            watchdogJob.cancel()
            HorusVideoExoPlayerFactory.setImmersiveFullscreen(context, false)
            runCatching { videoUri?.toString()?.let { resumePositions[it] = exoPlayer.currentPosition.coerceAtLeast(0L) } }
            runCatching { exoPlayer.removeListener(listener) }; runCatching { exoPlayer.removeAnalyticsListener(analyticsListener) }; runCatching { playerViewRef?.player = null }; runCatching { exoPlayer.clearVideoSurface() }; runCatching { textureViewRef?.let { exoPlayer.clearVideoTextureView(it) } }; runCatching { exoPlayer.stop() }; runCatching { exoPlayer.release() }
            (context as? Activity)?.takeIf { !it.isDestroyed && !it.isFinishing }?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = initialBrightness } }
        }
    }

    LaunchedEffect(videoUri, exoPlayer, surfaceReady) {
        if (videoUri == null) {
            runCatching { exoPlayer.stop() }; isPlaying = false
        } else if (!surfaceReady) {
            return@LaunchedEffect
        } else if (!HorusVideoUriValidator.isSafePlaybackUri(videoUri.toString())) {
            runCatching { exoPlayer.stop() }; isPlaying = false
            val refusal = "Blocked unsafe media URI scheme or restricted path"
            errorMsg = refusal; HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.FAILED, refusal)
        } else {
            val currentPlayerUri = exoPlayer.currentMediaItem?.localConfiguration?.uri
            if (currentPlayerUri != videoUri || exoPlayer.mediaItemCount == 0 || pendingSwitchSnapshot != null) {
                errorMsg = null; HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.CONNECTING, null)
                val snap = pendingSwitchSnapshot; pendingSwitchSnapshot = null
                val savedPos = snap?.positionMs ?: resumePositions[videoUri.toString()] ?: positionMs.takeIf { it > 1000L } ?: 0L
                val queue = HorusSurfaceRebindPolicy.resolveVideoQueue(videoUri, videoQueue)
                HorusExternalPlayerLauncher.preparePlaybackSafely(exoPlayer, videoUri, savedPos, snap?.speed ?: speed, snap?.repeatMode ?: repeatMode.exoRepeatMode, snap?.playWhenReady ?: true, queue) { errorMsg = it }
            }
        }
    }

    LaunchedEffect(controlsVisible, isPlaying, isBuffering, isSeekingPreview, panels, showQuickActions) {
        val anyDialog = panels.showAudioDrawer || panels.showIptvDrawer || panels.showAudioTrackDialog ||
            panels.showSubtitleDialog || panels.showSpeedDialog || showQuickActions
        if (VideoHudVisibilityStateMachine.shouldAutoHide(controlsVisible, isPlaying, isBuffering, isSeekingPreview, anyDialog, panels.controlsLocked)) {
            delay(VideoHudVisibilityStateMachine.AUTO_HIDE_DELAY_MS)
            controlsVisible = false
        }
    }

    LaunchedEffect(isPlaying, exoPlayer) {
        while (isPlaying) {
            if (!isSeekingPreview) {
                positionMs = exoPlayer.currentPosition.coerceAtLeast(0L); durationMs = exoPlayer.duration.coerceAtLeast(0L)
                videoUri?.toString()?.let { resumePositions[it] = positionMs }
                val a = abRepeatStartMs; val b = abRepeatEndMs
                if (a != null && b != null && b > a + 500L && positionMs >= b) exoPlayer.seekTo(a)
            }
            val snap = horusAudioProcessor.latestMetering
            studioState = studioState.copy(liveOutputPeakDbfs = snap.outputPeakDbfs, liveGainReductionDb = snap.gainReductionDb)
            delay(250)
        }
    }

    val activeSub = remember(subtitleCues, positionMs, subtitleDelayMs, btAvSyncMs) { SrtVttSubtitleParser.findActiveCue(subtitleCues, positionMs, subtitleDelayMs + btAvSyncMs) }
    val media3ResizeMode = when (aspectMode) {
        VideoAspectMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT; VideoAspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        VideoAspectMode.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM; VideoAspectMode.RATIO_16_9 -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH
    }

    Box(modifier = Modifier.fillMaxSize().background(DarkColors.Background).onSizeChanged { viewportSize = it }) {
        if (videoUri != null) {
            val videoModifier = if (aspectMode == VideoAspectMode.RATIO_16_9) Modifier.fillMaxWidth().aspectRatio(16f / 9f).align(Alignment.Center) else Modifier.fillMaxSize()
            androidx.compose.runtime.key(playerGeneration) {
                AndroidView(
                    factory = { ctx ->
                        (LayoutInflater.from(ctx).inflate(R.layout.view_horus_video_player, null, false) as PlayerView).apply {
                            player = exoPlayer; useController = false; resizeMode = media3ResizeMode; playerViewRef = this
                            textureViewRef = videoSurfaceView as? TextureView
                            textureViewRef?.let { installTextureSurfaceListener(it) { surfaceReady = it } }
                            surfaceReady = textureViewRef?.let(HorusSurfaceRebindPolicy::isTextureSurfaceReady) == true
                        }
                    },
                    update = { view ->
                        playerViewRef = view; if (view.player !== exoPlayer) { view.player = exoPlayer; view.onResume() }
                        view.resizeMode = media3ResizeMode; textureViewRef = view.videoSurfaceView as? TextureView
                        surfaceReady = textureViewRef?.let(HorusSurfaceRebindPolicy::isTextureSurfaceReady) == true
                    },
                    onRelease = { view -> view.player = null },
                    modifier = videoModifier.graphicsLayer(scaleX = zoomScale, scaleY = zoomScale).horusVideoGestures(
                        controlsLocked = panels.controlsLocked, viewportSize = viewportSize, durationMs = durationMs, speed = speed,
                        systemVolumePercent = systemVolumePercent, brightness = brightness, exoPlayer = exoPlayer, scope = scope,
                        onZoomDelta = { z -> zoomScale = (zoomScale * z).coerceIn(1.0f, 3.0f) },
                        onPositionPreview = { pos, active -> isSeekingPreview = active; seekPreviewMs = pos; positionMs = pos },
                        onCommitSeek = { pos -> exoPlayer.seekTo(pos); positionMs = pos },
                        onBrightnessChange = ::applyBrightness, onVolumeChange = onSystemVolumeChange,
                        onHudText = { gestureHudText = it }, onSingleTap = { controlsVisible = VideoHudVisibilityStateMachine.onSingleTap(controlsVisible) },
                        onVerticalGestureIndicator = { side, frac -> verticalGestureSide = side; if (frac != null) verticalGestureFraction = frac },
                    ),
                )
            }
        } else { VideoEmptyLaunchView(supportedDecoders, onPickVideo, { panels = panels.copy(showIptvDrawer = true) }, Modifier.align(Alignment.Center)) }

        if (panels.controlsLocked) {
            VideoUnlockPill({ panels = panels.copy(controlsLocked = false) }, Modifier.align(Alignment.TopStart))
        } else if (controlsVisible) {
            VideoTopControlBar(
                context = context, title = iptvState.activeChannel?.name ?: (videoUri?.lastPathSegment ?: "HORUS"),
                iptvStatus = if (iptvState.activeChannel != null) iptvState.reconnectNotice ?: iptvState.connectionState.name else null,
                iptvPlaying = iptvState.connectionState == IptvStreamConnectionState.PLAYING, decoderPref = decoderPref,
                showIptvDrawer = panels.showIptvDrawer, showAudioDrawer = panels.showAudioDrawer,
                boostHighlighted = studioState.dspEnabled && studioState.boostDb > 0f,
                subtitlesHighlighted = subtitleCues.isNotEmpty() || textTracks.any { it.selected }, speedHighlighted = speed != 1.0f,
                onBack = onBack,
                onCycleDecoder = { decoderPrefManuallyChanged = true; decoderPref = when (decoderPref) { VideoDecoderPreference.HW -> VideoDecoderPreference.HW_PLUS; VideoDecoderPreference.HW_PLUS -> VideoDecoderPreference.SW; VideoDecoderPreference.SW -> VideoDecoderPreference.HW } },
                onToggleIptvDrawer = { panels = panels.copy(showIptvDrawer = !panels.showIptvDrawer, showAudioDrawer = false) },
                onToggleAudioDrawer = { panels = panels.copy(showAudioDrawer = !panels.showAudioDrawer, showIptvDrawer = false) },
                onOpenAudioTracks = { panels = panels.copy(showAudioTrackDialog = true) }, onOpenSubtitles = { panels = panels.copy(showSubtitleDialog = true) },
                onOpenSpeed = { panels = panels.copy(showSpeedDialog = true) },
                onLockControls = { panels = panels.copy(controlsLocked = true, showAudioDrawer = false, showIptvDrawer = false) },
                isLandscapeLocked = isLandscapeLocked,
                onToggleRotate = { isLandscapeLocked = !isLandscapeLocked; (context as? Activity)?.requestedOrientation = if (isLandscapeLocked) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED },
                showQuickActions = showQuickActions, onToggleQuickActions = { showQuickActions = !showQuickActions },
                repeatMode = repeatMode, onCycleRepeat = { repeatMode = repeatMode.next(); exoPlayer.repeatMode = repeatMode.exoRepeatMode; gestureHudText = repeatMode.label },
                abRepeatActive = abRepeatStartMs != null,
                speed = speed, bgAudioActive = bgAudioActive,
                onToggleBgAudio = { bgAudioActive = !bgAudioActive; gestureHudText = if (bgAudioActive) "BG Audio ON" else "BG Audio OFF" },
                nightModeActive = nightModeActive,
                onToggleNight = { nightModeActive = !nightModeActive; pushStudioDsp(studioState.copy(dspEnabled = true)) },
                muted = muted, onToggleMute = { muted = !muted; exoPlayer.volume = if (muted) 0f else 1f },
                sleepActive = sleepMinutes > 0,
                onCycleSleep = { sleepMinutes = when (sleepMinutes) { 0 -> 15; 15 -> 30; 30 -> 60; else -> 0 }; gestureHudText = if (sleepMinutes > 0) "Sleep ${sleepMinutes}m" else "Sleep OFF" },
                onSnap = { gestureHudText = if (textureViewRef?.bitmap != null) "Frame captured" else "Snap unavailable" },
                onToggleAbRepeat = { when { abRepeatStartMs == null -> abRepeatStartMs = positionMs; abRepeatEndMs == null -> abRepeatEndMs = positionMs.coerceAtLeast((abRepeatStartMs ?: 0L) + 1000L); else -> { abRepeatStartMs = null; abRepeatEndMs = null } } },
                onOpenExternalPlayer = { videoUri?.let { u -> HorusExternalPlayerLauncher.launchExternalPlayer(context, u).onFailure { errorMsg = it.message } } },
                modifier = Modifier.align(Alignment.TopCenter),
            )
            VideoBottomTransportBar(
                context = context, hasVideo = videoUri != null, isPlaying = isPlaying, activeSubtitle = null,
                displayPositionMs = if (isSeekingPreview) seekPreviewMs else positionMs, durationMs = durationMs, aspectMode = aspectMode,
                onTogglePlayPause = { if (isPlaying) exoPlayer.pause() else exoPlayer.play() },
                onSeekPreview = { isSeekingPreview = true; seekPreviewMs = it },
                onSeekCommit = { positionMs = seekPreviewMs; exoPlayer.seekTo(seekPreviewMs); isSeekingPreview = false },
                onCycleAspect = { aspectMode = aspectMode.next(); gestureHudText = aspectMode.label; scope.launch { delay(900); gestureHudText = null } },
                onLockControls = { panels = panels.copy(controlsLocked = true, showAudioDrawer = false, showIptvDrawer = false) },
                onPrevTrack = { HorusSurfaceRebindPolicy.skipPrevious(exoPlayer, repeatMode) },
                onNextTrack = { HorusSurfaceRebindPolicy.skipNext(exoPlayer, repeatMode, durationMs) },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        verticalGestureSide?.let { side ->
            VideoVerticalGestureIndicator(side, verticalGestureFraction, Modifier.align(if (side == "BRIGHT") Alignment.CenterStart else Alignment.CenterEnd))
        }
        activeSub?.let { VideoSubtitleOverlay(it, subtitleFontSizeSp, subtitleBgAlpha, subtitleBottomOffsetDp, panels.controlsLocked, Modifier.align(Alignment.BottomCenter)) }
        gestureHudText?.let { VideoGestureHud(it, Modifier.align(Alignment.Center)) }
        errorMsg?.let { err -> VideoErrorBanner(
            errorMessage = err, showTrySoftwareDecoder = decoderPref != VideoDecoderPreference.SW,
            onTrySoftwareDecoder = { decoderPref = VideoDecoderPreference.SW; errorMsg = null },
            onRetry = { videoUri?.let { u -> errorMsg = null; val q = (if (videoQueue.contains(u)) videoQueue else listOf(u) + videoQueue).distinct(); HorusExternalPlayerLauncher.preparePlaybackSafely(exoPlayer, u, positionMs, speed, repeatMode.exoRepeatMode, queueUris = q) { errorMsg = it } } },
            onOpenExternalPlayer = { videoUri?.let { u -> HorusExternalPlayerLauncher.launchExternalPlayer(context, u).onFailure { errorMsg = it.message } } },
            onDismiss = { errorMsg = null }, modifier = Modifier.align(Alignment.Center),
        ) }
        HorusVideoOverlayDrawersAndDialogs(
            panels = panels, iptvState = iptvState, activeAudioSessionId = activeAudioSessionId, studioState = studioState,
            exoPlayer = exoPlayer, audioTracks = audioTracks, textTracks = textTracks, speed = speed,
            subtitleDelayMs = subtitleDelayMs, subtitleFontSizeSp = subtitleFontSizeSp, subtitleBgAlpha = subtitleBgAlpha,
            subtitleBottomOffsetDp = subtitleBottomOffsetDp, btAvSyncMs = btAvSyncMs, onPushStudioDsp = ::pushStudioDsp,
            onSelectStreamUri = onSelectStreamUri, onPickSubtitle = onPickSubtitle,
            onUpdateSubtitleDelayMs = { subtitleDelayMs = it }, onUpdateSubtitleFontSizeSp = { subtitleFontSizeSp = it },
            onUpdateSubtitleBgAlpha = { subtitleBgAlpha = it }, onUpdateSubtitleBottomOffsetDp = { subtitleBottomOffsetDp = it },
            onUpdateBtAvSyncMs = { btAvSyncMs = it }, onUpdateSpeed = { speed = it }, onUpdatePanels = { panels = it },
        )
    }
}
