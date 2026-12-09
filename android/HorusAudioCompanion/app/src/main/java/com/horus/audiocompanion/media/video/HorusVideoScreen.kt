package com.horus.audiocompanion.media.video

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Rational
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import com.horus.audiocompanion.ui.components.HorusSwitch
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.HorusDspMath
import com.horus.audiocompanion.audio.HorusDspPreset
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor
import com.horus.audiocompanion.media.iptv.FailoverAction
import com.horus.audiocompanion.media.iptv.HorusIptvChannel
import com.horus.audiocompanion.media.iptv.HorusIptvParser
import com.horus.audiocompanion.media.iptv.HorusIptvRepository
import com.horus.audiocompanion.media.iptv.IptvPlaybackPolicy
import com.horus.audiocompanion.media.iptv.IptvStreamConnectionState
import com.horus.audiocompanion.media.iptv.StreamFailoverCoordinator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val HorusGold = Color(0xFFE0B94A)
private val HorusCyan = Color(0xFF5CD6E6)
private val DrawerBackdrop = Color(0xEC171A23)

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
    var controlsLocked by remember { mutableStateOf(false) }
    var zoomScale by remember { mutableFloatStateOf(1.0f) }
    var subtitleDelayMs by remember { mutableLongStateOf(0L) }
    var aspectMode by remember { mutableStateOf(VideoAspectMode.FIT) }
    var activeAudioSessionId by remember { mutableIntStateOf(0) }

    // HORUS Audio Studio Quick Drawer state bound to active ExoPlayer audioSessionId + Media3 processor
    var showAudioDrawer by remember { mutableStateOf(false) }
    var showIptvDrawer by remember { mutableStateOf(false) }
    var showSubtitleDialog by remember { mutableStateOf(false) }
    var showAudioTrackDialog by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }

    var dspEnabled by remember { mutableStateOf(!horusAudioProcessor.fullDryBypass) }
    var boostDb by remember { mutableFloatStateOf(0.0f) }
    var selectedPreset by remember { mutableStateOf<HorusDspPreset?>(null) }
    var eqBandsDb by remember { mutableStateOf(FloatArray(HorusDspMath.BAND_FREQUENCIES_HZ.size) { 0f }) }
    var liveOutputPeakDbfs by remember { mutableFloatStateOf(-120f) }
    var liveGainReductionDb by remember { mutableFloatStateOf(0f) }
    var livePreampDb by remember { mutableFloatStateOf(0f) }

    // Track lists extracted from Media3 Tracks
    var audioTracks by remember { mutableStateOf<List<MediaTrackOption>>(emptyList()) }
    var textTracks by remember { mutableStateOf<List<MediaTrackOption>>(emptyList()) }

    val initialWindowBrightness = remember(context) {
        (context as? Activity)?.window?.attributes?.screenBrightness ?: -1.0f
    }
    var brightness by remember { mutableFloatStateOf(initialWindowBrightness) }
    var isSeekingPreview by remember { mutableStateOf(false) }
    var seekPreviewMs by remember { mutableLongStateOf(0L) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var viewportSize by remember { mutableStateOf(IntSize(1080, 720)) }

    val supportedDecoders = remember { DeviceCodecInspector.listSupportedVideoDecoders() }
    val resumePositions = remember { mutableMapOf<String, Long>() }
    val failoverCoordinator = remember(videoUri, iptvState.backupStreamUrl) {
        val primary = videoUri?.toString().orEmpty()
        val backups = listOfNotNull(iptvState.backupStreamUrl)
        StreamFailoverCoordinator(primaryUrl = primary, backupUrls = backups)
    }

    fun pushStudioDsp(bands: FloatArray = eqBandsDb, gainDb: Float = boostDb, enabled: Boolean = dspEnabled) {
        val safeGain = HorusDspMath.clampDigitalGainDb(gainDb)
        val (_, preamp) = HorusDspMath.computeSafePreampDb(bands, safeGain)
        livePreampDb = preamp
        horusAudioProcessor.updateDsp(
            bandsDb = bands,
            preampDb = preamp,
            digitalGainDb = safeGain,
            eqBypass = !enabled,
            fullDryBypass = !enabled,
            safetyLimiterEnabled = true,
        )
    }

    val exoPlayer = remember(context, horusAudioProcessor, iptvState.customUserAgent) {
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                ctx: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(ctx)
                .setAudioProcessors(arrayOf(horusAudioProcessor))
                .setEnableFloatOutput(enableFloatOutput)
                .build()
        }.setEnableDecoderFallback(true)

        val httpFactory = IptvPlaybackPolicy.createHttpDataSourceFactory(iptvState.customUserAgent)
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(IptvPlaybackPolicy.createLiveLoadControl())
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    fun refreshTracksFromPlayer(tracks: Tracks) {
        val audioList = mutableListOf<MediaTrackOption>()
        val subList = mutableListOf<MediaTrackOption>()
        tracks.groups.forEachIndexed { gIdx, group ->
            when (group.type) {
                C.TRACK_TYPE_AUDIO -> {
                    for (tIdx in 0 until group.length) {
                        val fmt = group.getTrackFormat(tIdx)
                        val label = fmt.label ?: fmt.language?.uppercase() ?: "Audio Track ${audioList.size + 1}"
                        audioList += MediaTrackOption(gIdx, tIdx, label, fmt.language, group.isTrackSelected(tIdx))
                    }
                }

                C.TRACK_TYPE_TEXT -> {
                    for (tIdx in 0 until group.length) {
                        val fmt = group.getTrackFormat(tIdx)
                        val label = fmt.label ?: fmt.language?.uppercase() ?: "Subtitle ${subList.size + 1}"
                        subList += MediaTrackOption(gIdx, tIdx, label, fmt.language, group.isTrackSelected(tIdx))
                    }
                }
            }
        }
        audioTracks = audioList
        textTracks = subList
    }

    fun applyBrightness(norm: Float) {
        brightness = norm
        val act = context as? Activity ?: return
        val lp = act.window.attributes
        lp.screenBrightness = norm
        act.window.attributes = lp
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (playing) {
                    failoverCoordinator.onConnected()
                    HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.PLAYING, null)
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                activeAudioSessionId = audioSessionId
                if (audioSessionId > 0) {
                    onAudioSessionBound(audioSessionId)
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                refreshTracksFromPlayer(tracks)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                    if (exoPlayer.audioSessionId > 0) {
                        activeAudioSessionId = exoPlayer.audioSessionId
                        onAudioSessionBound(exoPlayer.audioSessionId)
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                isPlaying = false
                val isIptvStream = iptvState.activeChannel != null
                if (isIptvStream) {
                    when (val action = failoverCoordinator.onStreamError(error.errorCodeName)) {
                        is FailoverAction.RetryCurrent -> {
                            val notice = "Reconnecting (${action.attempt}/${action.maxAttempts}) in ${action.delayMs / 1000}s..."
                            HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.RECONNECTING, notice)
                            errorMsg = notice
                            scope.launch {
                                delay(action.delayMs)
                                if (videoUri != null) {
                                    exoPlayer.prepare()
                                    exoPlayer.playWhenReady = true
                                }
                            }
                        }
                        is FailoverAction.SwitchToBackup -> {
                            val notice = "Primary stream failed — switching to backup endpoint..."
                            HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.RECONNECTING, notice)
                            errorMsg = notice
                            exoPlayer.setMediaItem(MediaItem.fromUri(Uri.parse(action.backupUrl)))
                            exoPlayer.prepare()
                            exoPlayer.playWhenReady = true
                        }
                        is FailoverAction.Exhausted -> {
                            val failText = "Stream failed (${error.errorCodeName}): ${action.reason}"
                            HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.FAILED, failText)
                            errorMsg = failText
                        }
                    }
                } else {
                    errorMsg = "Media3 playback error (${error.errorCodeName}): ${error.localizedMessage ?: "Unsupported format"}"
                }
            }
        }
        exoPlayer.addListener(listener)
        if (exoPlayer.audioSessionId > 0) {
            activeAudioSessionId = exoPlayer.audioSessionId
            onAudioSessionBound(exoPlayer.audioSessionId)
        }
        onDispose {
            videoUri?.toString()?.let { key ->
                resumePositions[key] = exoPlayer.currentPosition.coerceAtLeast(0L)
            }
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            val act = context as? Activity
            if (act != null && !act.isDestroyed && !act.isFinishing) {
                val lp = act.window.attributes
                lp.screenBrightness = initialWindowBrightness
                act.window.attributes = lp
            }
        }
    }

    LaunchedEffect(videoUri) {
        if (videoUri != null) {
            errorMsg = null
            HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.CONNECTING, null)
            exoPlayer.setMediaItem(MediaItem.fromUri(videoUri))
            val savedPos = resumePositions[videoUri.toString()] ?: 0L
            exoPlayer.prepare()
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
            liveOutputPeakDbfs = snap.outputPeakDbfs
            liveGainReductionDb = snap.gainReductionDb
            delay(250)
        }
    }

    val activeSub = remember(subtitleCues, positionMs, subtitleDelayMs) {
        SrtVttSubtitleParser.findActiveCue(subtitleCues, positionMs, subtitleDelayMs)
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
            .background(Color.Black)
            .onSizeChanged { viewportSize = it },
    ) {
        if (videoUri != null) {
            val videoModifier = if (aspectMode == VideoAspectMode.RATIO_16_9) {
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .align(Alignment.Center)
            } else {
                Modifier.fillMaxSize()
            }

            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = false
                        resizeMode = media3ResizeMode
                    }
                },
                update = { view ->
                    view.resizeMode = media3ResizeMode
                },
                modifier = videoModifier
                    .graphicsLayer(scaleX = zoomScale, scaleY = zoomScale)
                    .pointerInput(controlsLocked) {
                        if (!controlsLocked) {
                            detectTransformGestures { _, _, zoom, _ ->
                                zoomScale = (zoomScale * zoom).coerceIn(1.0f, 3.0f)
                            }
                        }
                    }
                    .pointerInput(durationMs, viewportSize, controlsLocked, speed) {
                        if (!controlsLocked) {
                            detectTapGestures(
                                onDoubleTap = { offset ->
                                    val delta = if (offset.x < viewportSize.width / 2f) -10_000L else 10_000L
                                    val start = exoPlayer.currentPosition.coerceAtLeast(0L)
                                    val target = (start + delta).coerceIn(0L, durationMs.coerceAtLeast(0L))
                                    exoPlayer.seekTo(target)
                                    positionMs = target
                                    gestureHudText = if (delta < 0) "-10s  (${MxGestureMath.formatDurationMs(target)})" else "+10s  (${MxGestureMath.formatDurationMs(target)})"
                                    scope.launch {
                                        delay(900)
                                        gestureHudText = null
                                    }
                                },
                                onLongPress = {
                                    exoPlayer.playbackParameters = PlaybackParameters(2.0f, 1.0f)
                                    gestureHudText = "2.0x Speed"
                                },
                                onPress = {
                                    tryAwaitRelease()
                                    exoPlayer.playbackParameters = PlaybackParameters(speed, 1.0f)
                                    if (gestureHudText == "2.0x Speed") gestureHudText = null
                                },
                            )
                        }
                    }
                    .pointerInput(durationMs, viewportSize, systemVolumePercent, brightness, controlsLocked, boostDb) {
                        if (!controlsLocked) {
                            var startPos = 0L
                            var startVol = systemVolumePercent
                            var startBright = brightness
                            var totalX = 0f
                            var totalY = 0f
                            var isHorizontal = false
                            var isLeftSide = true
                            detectDragGestures(
                                onDragStart = { startOffset ->
                                    startPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                                    startVol = systemVolumePercent
                                    startBright = brightness
                                    totalX = 0f
                                    totalY = 0f
                                    isHorizontal = false
                                    isLeftSide = startOffset.x < viewportSize.width / 2f
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    totalX += dragAmount.x
                                    totalY += dragAmount.y
                                    if (kotlin.math.abs(totalX) > kotlin.math.abs(totalY) * 1.2f) {
                                        isHorizontal = true
                                    }
                                    if (isHorizontal) {
                                        val target = MxGestureMath.computeSeekPositionMs(
                                            startPos,
                                            totalX,
                                            viewportSize.width.toFloat(),
                                            durationMs,
                                        )
                                        isSeekingPreview = true
                                        seekPreviewMs = target
                                        positionMs = target
                                        gestureHudText = MxGestureMath.formatSeekHud(startPos, target)
                                    } else if (isLeftSide) {
                                        val nextB = MxGestureMath.computeBrightnessNormalized(
                                            startBright,
                                            totalY,
                                            viewportSize.height.toFloat(),
                                        )
                                        applyBrightness(nextB)
                                        gestureHudText = "Brightness: ${(nextB * 100).toInt()}%"
                                    } else {
                                        val nextVol = MxGestureMath.computeVolumePercent(
                                            startVol,
                                            totalY,
                                            viewportSize.height.toFloat(),
                                        )
                                        onSystemVolumeChange(nextVol)
                                        val boostTag = if (boostDb > 0f && dspEnabled) " | MaxBoost +${"%.1f".format(boostDb)} dB" else ""
                                        gestureHudText = "Volume: $nextVol%$boostTag"
                                    }
                                },
                                onDragEnd = {
                                    if (isSeekingPreview) {
                                        exoPlayer.seekTo(seekPreviewMs)
                                        isSeekingPreview = false
                                    }
                                    gestureHudText = null
                                },
                            )
                        }
                    },
            )
        } else {
            Column(
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("HORUS Unified MX Video & IPTV Player", color = Color.White, style = MaterialTheme.typography.titleLarge)
                Text(
                    "Path A HORUS DSP + 10-Band EQ + -1.0 dBTP Limiter active",
                    color = HorusGold,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "HW Codecs (${supportedDecoders.size}): ${supportedDecoders.take(4).joinToString()}",
                    color = Color.LightGray,
                    style = MaterialTheme.typography.labelSmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onPickVideo) {
                        Icon(Icons.Default.VideoFile, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Open Video")
                    }
                    OutlinedButton(onClick = { showIptvDrawer = true }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_player_iptv_list),
                            contentDescription = null,
                            tint = HorusGold,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("IPTV Channels", color = Color.White)
                    }
                }
            }
        }

        // Floating unlock button ONLY when controls are locked
        if (controlsLocked) {
            FilledIconButton(
                onClick = { controlsLocked = false },
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xBB171A23)),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(16.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_player_unlock),
                    contentDescription = "Unlock Controls",
                    tint = HorusGold,
                )
            }
        } else {
            // Top MX-style control bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .background(Color(0x66000000))
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                    Column {
                        Text(
                            text = iptvState.activeChannel?.name ?: (videoUri?.lastPathSegment ?: "HORUS Player"),
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                        )
                        if (iptvState.activeChannel != null) {
                            Text(
                                text = iptvState.reconnectNotice ?: iptvState.connectionState.name,
                                color = if (iptvState.connectionState == IptvStreamConnectionState.PLAYING) HorusCyan else HorusGold,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = {
                            decoderPref = when (decoderPref) {
                                VideoDecoderPreference.HW -> VideoDecoderPreference.HW_PLUS
                                VideoDecoderPreference.HW_PLUS -> VideoDecoderPreference.SW
                                VideoDecoderPreference.SW -> VideoDecoderPreference.HW
                            }
                        },
                    ) {
                        Text(decoderPref.name, color = HorusGold, style = MaterialTheme.typography.labelMedium)
                    }
                    IconButton(onClick = { showIptvDrawer = !showIptvDrawer; showAudioDrawer = false }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_player_iptv_list),
                            contentDescription = "IPTV Channels",
                            tint = if (showIptvDrawer) HorusGold else Color.White,
                        )
                    }
                    IconButton(onClick = { showAudioDrawer = !showAudioDrawer; showIptvDrawer = false }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_player_horus_boost),
                            contentDescription = "HORUS Audio Studio",
                            tint = if (showAudioDrawer || (dspEnabled && boostDb > 0f)) HorusGold else Color.White,
                        )
                    }
                    IconButton(onClick = { showAudioTrackDialog = true }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_player_audio_track),
                            contentDescription = "Audio Track",
                            tint = Color.White,
                        )
                    }
                    IconButton(onClick = { showSubtitleDialog = true }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_player_subtitles),
                            contentDescription = "Subtitles & Sync",
                            tint = if (subtitleCues.isNotEmpty() || textTracks.any { it.selected }) HorusCyan else Color.White,
                        )
                    }
                    IconButton(onClick = { showSpeedDialog = true }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_player_speed),
                            contentDescription = "Playback Speed",
                            tint = if (speed != 1.0f) HorusGold else Color.White,
                        )
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
                    ) {
                        IconButton(
                            onClick = {
                                val act = context as? Activity ?: return@IconButton
                                runCatching {
                                    act.enterPictureInPictureMode(
                                        PictureInPictureParams.Builder()
                                            .setAspectRatio(Rational(16, 9))
                                            .build(),
                                    )
                                }
                            },
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_player_pip),
                                contentDescription = "Picture in Picture",
                                tint = Color.White,
                            )
                        }
                    }
                    IconButton(onClick = { controlsLocked = true; showAudioDrawer = false; showIptvDrawer = false }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_player_lock),
                            contentDescription = "Lock Screen",
                            tint = Color.White,
                        )
                    }
                }
            }
        }

        // Gesture Center HUD
        gestureHudText?.let { hud ->
            Surface(
                color = Color(0xCC0F1117),
                modifier = Modifier.align(Alignment.Center),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(
                    hud,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }

        // Error / Reconnect Banner
        errorMsg?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.align(Alignment.Center).padding(20.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(err, modifier = Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }

        // Bottom Transport Bar (when unlocked)
        if (!controlsLocked) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .background(Color(0x66000000))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .align(Alignment.BottomCenter),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                activeSub?.let { sub ->
                    Surface(color = Color(0xCC000000), shape = RoundedCornerShape(8.dp)) {
                        Text(sub, color = Color.White, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                }
                if (videoUri != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        IconButton(
                            onClick = { if (isPlaying) exoPlayer.pause() else exoPlayer.play() },
                        ) {
                            Icon(
                                painter = painterResource(if (isPlaying) R.drawable.ic_player_pause else R.drawable.ic_player_play),
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = Color.White,
                            )
                        }
                        Text(
                            MxGestureMath.formatDurationMs(if (isSeekingPreview) seekPreviewMs else positionMs),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Slider(
                            value = (if (isSeekingPreview) seekPreviewMs else positionMs)
                                .coerceIn(0L, durationMs.coerceAtLeast(1L)).toFloat(),
                            onValueChange = { target ->
                                isSeekingPreview = true
                                seekPreviewMs = target.toLong()
                            },
                            onValueChangeFinished = {
                                positionMs = seekPreviewMs
                                exoPlayer.seekTo(seekPreviewMs)
                                isSeekingPreview = false
                            },
                            valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(),
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            MxGestureMath.formatDurationMs(durationMs),
                            color = Color.LightGray,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        IconButton(
                            onClick = {
                                aspectMode = aspectMode.next()
                                gestureHudText = "Aspect: ${aspectMode.label}"
                                scope.launch {
                                    delay(900)
                                    gestureHudText = null
                                }
                            },
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_player_aspect),
                                contentDescription = "Cycle Aspect Ratio (${aspectMode.label})",
                                tint = HorusGold,
                            )
                        }
                    }
                }
            }
        }

        // Overlay Drawer 1: IPTV Channel & Group Drawer (Left Side)
        if (showIptvDrawer && !controlsLocked) {
            IptvOverlayDrawer(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .widthIn(min = 280.dp, max = 360.dp)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                channels = iptvState.enrichedChannels,
                categories = iptvState.categories,
                activeChannelId = iptvState.activeChannelId,
                connectionLabel = iptvState.reconnectNotice ?: iptvState.connectionState.name,
                epgLookup = { tvgId ->
                    HorusIptvParser.findCurrentAndNextProgram(
                        iptvState.epgPrograms,
                        tvgId,
                        System.currentTimeMillis() / 1000L,
                    ).current?.title
                },
                onToggleFavorite = HorusIptvRepository::toggleFavorite,
                onSelectChannel = { ch ->
                    HorusIptvRepository.selectActiveChannel(ch)
                    onSelectStreamUri(Uri.parse(ch.streamUrl))
                    showIptvDrawer = false
                },
                onClose = { showIptvDrawer = false },
            )
        }

        // Overlay Drawer 2: HORUS Audio Studio Quick Drawer (Right Side, bound to exoPlayer.audioSessionId)
        if (showAudioDrawer && !controlsLocked) {
            HorusAudioStudioOverlayDrawer(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .widthIn(min = 280.dp, max = 360.dp)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                audioSessionId = activeAudioSessionId,
                dspEnabled = dspEnabled,
                boostDb = boostDb,
                effectivePreampDb = livePreampDb,
                outputPeakDbfs = liveOutputPeakDbfs,
                limiterReductionDb = liveGainReductionDb,
                selectedPreset = selectedPreset,
                eqBandsDb = eqBandsDb,
                onToggleDsp = { enabled ->
                    dspEnabled = enabled
                    pushStudioDsp(enabled = enabled)
                },
                onBoostChange = { nextGain ->
                    boostDb = nextGain
                    pushStudioDsp(gainDb = nextGain)
                },
                onSelectPreset = { preset ->
                    selectedPreset = preset
                    eqBandsDb = preset.bandsDb.copyOf()
                    pushStudioDsp(bands = eqBandsDb)
                },
                onUpdateBand = { idx, value ->
                    val next = eqBandsDb.copyOf()
                    if (idx in next.indices) {
                        next[idx] = value.coerceIn(-12f, 12f)
                        eqBandsDb = next
                        pushStudioDsp(bands = next)
                    }
                },
                onResetEq = {
                    val flat = FloatArray(HorusDspMath.BAND_FREQUENCIES_HZ.size) { 0f }
                    eqBandsDb = flat
                    selectedPreset = null
                    pushStudioDsp(bands = flat)
                },
                onClose = { showAudioDrawer = false },
            )
        }

        // Subtitle & Sync Offset (-10s..+10s) Dialog
        if (showSubtitleDialog) {
            AlertDialog(
                onDismissRequest = { showSubtitleDialog = false },
                title = { Text("Subtitles & Sync Offset") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { showSubtitleDialog = false; onPickSubtitle() }, modifier = Modifier.fillMaxWidth()) {
                            Text("Load External SRT / VTT / ASS")
                        }
                        if (textTracks.isNotEmpty()) {
                            Text("Embedded Subtitle Tracks", style = MaterialTheme.typography.labelMedium)
                            textTracks.forEach { tr ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            val group = exoPlayer.currentTracks.groups.getOrNull(tr.groupIndex) ?: return@clickable
                                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                                .buildUpon()
                                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, tr.trackIndex))
                                                .build()
                                            showSubtitleDialog = false
                                        }
                                        .padding(vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(tr.label)
                                    if (tr.selected) Text("Active", color = HorusCyan)
                                }
                            }
                        }
                        HorizontalDivider()
                        Text(
                            "Subtitle Sync Offset: ${"%+.1f".format(subtitleDelayMs / 1000f)} s (-10s to +10s)",
                            style = MaterialTheme.typography.labelMedium,
                        )
                        Slider(
                            value = subtitleDelayMs.toFloat(),
                            onValueChange = { subtitleDelayMs = MxGestureMath.clampSubtitleOffsetMs(it.toLong()) },
                            valueRange = MxGestureMath.SUBTITLE_OFFSET_MIN_MS.toFloat()..MxGestureMath.SUBTITLE_OFFSET_MAX_MS.toFloat(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { subtitleDelayMs = MxGestureMath.clampSubtitleOffsetMs(subtitleDelayMs - 500L) }) {
                                Text("-0.5s")
                            }
                            OutlinedButton(onClick = { subtitleDelayMs = 0L }) {
                                Text("0.0s")
                            }
                            OutlinedButton(onClick = { subtitleDelayMs = MxGestureMath.clampSubtitleOffsetMs(subtitleDelayMs + 500L) }) {
                                Text("+0.5s")
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showSubtitleDialog = false }) { Text("Done") }
                },
            )
        }

        // Audio Track Selector Dialog
        if (showAudioTrackDialog) {
            AlertDialog(
                onDismissRequest = { showAudioTrackDialog = false },
                title = { Text("Audio Track Selector") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (audioTracks.isEmpty()) {
                            Text("Default audio track active (Session #$activeAudioSessionId).")
                        } else {
                            audioTracks.forEach { tr ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            val group = exoPlayer.currentTracks.groups.getOrNull(tr.groupIndex) ?: return@clickable
                                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                                .buildUpon()
                                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, tr.trackIndex))
                                                .build()
                                            showAudioTrackDialog = false
                                        }
                                        .padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(tr.label)
                                    if (tr.selected) Text("Selected", color = HorusGold)
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showAudioTrackDialog = false }) { Text("Close") }
                },
            )
        }

        // Playback Speed Selector Dialog (0.5x to 2.0x)
        if (showSpeedDialog) {
            AlertDialog(
                onDismissRequest = { showSpeedDialog = false },
                title = { Text("Playback Speed (0.5x – 2.0x)") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MxGestureMath.PLAYBACK_SPEED_OPTIONS.forEach { sp ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        speed = sp
                                        exoPlayer.playbackParameters = PlaybackParameters(sp, 1.0f)
                                        showSpeedDialog = false
                                    }
                                    .padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("${sp}x")
                                if (speed == sp) Text("Active", color = HorusGold)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showSpeedDialog = false }) { Text("Close") }
                },
            )
        }
    }
}

@Composable
private fun IptvOverlayDrawer(
    modifier: Modifier,
    channels: List<HorusIptvChannel>,
    categories: List<String>,
    activeChannelId: String?,
    connectionLabel: String,
    epgLookup: (String?) -> String?,
    onToggleFavorite: (String) -> Unit,
    onSelectChannel: (HorusIptvChannel) -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("All") }
    var favoritesOnly by remember { mutableStateOf(false) }

    val filtered = remember(channels, selectedCategory, query, favoritesOnly) {
        HorusIptvParser.filterChannels(channels, selectedCategory, query, favoritesOnly)
    }

    Surface(
        modifier = modifier,
        color = DrawerBackdrop,
        shape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("IPTV Channels", color = HorusGold, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Status: $connectionLabel", color = HorusCyan, style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close Drawer", tint = Color.White)
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search Arabic / English...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    FilterChip(
                        selected = favoritesOnly,
                        onClick = { favoritesOnly = !favoritesOnly },
                        label = { Text("Favorites") },
                    )
                }
                items(categories) { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat) },
                    )
                }
            }

            if (filtered.isEmpty()) {
                Text(
                    "No loaded channels match. Load a user M3U/M3U8 playlist in the LIVE tab first.",
                    color = Color.LightGray,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(filtered, key = { it.id }) { ch ->
                        val isCurrent = ch.id == activeChannelId
                        val nowPlaying = epgLookup(ch.tvgId)
                        Surface(
                            color = if (isCurrent) Color(0xFF282E42) else Color(0xFF1F2330),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectChannel(ch) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        ch.name,
                                        color = if (isCurrent) HorusGold else Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                    Text(ch.groupTitle, color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                                    if (!nowPlaying.isNullOrBlank()) {
                                        Text("Now: $nowPlaying", color = HorusCyan, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    }
                                }
                                IconButton(onClick = { onToggleFavorite(ch.id) }) {
                                    Icon(
                                        if (ch.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = "Favorite",
                                        tint = if (ch.isFavorite) HorusGold else Color.LightGray,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HorusAudioStudioOverlayDrawer(
    modifier: Modifier,
    audioSessionId: Int,
    dspEnabled: Boolean,
    boostDb: Float,
    effectivePreampDb: Float,
    outputPeakDbfs: Float,
    limiterReductionDb: Float,
    selectedPreset: HorusDspPreset?,
    eqBandsDb: FloatArray,
    onToggleDsp: (Boolean) -> Unit,
    onBoostChange: (Float) -> Unit,
    onSelectPreset: (HorusDspPreset) -> Unit,
    onUpdateBand: (Int, Float) -> Unit,
    onResetEq: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(
        modifier = modifier,
        color = DrawerBackdrop,
        shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("HORUS Audio Studio", color = HorusGold, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Bound Session #$audioSessionId · -1.0 dBTP Limiter", color = HorusCyan, style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close Audio Drawer", tint = Color.White)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Path A HORUS DSP", color = Color.White)
                HorusSwitch(
                    checked = dspEnabled,
                    onCheckedChange = onToggleDsp,
                    contentDescriptionLabel = "Path A HORUS DSP",
                )
            }

            Text(
                "Requested: +${"%.1f".format(boostDb)} dB | Applied: ${"%+.1f".format(effectivePreampDb + boostDb)} dB | GR: -${"%.2f".format(limiterReductionDb)} dB",
                color = HorusCyan,
                style = MaterialTheme.typography.labelSmall,
            )
            Text(
                "Peak Output: ${"%.1f".format(outputPeakDbfs)} dBFS (Ceiling -1.0 dBTP)",
                color = Color.LightGray,
                style = MaterialTheme.typography.labelSmall,
            )

            Slider(
                value = boostDb,
                onValueChange = onBoostChange,
                valueRange = 0f..64f,
                enabled = dspEnabled,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("10-Band EQ Presets", color = Color.White, style = MaterialTheme.typography.titleSmall)
                OutlinedButton(onClick = onResetEq) {
                    Text("Reset 0 dB", color = HorusGold)
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(HorusDspPreset.entries) { preset ->
                    FilterChip(
                        selected = selectedPreset == preset,
                        onClick = { onSelectPreset(preset) },
                        label = { Text(preset.displayName) },
                    )
                }
            }

            HorusDspMath.BAND_FREQUENCIES_HZ.forEachIndexed { idx, hz ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("${hz.toInt()}Hz", color = Color.LightGray, modifier = Modifier.width(48.dp), style = MaterialTheme.typography.labelSmall)
                    Slider(
                        value = eqBandsDb[idx],
                        onValueChange = { onUpdateBand(idx, it) },
                        valueRange = -12f..12f,
                        enabled = dspEnabled,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${"%.1f".format(eqBandsDb[idx])}", color = Color.White, modifier = Modifier.width(34.dp), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
