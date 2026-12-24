package com.horus.audiocompanion.media.video

import android.app.Activity
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.LayoutInflater
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor
import com.horus.audiocompanion.media.iptv.HorusIptvRepository
import com.horus.audiocompanion.media.iptv.IptvStreamConnectionState
import com.horus.audiocompanion.media.iptv.StreamFailoverCoordinator
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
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
    videoOutputSettingsFlow: Flow<VideoOutputSettings>? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val iptvState by HorusIptvRepository.state.collectAsState()

    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var positionMs by rememberSaveable { mutableLongStateOf(0L) }
    var durationMs by rememberSaveable { mutableLongStateOf(0L) }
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
    var studioState by remember {
        mutableStateOf(VideoStudioDspState(dspEnabled = externalBoostEnabled, boostDb = externalBoostDb))
    }
    var audioTracks by remember { mutableStateOf<List<MediaTrackOption>>(emptyList()) }
    var textTracks by remember { mutableStateOf<List<MediaTrackOption>>(emptyList()) }

    val initialBrightness = remember(context) { HorusSurfaceRebindPolicy.resolveInitialBrightness(context) }
    var brightness by remember { mutableFloatStateOf(initialBrightness) }
    var verticalGestureSide by remember { mutableStateOf<String?>(null) }
    var verticalGestureFraction by remember { mutableFloatStateOf(0.5f) }
    var muted by rememberSaveable { mutableStateOf(false) }
    var bgAudioActive by rememberSaveable { mutableStateOf(false) }
    var nightModeActive by rememberSaveable { mutableStateOf(false) }
    var sleepMinutes by rememberSaveable { mutableIntStateOf(0) }
    var isSeekingPreview by remember { mutableStateOf(false) }
    var seekPreviewMs by remember { mutableLongStateOf(0L) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var viewportSize by remember { mutableStateOf(IntSize(1080, 720)) }
    var isLandscapeLocked by rememberSaveable { mutableStateOf(false) }
    var showQuickActions by remember { mutableStateOf(false) }
    var repeatMode by rememberSaveable { mutableStateOf(VideoRepeatMode.OFF) }
    var abRepeatStartMs by remember { mutableStateOf<Long?>(null) }
    var abRepeatEndMs by remember { mutableStateOf<Long?>(null) }

    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var pendingSwitchSnapshot by remember { mutableStateOf<DecoderSwitchSnapshot?>(null) }
    var pendingPlaybackSnapshot by remember { mutableStateOf<HorusPlaybackStateSnapshot?>(null) }
    var pendingTrackRestoreSnapshot by remember { mutableStateOf<HorusPlaybackStateSnapshot?>(null) }
    var videoPolicyOverride by remember(videoUri) { mutableStateOf<VideoDecoderPolicy?>(null) }
    var audioPolicyOverride by remember(videoUri) { mutableStateOf<AudioDecoderPolicy?>(null) }
    var forcePcmAudioRecovery by remember(videoUri) { mutableStateOf(false) }

    val outputSettings by rememberVideoOutputSettings(context, videoOutputSettingsFlow)
    val hdmiPassthrough = outputSettings.hdmiAudioMode == HdmiAudioOutputMode.HDMI_PASSTHROUGH && !forcePcmAudioRecovery

    val requestedMode = PlaybackModePolicy.fromLegacy(decoderPref)
    val (derivedVideoPolicy, derivedAudioPolicy) = Media3DecoupledDecoderPolicy.deriveTrackPolicies(
        requestedMode = requestedMode,
        hasBundledAudioExtension = false,
        hdmiPassthrough = hdmiPassthrough,
    )
    val effectiveVideoPolicy = videoPolicyOverride ?: derivedVideoPolicy
    val effectiveAudioPolicy = audioPolicyOverride ?: derivedAudioPolicy

    val fallbackStateMachine = remember {
        DecoderFallbackStateMachine(
            initialVideoPolicy = derivedVideoPolicy,
            initialAudioPolicy = derivedAudioPolicy,
        )
    }

    LaunchedEffect(videoUri) {
        fallbackStateMachine.resetForNewMedia(effectiveVideoPolicy, effectiveAudioPolicy)
    }

    var resolvedConfig by remember(decoderPref, hdmiPassthrough, effectiveVideoPolicy, effectiveAudioPolicy) {
        mutableStateOf(
            ResolvedPlaybackConfiguration(
                requestedMode = requestedMode,
                videoPolicy = effectiveVideoPolicy,
                audioPolicy = effectiveAudioPolicy,
                audioOutputPath = Media3DecoupledDecoderPolicy.resolveAudioOutputPath(hdmiPassthrough),
                hwPlusExtensionStatus = HwPlusExtensionStatus.EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK,
            ),
        )
    }

    val sessionRebindCoordinator = remember(onAudioSessionBound) {
        HorusAudioSessionRebindCoordinator { event ->
            activeAudioSessionId = event.audioSessionId
            onAudioSessionBound(event.audioSessionId)
        }
    }

    HorusVideoBackHandler(
        context = context,
        panels = panels,
        showQuickActions = showQuickActions,
        onUpdatePanels = { panels = it },
        onCloseQuickActions = { showQuickActions = false },
    ) {
        isLandscapeLocked = false
        onBack()
    }

    val supportedDecoders = remember { DeviceCodecInspector.listSupportedVideoDecoders() }
    var decoderPrefManuallyChanged by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(outputSettings.defaultDecoderMode) {
        if (!decoderPrefManuallyChanged) {
            decoderPref = outputSettings.defaultDecoderMode
        }
    }

    val resumePositions = remember { mutableMapOf<String, Long>() }
    val failoverCoordinator = remember(videoUri, iptvState.backupStreamUrl) {
        StreamFailoverCoordinator(
            videoUri?.toString().orEmpty(),
            listOfNotNull(iptvState.backupStreamUrl),
        )
    }

    fun pushStudioDsp(next: VideoStudioDspState) {
        studioState = HorusSurfaceRebindPolicy.syncBoostToProcessor(
            processor = horusAudioProcessor,
            current = next,
            boostEnabled = externalBoostEnabled,
            boostDb = next.boostDb,
            hdmiPassthrough = hdmiPassthrough,
        )
        if (next.dspEnabled != externalBoostEnabled && next.boostDb > 0.05f) {
            onExternalBoostEnabledChange(next.dspEnabled)
        }
        if (kotlin.math.abs(next.boostDb - externalBoostDb) > 0.05f) {
            onExternalBoostDbChange(next.boostDb)
        }
    }

    fun applyBrightness(norm: Float) {
        brightness = norm
        HorusSurfaceRebindPolicy.applyWindowBrightness(context, norm)
    }

    val playerHandle = rememberSwitchableExoPlayer(
        context = context,
        audioProcessor = horusAudioProcessor,
        userAgent = iptvState.customUserAgent,
        decoderPref = decoderPref,
        playerView = { playerViewRef },
        textureView = { textureViewRef },
        onSwitched = { pendingSwitchSnapshot = it },
        hdmiPassthrough = hdmiPassthrough,
        videoPolicyOverride = videoPolicyOverride,
        audioPolicyOverride = audioPolicyOverride,
        muted = muted,
        onPlaybackSnapshotCaptured = { snap ->
            pendingPlaybackSnapshot = snap
            pendingTrackRestoreSnapshot = snap
        },
    )
    val exoPlayer = playerHandle.player
    val playerGeneration = playerHandle.generation

    // Screen-scoped fullscreen & brightness lifecycle (never thrashes MIUI InsetsController on player switches)
    DisposableEffect(Unit) {
        HorusVideoExoPlayerFactory.setImmersiveFullscreen(context, true)
        onDispose {
            HorusVideoExoPlayerFactory.setImmersiveFullscreen(context, false)
            HorusSurfaceRebindPolicy.restoreSystemBrightness(context)
        }
    }

    LaunchedEffect(playerGeneration) {
        sessionRebindCoordinator.onPlayerGenerationAdvanced(playerGeneration.toLong())
    }

    LaunchedEffect(externalBoostEnabled, externalBoostDb, hdmiPassthrough, exoPlayer) {
        studioState = HorusSurfaceRebindPolicy.syncBoostToProcessor(
            processor = horusAudioProcessor,
            current = studioState,
            boostEnabled = externalBoostEnabled,
            boostDb = externalBoostDb,
            hdmiPassthrough = hdmiPassthrough,
        )
    }

    DisposableEffect(exoPlayer) {
        val boundGeneration = playerGeneration
        val listener = HorusVideoExoPlayerFactory.createListener(
            exoPlayer = exoPlayer,
            videoUri = { videoUri },
            isIptvActive = { iptvState.activeChannel != null },
            failoverCoordinator = failoverCoordinator,
            scope = scope,
            onPlayingChanged = { isPlaying = it },
            onAudioSessionBound = { sid ->
                activeAudioSessionId = sid
                onAudioSessionBound(sid)
            },
            onTracksUpdated = { a, t ->
                audioTracks = a
                textTracks = t
                pendingTrackRestoreSnapshot?.let { snap ->
                    if (restoreSemanticTracksFromSnapshot(exoPlayer, exoPlayer.currentTracks, snap)) {
                        pendingTrackRestoreSnapshot = null
                    }
                }
            },
            onDurationReady = { durationMs = it },
            onErrorNotice = { errorMsg = it },
            onBufferingChanged = { isBuffering = it },
            onDecoderFailure = { error ->
                if (!outputSettings.seamlessAutoFallback) {
                    false
                } else {
                    val failureEvent = buildTypedDecoderFailureEvent(
                        error = error,
                        mediaItemId = videoUri?.toString().orEmpty(),
                        activeGeneration = fallbackStateMachine.activeGeneration,
                    )
                    when (val action = fallbackStateMachine.onFailure(failureEvent)) {
                        is FallbackAction.SwitchAudioPolicyOnly -> {
                            audioPolicyOverride = action.nextAudioPolicy
                            gestureHudText = action.reason
                            true
                        }
                        is FallbackAction.SwitchVideoPolicyOnly -> {
                            videoPolicyOverride = action.nextVideoPolicy
                            gestureHudText = action.reason
                            true
                        }
                        is FallbackAction.RebindSurfaceOnly -> {
                            playerViewRef?.let { view ->
                                view.player = null
                                view.player = exoPlayer
                                view.onResume()
                            }
                            true
                        }
                        is FallbackAction.AudioSinkRecovery -> {
                            forcePcmAudioRecovery = action.forcePcmDisablePassthrough
                            gestureHudText = action.reason
                            true
                        }
                        is FallbackAction.IgnoreStaleGeneration -> true
                        is FallbackAction.TerminalError -> false
                    }
                }
            },
            onFirstFrameRendered = { exoPlayer.setSeekParameters(SeekParameters.DEFAULT) },
            onMediaItemTransition = { nextUri ->
                if (nextUri != null && nextUri != videoUri) onSelectStreamUri(nextUri)
            },
            audioSessionRebindCoordinator = sessionRebindCoordinator,
            playerGeneration = { boundGeneration.toLong() },
        )
        val analyticsListener = createHorusDecoderAnalyticsListener(
            requestedMode = { decoderPref },
            generation = { playerGeneration },
            boundGeneration = boundGeneration,
            onHudDiagnostic = { gestureHudText = it },
            onVideoDecoderResolved = { name, cls ->
                resolvedConfig = resolvedConfig.copy(
                    resolvedVideoDecoderName = name,
                    resolvedVideoClassification = cls,
                )
            },
            onAudioDecoderResolved = { name, cls ->
                resolvedConfig = resolvedConfig.copy(
                    resolvedAudioDecoderName = name,
                    resolvedAudioClassification = cls,
                )
            },
        )
        registerHorusVideoListeners(exoPlayer, listener, analyticsListener)
        sessionRebindCoordinator.onAudioSessionIdChanged(boundGeneration.toLong(), exoPlayer.audioSessionId)

        onDispose {
            runCatching {
                videoUri?.toString()?.let { resumePositions[it] = exoPlayer.currentPosition.coerceAtLeast(0L) }
            }
            runCatching { exoPlayer.removeListener(listener) }
            runCatching { exoPlayer.removeAnalyticsListener(analyticsListener) }
            // Single-release guard ensures no duplicate stop()/release() if already switched
            playerHandle.releaseOnce(exoPlayer)
        }
    }

    LaunchedEffect(videoUri, exoPlayer) {
        if (videoUri == null) {
            runCatching { exoPlayer.stop() }
            isPlaying = false
        } else if (!HorusVideoUriValidator.isSafePlaybackUri(videoUri.toString())) {
            runCatching { exoPlayer.stop() }
            isPlaying = false
            val refusal = "Blocked unsafe media URI scheme or restricted path"
            errorMsg = refusal
            HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.FAILED, refusal)
        } else {
            val currentPlayerUri = exoPlayer.currentMediaItem?.localConfiguration?.uri
            if (currentPlayerUri != videoUri || exoPlayer.mediaItemCount == 0 || pendingSwitchSnapshot != null || pendingPlaybackSnapshot != null) {
                errorMsg = null
                HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.CONNECTING, null)
                val snap = pendingSwitchSnapshot
                val fullSnap = pendingPlaybackSnapshot
                pendingSwitchSnapshot = null
                pendingPlaybackSnapshot = null
                val savedPos = fullSnap?.positionMs
                    ?: snap?.positionMs
                    ?: resumePositions[videoUri.toString()]
                    ?: positionMs.takeIf { it > 1000L }
                    ?: 0L
                val queue = HorusSurfaceRebindPolicy.resolveVideoQueue(videoUri, videoQueue)
                HorusExternalPlayerLauncher.preparePlaybackSafely(
                    exoPlayer = exoPlayer,
                    videoUri = videoUri,
                    savedPosMs = savedPos,
                    speed = fullSnap?.playbackSpeed ?: snap?.speed ?: speed,
                    repeatMode = fullSnap?.repeatMode ?: snap?.repeatMode ?: repeatMode.exoRepeatMode,
                    playWhenReady = fullSnap?.playWhenReady ?: snap?.playWhenReady ?: true,
                    queueUris = queue,
                ) { errorMsg = it }
                fullSnap?.let { exoPlayer.shuffleModeEnabled = it.shuffleModeEnabled }
                val effectiveMuted = fullSnap?.isMuted ?: muted
                exoPlayer.volume = if (effectiveMuted) 0f else (fullSnap?.volume ?: 1f)
            }
        }
    }

    LaunchedEffect(gestureHudText, isSeekingPreview, verticalGestureSide) {
        if (gestureHudText != null && !isSeekingPreview && verticalGestureSide == null) {
            delay(1800L)
            gestureHudText = null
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

    LaunchedEffect(isPlaying, exoPlayer, controlsVisible, panels.showAudioDrawer, subtitleCues.isNotEmpty(), abRepeatStartMs) {
        while (isPlaying) {
            if (!isSeekingPreview) {
                val currentPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                val currentDur = exoPlayer.duration.coerceAtLeast(0L)
                videoUri?.toString()?.let { resumePositions[it] = currentPos }
                if (controlsVisible || subtitleCues.isNotEmpty() || abRepeatStartMs != null || durationMs == 0L) {
                    if (positionMs != currentPos) positionMs = currentPos
                    if (durationMs != currentDur) durationMs = currentDur
                }
                val a = abRepeatStartMs
                val b = abRepeatEndMs
                if (a != null && b != null && b > a + 500L && currentPos >= b) {
                    exoPlayer.seekTo(a)
                }
            }
            if (panels.showAudioDrawer) {
                val snap = horusAudioProcessor.latestMetering
                if (kotlin.math.abs(snap.outputPeakDbfs - studioState.liveOutputPeakDbfs) >= 0.25f ||
                    kotlin.math.abs(snap.gainReductionDb - studioState.liveGainReductionDb) >= 0.25f
                ) {
                    studioState = studioState.copy(
                        liveOutputPeakDbfs = snap.outputPeakDbfs,
                        liveGainReductionDb = snap.gainReductionDb,
                    )
                }
            }
            delay(if (panels.showAudioDrawer || subtitleCues.isNotEmpty()) 250L else 500L)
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkColors.Background)
            .onSizeChanged { viewportSize = it },
    ) {
        if (videoUri != null) {
            val videoModifier = if (aspectMode == VideoAspectMode.RATIO_16_9) {
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).align(Alignment.Center)
            } else {
                Modifier.fillMaxSize()
            }
            androidx.compose.runtime.key(playerGeneration) {
                AndroidView(
                    factory = { ctx ->
                        (LayoutInflater.from(ctx).inflate(R.layout.view_horus_video_player, null, false) as PlayerView).apply {
                            // Let Media3 PlayerView own its TextureView SurfaceTextureListener natively
                            // (never overwrite textureView.surfaceTextureListener after player binding).
                            player = exoPlayer
                            useController = false
                            resizeMode = media3ResizeMode
                            playerViewRef = this
                            textureViewRef = videoSurfaceView as? TextureView
                        }
                    },
                    update = { view ->
                        if (playerViewRef !== view) playerViewRef = view
                        if (view.player !== exoPlayer) {
                            view.player = exoPlayer
                            view.onResume()
                        }
                        if (view.resizeMode != media3ResizeMode) {
                            view.resizeMode = media3ResizeMode
                        }
                        val surfaceView = view.videoSurfaceView as? TextureView
                        if (textureViewRef !== surfaceView) textureViewRef = surfaceView
                    },
                    onRelease = { view ->
                        if (view.player === exoPlayer) view.player = null
                    },
                    modifier = videoModifier
                        .graphicsLayer(scaleX = zoomScale, scaleY = zoomScale)
                        .horusVideoGestures(
                            controlsLocked = panels.controlsLocked,
                            viewportSize = viewportSize,
                            durationMs = durationMs,
                            speed = speed,
                            systemVolumePercent = systemVolumePercent,
                            brightness = brightness,
                            exoPlayer = exoPlayer,
                            scope = scope,
                            onZoomDelta = { z -> zoomScale = (zoomScale * z).coerceIn(1.0f, 3.0f) },
                            onPositionPreview = { pos, active ->
                                isSeekingPreview = active
                                seekPreviewMs = pos
                                positionMs = pos
                            },
                            onCommitSeek = { pos ->
                                exoPlayer.seekTo(pos)
                                positionMs = pos
                            },
                            onBrightnessChange = ::applyBrightness,
                            onVolumeChange = onSystemVolumeChange,
                            onHudText = { gestureHudText = it },
                            onSingleTap = { controlsVisible = VideoHudVisibilityStateMachine.onSingleTap(controlsVisible) },
                            onVerticalGestureIndicator = { side, frac ->
                                verticalGestureSide = side
                                if (frac != null) verticalGestureFraction = frac
                            },
                        ),
                )
            }
        } else {
            VideoEmptyLaunchView(
                supportedDecoders = supportedDecoders,
                onPickVideo = onPickVideo,
                onOpenIptvDrawer = { panels = panels.copy(showIptvDrawer = true) },
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (panels.controlsLocked) {
            VideoUnlockPill(
                onUnlock = { panels = panels.copy(controlsLocked = false) },
                modifier = Modifier.align(Alignment.TopStart),
            )
        } else if (controlsVisible) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth(),
            ) {
                VideoTopControlBar(
                    context = context,
                    title = iptvState.activeChannel?.name ?: (videoUri?.lastPathSegment ?: "HORUS"),
                    iptvStatus = if (iptvState.activeChannel != null) iptvState.reconnectNotice ?: iptvState.connectionState.name else null,
                    iptvPlaying = iptvState.connectionState == IptvStreamConnectionState.PLAYING,
                    decoderPref = decoderPref,
                    showIptvDrawer = panels.showIptvDrawer,
                    showAudioDrawer = panels.showAudioDrawer,
                    boostHighlighted = studioState.dspEnabled && studioState.boostDb > 0f,
                    subtitlesHighlighted = subtitleCues.isNotEmpty() || textTracks.any { it.selected },
                    speedHighlighted = speed != 1.0f,
                    onBack = onBack,
                    onCycleDecoder = {
                        decoderPrefManuallyChanged = true
                        val nextPref = when (decoderPref) {
                            VideoDecoderPreference.HW -> VideoDecoderPreference.HW_PLUS
                            VideoDecoderPreference.HW_PLUS -> VideoDecoderPreference.SW
                            VideoDecoderPreference.SW -> VideoDecoderPreference.HW
                        }
                        videoPolicyOverride = null
                        audioPolicyOverride = null
                        val (nextVp, nextAp) = Media3DecoupledDecoderPolicy.deriveTrackPolicies(
                            requestedMode = PlaybackModePolicy.fromLegacy(nextPref),
                            hasBundledAudioExtension = false,
                            hdmiPassthrough = hdmiPassthrough,
                        )
                        fallbackStateMachine.beginManualModeSwitch(nextVp, nextAp)
                        decoderPref = nextPref
                    },
                    onToggleIptvDrawer = { panels = panels.copy(showIptvDrawer = !panels.showIptvDrawer, showAudioDrawer = false) },
                    onToggleAudioDrawer = { panels = panels.copy(showAudioDrawer = !panels.showAudioDrawer, showIptvDrawer = false) },
                    onOpenAudioTracks = { panels = panels.copy(showAudioTrackDialog = true) },
                    onOpenSubtitles = { panels = panels.copy(showSubtitleDialog = true) },
                    onOpenSpeed = { panels = panels.copy(showSpeedDialog = true) },
                    onLockControls = { panels = panels.copy(controlsLocked = true, showAudioDrawer = false, showIptvDrawer = false) },
                    isLandscapeLocked = isLandscapeLocked,
                    onToggleRotate = {
                        isLandscapeLocked = !isLandscapeLocked
                        (context as? Activity)?.requestedOrientation = if (isLandscapeLocked) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                    },
                    showQuickActions = showQuickActions,
                    onToggleQuickActions = { showQuickActions = !showQuickActions },
                    repeatMode = repeatMode,
                    onCycleRepeat = {
                        repeatMode = repeatMode.next()
                        exoPlayer.repeatMode = repeatMode.exoRepeatMode
                        gestureHudText = repeatMode.label
                    },
                    abRepeatActive = abRepeatStartMs != null,
                    speed = speed,
                    bgAudioActive = bgAudioActive,
                    onToggleBgAudio = {
                        bgAudioActive = !bgAudioActive
                        gestureHudText = if (bgAudioActive) "BG Audio ON" else "BG Audio OFF"
                    },
                    nightModeActive = nightModeActive,
                    onToggleNight = {
                        nightModeActive = !nightModeActive
                        pushStudioDsp(studioState.copy(dspEnabled = true))
                    },
                    muted = muted,
                    onToggleMute = {
                        muted = !muted
                        exoPlayer.volume = if (muted) 0f else 1f
                    },
                    sleepActive = sleepMinutes > 0,
                    onCycleSleep = {
                        sleepMinutes = when (sleepMinutes) {
                            0 -> 15
                            15 -> 30
                            30 -> 60
                            else -> 0
                        }
                        gestureHudText = if (sleepMinutes > 0) "Sleep ${sleepMinutes}m" else "Sleep OFF"
                    },
                    onSnap = {
                        gestureHudText = if (textureViewRef?.bitmap != null) "Frame captured" else "Snap unavailable"
                    },
                    onToggleAbRepeat = {
                        when {
                            abRepeatStartMs == null -> abRepeatStartMs = positionMs
                            abRepeatEndMs == null -> abRepeatEndMs = positionMs.coerceAtLeast((abRepeatStartMs ?: 0L) + 1000L)
                            else -> {
                                abRepeatStartMs = null
                                abRepeatEndMs = null
                            }
                        }
                    },
                    onOpenExternalPlayer = {
                        videoUri?.let { u ->
                            HorusExternalPlayerLauncher.launchExternalPlayer(context, u).onFailure { errorMsg = it.message }
                        }
                    },
                )
                if (videoUri != null) {
                    VideoDecoderTruthBadge(
                        config = resolvedConfig,
                        modifier = Modifier.padding(
                            horizontal = HorusDesignTokens.SpaceMd,
                            vertical = HorusDesignTokens.SpaceXs,
                        ),
                    )
                }
            }
            VideoBottomTransportBar(
                context = context,
                hasVideo = videoUri != null,
                isPlaying = isPlaying,
                activeSubtitle = null,
                displayPositionMs = if (isSeekingPreview) seekPreviewMs else positionMs,
                durationMs = durationMs,
                aspectMode = aspectMode,
                onTogglePlayPause = { if (isPlaying) exoPlayer.pause() else exoPlayer.play() },
                onSeekPreview = {
                    isSeekingPreview = true
                    seekPreviewMs = it
                },
                onSeekCommit = {
                    positionMs = seekPreviewMs
                    exoPlayer.seekTo(seekPreviewMs)
                    isSeekingPreview = false
                },
                onCycleAspect = {
                    aspectMode = aspectMode.next()
                    gestureHudText = aspectMode.label
                    scope.launch {
                        delay(900)
                        gestureHudText = null
                    }
                },
                onLockControls = { panels = panels.copy(controlsLocked = true, showAudioDrawer = false, showIptvDrawer = false) },
                onPrevTrack = { HorusSurfaceRebindPolicy.skipPrevious(exoPlayer, repeatMode) },
                onNextTrack = { HorusSurfaceRebindPolicy.skipNext(exoPlayer, repeatMode, durationMs) },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        verticalGestureSide?.let { side ->
            VideoVerticalGestureIndicator(
                side = side,
                fraction = verticalGestureFraction,
                modifier = Modifier.align(if (side == "BRIGHT") Alignment.CenterStart else Alignment.CenterEnd),
            )
        }

        activeSub?.let {
            VideoSubtitleOverlay(
                text = it,
                fontSizeSp = subtitleFontSizeSp,
                bgAlpha = subtitleBgAlpha,
                bottomOffsetDp = subtitleBottomOffsetDp,
                controlsLocked = panels.controlsLocked,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        gestureHudText?.let {
            VideoGestureHud(it, Modifier.align(Alignment.Center))
        }

        errorMsg?.let { err ->
            VideoErrorBanner(
                errorMessage = err,
                showTrySoftwareDecoder = decoderPref != VideoDecoderPreference.SW,
                onTrySoftwareDecoder = {
                    decoderPrefManuallyChanged = true
                    videoPolicyOverride = null
                    audioPolicyOverride = null
                    fallbackStateMachine.beginManualModeSwitch(
                        VideoDecoderPolicy.PREFER_SOFTWARE,
                        AudioDecoderPolicy.PREFER_SOFTWARE,
                    )
                    decoderPref = VideoDecoderPreference.SW
                    errorMsg = null
                },
                onRetry = {
                    videoUri?.let { u ->
                        errorMsg = null
                        val q = HorusSurfaceRebindPolicy.resolveVideoQueue(u, videoQueue)
                        HorusExternalPlayerLauncher.preparePlaybackSafely(
                            exoPlayer = exoPlayer,
                            videoUri = u,
                            savedPosMs = positionMs,
                            speed = speed,
                            repeatMode = repeatMode.exoRepeatMode,
                            queueUris = q,
                        ) { errorMsg = it }
                    }
                },
                onOpenExternalPlayer = {
                    videoUri?.let { u ->
                        HorusExternalPlayerLauncher.launchExternalPlayer(context, u).onFailure { errorMsg = it.message }
                    }
                },
                onDismiss = { errorMsg = null },
                modifier = Modifier.align(Alignment.Center),
            )
        }

        HorusVideoOverlayDrawersAndDialogs(
            panels = panels,
            iptvState = iptvState,
            activeAudioSessionId = activeAudioSessionId,
            studioState = studioState,
            exoPlayer = exoPlayer,
            audioTracks = audioTracks,
            textTracks = textTracks,
            speed = speed,
            subtitleDelayMs = subtitleDelayMs,
            subtitleFontSizeSp = subtitleFontSizeSp,
            subtitleBgAlpha = subtitleBgAlpha,
            subtitleBottomOffsetDp = subtitleBottomOffsetDp,
            btAvSyncMs = btAvSyncMs,
            onPushStudioDsp = ::pushStudioDsp,
            onSelectStreamUri = onSelectStreamUri,
            onPickSubtitle = onPickSubtitle,
            onUpdateSubtitleDelayMs = { subtitleDelayMs = it },
            onUpdateSubtitleFontSizeSp = { subtitleFontSizeSp = it },
            onUpdateSubtitleBgAlpha = { subtitleBgAlpha = it },
            onUpdateSubtitleBottomOffsetDp = { subtitleBottomOffsetDp = it },
            onUpdateBtAvSyncMs = { btAvSyncMs = it },
            onUpdateSpeed = { speed = it },
            onUpdatePanels = { panels = it },
        )
    }
}

@OptIn(UnstableApi::class)
private fun buildTypedDecoderFailureEvent(
    error: PlaybackException,
    mediaItemId: String,
    activeGeneration: Long,
): DecoderFailureEvent {
    var mimeType: String? = null
    var decoderName: String? = null
    var isSurfaceFailure = false
    var isCodecCrash = false
    var isResourceExhausted = false
    var cause: Throwable? = error.cause
    var depth = 0
    while (cause != null && depth < 6) {
        if (cause is MediaCodecRenderer.DecoderInitializationException) {
            mimeType = cause.mimeType ?: mimeType
            decoderName = cause.codecInfo?.name ?: decoderName
        }
        val msg = cause.message?.lowercase().orEmpty()
        if (msg.contains("surface") || msg.contains("egl")) isSurfaceFailure = true
        if (msg.contains("resource") || msg.contains("insufficient")) isResourceExhausted = true
        if (cause is android.media.MediaCodec.CodecException) {
            isCodecCrash = true
            if (cause.isTransient) isResourceExhausted = true
        }
        cause = cause.cause
        depth++
    }
    val trackType = when {
        Media3DecoupledDecoderPolicy.isAudioMime(mimeType) -> C.TRACK_TYPE_AUDIO
        Media3DecoupledDecoderPolicy.isVideoMime(mimeType) -> C.TRACK_TYPE_VIDEO
        error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED -> C.TRACK_TYPE_AUDIO
        else -> C.TRACK_TYPE_VIDEO
    }
    val category = PlaybackErrorClassifier.classify(
        errorCode = error.errorCode,
        trackType = trackType,
        isSurfaceFailure = isSurfaceFailure,
        isCodecCrashCause = isCodecCrash,
        isResourceExhaustedCause = isResourceExhausted,
    )
    return DecoderFailureEvent(
        mediaItemId = mediaItemId,
        trackType = trackType,
        decoderName = decoderName,
        mimeType = mimeType,
        category = category,
        playerGeneration = activeGeneration,
        errorCode = error.errorCode,
    )
}
