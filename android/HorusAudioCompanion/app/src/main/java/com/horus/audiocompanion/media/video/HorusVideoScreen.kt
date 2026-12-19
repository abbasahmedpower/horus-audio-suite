package com.horus.audiocompanion.media.video

import android.app.Activity
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.compose.BackHandler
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
    var activeAudioSessionId by remember { mutableIntStateOf(0) }
    var panels by remember { mutableStateOf(VideoOverlayPanelFlags()) }
    var studioState by remember { mutableStateOf(VideoStudioDspState(dspEnabled = externalBoostEnabled, boostDb = externalBoostDb)) }
    var audioTracks by remember { mutableStateOf<List<MediaTrackOption>>(emptyList()) }
    var textTracks by remember { mutableStateOf<List<MediaTrackOption>>(emptyList()) }

    val initialBrightness = remember(context) { (context as? Activity)?.window?.attributes?.screenBrightness ?: -1.0f }
    var brightness by remember { mutableFloatStateOf(initialBrightness) }
    var isSeekingPreview by remember { mutableStateOf(false) }
    var seekPreviewMs by remember { mutableLongStateOf(0L) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var viewportSize by remember { mutableStateOf(IntSize(1080, 720)) }
    var isLandscapeLocked by rememberSaveable { mutableStateOf(false) }
    var showQuickActions by remember { mutableStateOf(false) }
    var loopEnabled by rememberSaveable { mutableStateOf(false) }
    var abRepeatStartMs by remember { mutableStateOf<Long?>(null) }
    var abRepeatEndMs by remember { mutableStateOf<Long?>(null) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var pendingSwitchSnapshot by remember { mutableStateOf<DecoderSwitchSnapshot?>(null) }
    var decoderFallbackTried by remember(videoUri) { mutableStateOf(false) }

    BackHandler(enabled = true) {
        when {
            panels.showSubtitleDialog -> panels = panels.copy(showSubtitleDialog = false)
            panels.showAudioTrackDialog -> panels = panels.copy(showAudioTrackDialog = false)
            panels.showSpeedDialog -> panels = panels.copy(showSpeedDialog = false)
            panels.showAudioDrawer -> panels = panels.copy(showAudioDrawer = false)
            panels.showIptvDrawer -> panels = panels.copy(showIptvDrawer = false)
            showQuickActions -> showQuickActions = false
            panels.controlsLocked -> panels = panels.copy(controlsLocked = false)
            else -> { isLandscapeLocked = false; (context as? Activity)?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED; onBack() }
        }
    }

    val supportedDecoders = remember { DeviceCodecInspector.listSupportedVideoDecoders() }
    val resumePositions = remember { mutableMapOf<String, Long>() }
    val failoverCoordinator = remember(videoUri, iptvState.backupStreamUrl) {
        StreamFailoverCoordinator(videoUri?.toString().orEmpty(), listOfNotNull(iptvState.backupStreamUrl))
    }

    fun pushStudioDsp(next: VideoStudioDspState) {
        studioState = HorusSurfaceRebindPolicy.syncBoostToProcessor(horusAudioProcessor, next, next.dspEnabled, next.boostDb)
        if (next.dspEnabled != externalBoostEnabled) onExternalBoostEnabledChange(next.dspEnabled)
        if (kotlin.math.abs(next.boostDb - externalBoostDb) > 0.05f) onExternalBoostDbChange(next.boostDb)
    }

    fun applyBrightness(norm: Float) {
        brightness = norm
        val act = context as? Activity ?: return
        val lp = act.window.attributes
        lp.screenBrightness = norm
        act.window.attributes = lp
    }

    val exoPlayer = rememberSwitchableExoPlayer(context, horusAudioProcessor, iptvState.customUserAgent, decoderPref, { playerViewRef }, { textureViewRef }) { pendingSwitchSnapshot = it }

    LaunchedEffect(externalBoostEnabled, externalBoostDb, exoPlayer) {
        studioState = HorusSurfaceRebindPolicy.syncBoostToProcessor(horusAudioProcessor, studioState, externalBoostEnabled, externalBoostDb)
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
                if (!decoderFallbackTried) {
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
                    if (hasVideo && isPlaying && exoPlayer.playWhenReady && exoPlayer.playbackState == Player.STATE_READY && !decoderFallbackTried) {
                        decoderFallbackTried = true
                        val failed = decoderPref; val nextPref = HorusDecoderSwitch.fallbackFor(failed)
                        decoderPref = nextPref
                        gestureHudText = "No video frame — ${HorusDecoderSwitch.fallbackNotice(failed, nextPref)}"
                    }
                }
            },
            onCancelNoFrameWatchdog = { watchdogJob.cancel() },
        )
        exoPlayer.addListener(listener)
        HorusVideoExoPlayerFactory.setImmersiveFullscreen(context, true)
        if (exoPlayer.audioSessionId > 0) { activeAudioSessionId = exoPlayer.audioSessionId; onAudioSessionBound(exoPlayer.audioSessionId) }
        onDispose {
            watchdogJob.cancel()
            HorusVideoExoPlayerFactory.setImmersiveFullscreen(context, false)
            runCatching { videoUri?.toString()?.let { resumePositions[it] = exoPlayer.currentPosition.coerceAtLeast(0L) } }
            runCatching { exoPlayer.removeListener(listener) }; runCatching { playerViewRef?.player = null }; runCatching { exoPlayer.clearVideoSurface() }; runCatching { textureViewRef?.let { exoPlayer.clearVideoTextureView(it) } }; runCatching { exoPlayer.stop() }; runCatching { exoPlayer.release() }
            (context as? Activity)?.takeIf { !it.isDestroyed && !it.isFinishing }?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = initialBrightness } }
        }
    }

    LaunchedEffect(videoUri, exoPlayer) {
        if (videoUri == null) {
            runCatching { exoPlayer.stop() }; isPlaying = false
        } else if (!HorusVideoUriValidator.isSafePlaybackUri(videoUri.toString())) {
            runCatching { exoPlayer.stop() }; isPlaying = false
            val refusal = "Blocked unsafe media URI scheme or restricted path"
            errorMsg = refusal; HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.FAILED, refusal)
        } else {
            errorMsg = null; HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.CONNECTING, null)
            val snap = pendingSwitchSnapshot
            pendingSwitchSnapshot = null
            val savedPos = snap?.positionMs ?: resumePositions[videoUri.toString()] ?: positionMs.takeIf { it > 1000L } ?: 0L
            HorusExternalPlayerLauncher.preparePlaybackSafely(exoPlayer, videoUri, savedPos, snap?.speed ?: speed, loopEnabled, snap?.playWhenReady ?: true) { errorMsg = it }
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
                positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                durationMs = exoPlayer.duration.coerceAtLeast(0L)
                videoUri?.toString()?.let { resumePositions[it] = positionMs }
                val a = abRepeatStartMs
                val b = abRepeatEndMs
                if (a != null && b != null && b > a + 500L && positionMs >= b) {
                    exoPlayer.seekTo(a)
                }
            }
            val snap = horusAudioProcessor.latestMetering
            studioState = studioState.copy(liveOutputPeakDbfs = snap.outputPeakDbfs, liveGainReductionDb = snap.gainReductionDb)
            delay(250)
        }
    }

    val activeSub = remember(subtitleCues, positionMs, subtitleDelayMs, btAvSyncMs) {
        SrtVttSubtitleParser.findActiveCue(subtitleCues, positionMs, subtitleDelayMs + btAvSyncMs)
    }
    val media3ResizeMode = when (aspectMode) {
        VideoAspectMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        VideoAspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        VideoAspectMode.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        VideoAspectMode.RATIO_16_9 -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH
    }

    Box(modifier = Modifier.fillMaxSize().background(DarkColors.Background).onSizeChanged { viewportSize = it }) {
        if (videoUri != null) {
            val videoModifier = if (aspectMode == VideoAspectMode.RATIO_16_9) Modifier.fillMaxWidth().aspectRatio(16f / 9f).align(Alignment.Center) else Modifier.fillMaxSize()
            AndroidView(
                factory = { ctx ->
                    (LayoutInflater.from(ctx).inflate(R.layout.horus_texture_player_view, null, false) as PlayerView).apply {
                        player = exoPlayer; useController = false; resizeMode = media3ResizeMode; playerViewRef = this
                        textureViewRef = videoSurfaceView as? TextureView
                    }
                },
                update = { view ->
                    playerViewRef = view; if (view.player !== exoPlayer) { view.player = exoPlayer; view.onResume() }
                    view.resizeMode = media3ResizeMode; textureViewRef = view.videoSurfaceView as? TextureView
                },
                modifier = videoModifier.graphicsLayer(scaleX = zoomScale, scaleY = zoomScale).horusVideoGestures(
                    controlsLocked = panels.controlsLocked, viewportSize = viewportSize, durationMs = durationMs, speed = speed,
                    systemVolumePercent = systemVolumePercent, brightness = brightness, exoPlayer = exoPlayer, scope = scope,
                    onZoomDelta = { z -> zoomScale = (zoomScale * z).coerceIn(1.0f, 3.0f) },
                    onPositionPreview = { pos, active -> isSeekingPreview = active; seekPreviewMs = pos; positionMs = pos },
                    onCommitSeek = { pos -> exoPlayer.seekTo(pos); positionMs = pos },
                    onBrightnessChange = ::applyBrightness, onVolumeChange = onSystemVolumeChange,
                    onHudText = { gestureHudText = it }, onSingleTap = { controlsVisible = VideoHudVisibilityStateMachine.onSingleTap(controlsVisible) },
                ),
            )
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
                onCycleDecoder = { decoderPref = when (decoderPref) { VideoDecoderPreference.HW -> VideoDecoderPreference.HW_PLUS; VideoDecoderPreference.HW_PLUS -> VideoDecoderPreference.SW; VideoDecoderPreference.SW -> VideoDecoderPreference.HW } },
                onToggleIptvDrawer = { panels = panels.copy(showIptvDrawer = !panels.showIptvDrawer, showAudioDrawer = false) },
                onToggleAudioDrawer = { panels = panels.copy(showAudioDrawer = !panels.showAudioDrawer, showIptvDrawer = false) },
                onOpenAudioTracks = { panels = panels.copy(showAudioTrackDialog = true) }, onOpenSubtitles = { panels = panels.copy(showSubtitleDialog = true) },
                onOpenSpeed = { panels = panels.copy(showSpeedDialog = true) },
                onLockControls = { panels = panels.copy(controlsLocked = true, showAudioDrawer = false, showIptvDrawer = false) },
                isLandscapeLocked = isLandscapeLocked,
                onToggleRotate = { isLandscapeLocked = !isLandscapeLocked; (context as? Activity)?.requestedOrientation = if (isLandscapeLocked) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED },
                showQuickActions = showQuickActions, onToggleQuickActions = { showQuickActions = !showQuickActions },
                loopEnabled = loopEnabled, onToggleLoop = { loopEnabled = !loopEnabled; exoPlayer.repeatMode = if (loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF },
                abRepeatActive = abRepeatStartMs != null,
                onToggleAbRepeat = { when { abRepeatStartMs == null -> abRepeatStartMs = positionMs; abRepeatEndMs == null -> abRepeatEndMs = positionMs.coerceAtLeast((abRepeatStartMs ?: 0L) + 1000L); else -> { abRepeatStartMs = null; abRepeatEndMs = null } } },
                onOpenExternalPlayer = { videoUri?.let { u -> HorusExternalPlayerLauncher.launchExternalPlayer(context, u).onFailure { errorMsg = it.message } } },
                modifier = Modifier.align(Alignment.TopCenter),
            )
            VideoBottomTransportBar(
                hasVideo = videoUri != null, isPlaying = isPlaying, activeSubtitle = null,
                displayPositionMs = if (isSeekingPreview) seekPreviewMs else positionMs, durationMs = durationMs, aspectMode = aspectMode,
                onTogglePlayPause = { if (isPlaying) exoPlayer.pause() else exoPlayer.play() },
                onSeekPreview = { isSeekingPreview = true; seekPreviewMs = it },
                onSeekCommit = { positionMs = seekPreviewMs; exoPlayer.seekTo(seekPreviewMs); isSeekingPreview = false },
                onCycleAspect = { aspectMode = aspectMode.next(); gestureHudText = aspectMode.label; scope.launch { delay(900); gestureHudText = null } },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        activeSub?.let { VideoSubtitleOverlay(it, subtitleFontSizeSp, subtitleBgAlpha, subtitleBottomOffsetDp, panels.controlsLocked, Modifier.align(Alignment.BottomCenter)) }
        gestureHudText?.let { VideoGestureHud(it, Modifier.align(Alignment.Center)) }
        errorMsg?.let { err -> VideoErrorBanner(
            errorMessage = err, showTrySoftwareDecoder = decoderPref != VideoDecoderPreference.SW,
            onTrySoftwareDecoder = { decoderPref = VideoDecoderPreference.SW; errorMsg = null },
            onRetry = { videoUri?.let { u -> errorMsg = null; HorusExternalPlayerLauncher.preparePlaybackSafely(exoPlayer, u, positionMs, speed, loopEnabled) { errorMsg = it } } },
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
