package com.horus.audiocompanion.media.video

import android.app.Activity
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.horus.audiocompanion.audio.HorusDspMath
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor
import com.horus.audiocompanion.media.iptv.HorusIptvParser
import com.horus.audiocompanion.media.iptv.HorusIptvRepository
import com.horus.audiocompanion.media.iptv.IptvStreamConnectionState
import com.horus.audiocompanion.media.iptv.StreamFailoverCoordinator
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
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
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val iptvState by HorusIptvRepository.state.collectAsState()

    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var speed by remember { mutableFloatStateOf(1.0f) }
    var decoderPref by remember { mutableStateOf(VideoDecoderPreference.HW) }
    var isLandscapeFullscreen by remember { mutableStateOf(false) }
    VideoImmersiveOrientationEffect(isLandscapeFullscreen)
    var zoomScale by remember { mutableFloatStateOf(1.0f) }
    var subtitleDelayMs by remember { mutableLongStateOf(0L) }
    var btAvSyncMs by remember { mutableLongStateOf(0L) }
    var aspectMode by remember { mutableStateOf(VideoAspectMode.FIT) }
    var activeAudioSessionId by remember { mutableIntStateOf(0) }
    var panels by remember { mutableStateOf(VideoOverlayPanelFlags()) }
    var studioState by remember { mutableStateOf(VideoStudioDspState(dspEnabled = !horusAudioProcessor.fullDryBypass)) }
    var audioTracks by remember { mutableStateOf<List<MediaTrackOption>>(emptyList()) }
    var textTracks by remember { mutableStateOf<List<MediaTrackOption>>(emptyList()) }

    val initialBrightness = remember(context) { (context as? Activity)?.window?.attributes?.screenBrightness ?: -1.0f }
    var brightness by remember { mutableFloatStateOf(initialBrightness) }
    var isSeekingPreview by remember { mutableStateOf(false) }
    var seekPreviewMs by remember { mutableLongStateOf(0L) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var viewportSize by remember { mutableStateOf(IntSize(1080, 720)) }

    val supportedDecoders = remember { DeviceCodecInspector.listSupportedVideoDecoders() }
    val resumePositions = remember { mutableMapOf<String, Long>() }
    val failoverCoordinator = remember(videoUri, iptvState.backupStreamUrl) {
        StreamFailoverCoordinator(videoUri?.toString().orEmpty(), listOfNotNull(iptvState.backupStreamUrl))
    }

    fun pushStudioDsp(next: VideoStudioDspState) {
        val safeGain = HorusDspMath.clampDigitalGainDb(next.boostDb)
        val (_, preamp) = HorusDspMath.computeSafePreampDb(next.eqBandsDb, safeGain)
        studioState = next.copy(boostDb = safeGain, livePreampDb = preamp)
        horusAudioProcessor.updateDsp(next.eqBandsDb, preamp, safeGain, !next.dspEnabled, !next.dspEnabled, true)
    }

    fun applyBrightness(norm: Float) {
        brightness = norm
        val act = context as? Activity ?: return
        val lp = act.window.attributes
        lp.screenBrightness = norm
        act.window.attributes = lp
    }

    val exoPlayer = remember(context, horusAudioProcessor, iptvState.customUserAgent, decoderPref) {
        HorusVideoExoPlayerFactory.build(context, horusAudioProcessor, iptvState.customUserAgent, decoderPref)
    }

    DisposableEffect(exoPlayer) {
        val listener = HorusVideoExoPlayerFactory.createListener(
            exoPlayer = exoPlayer,
            videoUri = { videoUri },
            isIptvActive = { iptvState.activeChannel != null },
            failoverCoordinator = failoverCoordinator,
            scope = scope,
            onPlayingChanged = { isPlaying = it },
            onAudioSessionBound = { sid -> activeAudioSessionId = sid; onAudioSessionBound(sid) },
            onTracksUpdated = { a, t -> audioTracks = a; textTracks = t },
            onDurationReady = { durationMs = it },
            onErrorNotice = { errorMsg = it },
        )
        exoPlayer.addListener(listener)
        if (exoPlayer.audioSessionId > 0) {
            activeAudioSessionId = exoPlayer.audioSessionId
            onAudioSessionBound(exoPlayer.audioSessionId)
        }
        onDispose {
            videoUri?.toString()?.let { resumePositions[it] = exoPlayer.currentPosition.coerceAtLeast(0L) }
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            val act = context as? Activity
            if (act != null && !act.isDestroyed && !act.isFinishing) {
                val lp = act.window.attributes
                lp.screenBrightness = initialBrightness
                act.window.attributes = lp
            }
        }
    }

    LaunchedEffect(videoUri) {
        if (videoUri != null) {
            errorMsg = null
            HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.CONNECTING, null)
            exoPlayer.setMediaItem(MediaItem.fromUri(videoUri))
            exoPlayer.prepare()
            val savedPos = resumePositions[videoUri.toString()] ?: 0L
            if (savedPos > 1000L) exoPlayer.seekTo(savedPos)
            exoPlayer.playWhenReady = true
        } else {
            exoPlayer.stop()
            isPlaying = false
        }
    }

    LaunchedEffect(isPlaying, exoPlayer) {
        while (isPlaying) {
            if (!isSeekingPreview) {
                positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                durationMs = exoPlayer.duration.coerceAtLeast(0L)
                videoUri?.toString()?.let { resumePositions[it] = positionMs }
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
            val videoModifier = if (aspectMode == VideoAspectMode.RATIO_16_9) {
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).align(Alignment.Center)
            } else {
                Modifier.fillMaxSize()
            }
            AndroidView(
                factory = { ctx -> PlayerView(ctx).apply { player = exoPlayer; useController = false; resizeMode = media3ResizeMode } },
                update = { view -> view.resizeMode = media3ResizeMode },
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
                        onPositionPreview = { pos, active -> isSeekingPreview = active; seekPreviewMs = pos; positionMs = pos },
                        onCommitSeek = { pos -> exoPlayer.seekTo(pos); positionMs = pos },
                        onBrightnessChange = ::applyBrightness,
                        onVolumeChange = onSystemVolumeChange,
                        onHudText = { gestureHudText = it },
                    ),
            )
        } else {
            VideoEmptyLaunchView(supportedDecoders, onPickVideo, { panels = panels.copy(showIptvDrawer = true) }, Modifier.align(Alignment.Center))
        }

        if (panels.controlsLocked) {
            VideoUnlockPill({ panels = panels.copy(controlsLocked = false) }, Modifier.align(Alignment.TopStart))
        } else {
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
                    decoderPref = when (decoderPref) {
                        VideoDecoderPreference.HW -> VideoDecoderPreference.HW_PLUS
                        VideoDecoderPreference.HW_PLUS -> VideoDecoderPreference.SW
                        VideoDecoderPreference.SW -> VideoDecoderPreference.HW
                    }
                },
                onToggleIptvDrawer = { panels = panels.copy(showIptvDrawer = !panels.showIptvDrawer, showAudioDrawer = false) },
                onToggleAudioDrawer = { panels = panels.copy(showAudioDrawer = !panels.showAudioDrawer, showIptvDrawer = false) },
                onOpenAudioTracks = { panels = panels.copy(showAudioTrackDialog = true) },
                onOpenSubtitles = { panels = panels.copy(showSubtitleDialog = true) },
                onOpenSpeed = { panels = panels.copy(showSpeedDialog = true) },
                onLockControls = { panels = panels.copy(controlsLocked = true, showAudioDrawer = false, showIptvDrawer = false) },
                modifier = Modifier.align(Alignment.TopCenter),
            )
            VideoBottomTransportBar(
                hasVideo = videoUri != null, isPlaying = isPlaying, activeSubtitle = activeSub,
                displayPositionMs = if (isSeekingPreview) seekPreviewMs else positionMs, durationMs = durationMs,
                aspectMode = aspectMode, isLandscapeFullscreen = isLandscapeFullscreen,
                onTogglePlayPause = { if (isPlaying) exoPlayer.pause() else exoPlayer.play() },
                onSeekPreview = { isSeekingPreview = true; seekPreviewMs = it },
                onSeekCommit = { positionMs = seekPreviewMs; exoPlayer.seekTo(seekPreviewMs); isSeekingPreview = false },
                onCycleAspect = { aspectMode = aspectMode.next(); gestureHudText = aspectMode.label; scope.launch { delay(900); gestureHudText = null } },
                onToggleLandscape = { isLandscapeFullscreen = !isLandscapeFullscreen },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        gestureHudText?.let { VideoGestureHud(it, Modifier.align(Alignment.Center)) }
        errorMsg?.let { err ->
            VideoErrorBanner(
                errorMessage = err,
                showTrySoftwareDecoder = decoderPref != VideoDecoderPreference.SW,
                onTrySoftwareDecoder = {
                    decoderPref = VideoDecoderPreference.SW
                    errorMsg = null
                },
                onDismiss = { errorMsg = null },
                modifier = Modifier.align(Alignment.Center),
            )
        }
        if (panels.showIptvDrawer && !panels.controlsLocked) {
            IptvOverlayDrawer(
                modifier = Modifier.align(Alignment.CenterStart).fillMaxHeight().widthIn(min = 280.dp, max = 360.dp).statusBarsPadding().navigationBarsPadding(),
                channels = iptvState.enrichedChannels, categories = iptvState.categories, activeChannelId = iptvState.activeChannelId,
                connectionLabel = iptvState.reconnectNotice ?: iptvState.connectionState.name,
                epgLookup = { tvgId -> HorusIptvParser.findCurrentAndNextProgram(iptvState.epgPrograms, tvgId, System.currentTimeMillis() / 1000L).current?.title },
                onToggleFavorite = HorusIptvRepository::toggleFavorite,
                onSelectChannel = { ch -> HorusIptvRepository.selectActiveChannel(ch); onSelectStreamUri(Uri.parse(ch.streamUrl)); panels = panels.copy(showIptvDrawer = false) },
                onClose = { panels = panels.copy(showIptvDrawer = false) },
            )
        }
        if (panels.showAudioDrawer && !panels.controlsLocked) {
            HorusAudioStudioOverlayDrawer(
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().widthIn(min = 280.dp, max = 360.dp).statusBarsPadding().navigationBarsPadding(),
                audioSessionId = activeAudioSessionId, studioState = studioState,
                onToggleDsp = { pushStudioDsp(studioState.copy(dspEnabled = it)) },
                onBoostChange = { pushStudioDsp(studioState.copy(boostDb = it)) },
                onSelectPreset = { p -> pushStudioDsp(studioState.copy(selectedPreset = p, eqBandsDb = p.bandsDb.copyOf())) },
                onUpdateBand = { idx, v -> val next = studioState.eqBandsDb.copyOf(); if (idx in next.indices) { next[idx] = v.coerceIn(-12f, 12f); pushStudioDsp(studioState.copy(eqBandsDb = next)) } },
                onResetEq = { pushStudioDsp(studioState.copy(selectedPreset = null, eqBandsDb = FloatArray(HorusDspMath.BAND_FREQUENCIES_HZ.size) { 0f })) },
                onClose = { panels = panels.copy(showAudioDrawer = false) },
            )
        }
        if (panels.showSubtitleDialog) {
            VideoSubtitleDialog(textTracks, subtitleDelayMs, onPickSubtitle, { tr ->
                exoPlayer.currentTracks.groups.getOrNull(tr.groupIndex)?.let { g ->
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, tr.trackIndex)).build()
                }
            }, { subtitleDelayMs = it }, { panels = panels.copy(showSubtitleDialog = false) })
        }
        if (panels.showAudioTrackDialog) {
            VideoAudioTrackDialog(audioTracks, activeAudioSessionId, btAvSyncMs, { btAvSyncMs = it }, { tr ->
                exoPlayer.currentTracks.groups.getOrNull(tr.groupIndex)?.let { g ->
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, tr.trackIndex)).build()
                }
            }, { panels = panels.copy(showAudioTrackDialog = false) })
        }
        if (panels.showSpeedDialog) {
            VideoSpeedDialog(speed, { sp -> speed = sp; exoPlayer.playbackParameters = PlaybackParameters(sp, 1.0f) }, { panels = panels.copy(showSpeedDialog = false) })
        }
    }
}
