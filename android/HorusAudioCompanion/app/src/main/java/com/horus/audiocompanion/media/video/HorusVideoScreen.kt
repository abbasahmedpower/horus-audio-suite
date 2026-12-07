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
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor
import kotlinx.coroutines.delay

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
) {
    val context = LocalContext.current
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var speed by remember { mutableFloatStateOf(1.0f) }
    var decoderPref by remember { mutableStateOf(VideoDecoderPreference.HW) }
    var controlsLocked by remember { mutableStateOf(false) }
    var zoomScale by remember { mutableFloatStateOf(1.0f) }
    var subtitleDelayMs by remember { mutableLongStateOf(0L) }
    var dspEnabled by remember { mutableStateOf(!horusAudioProcessor.fullDryBypass) }
    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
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

    val exoPlayer = remember(context, horusAudioProcessor) {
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

        ExoPlayer.Builder(context, renderersFactory)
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
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                errorMsg = "Media3 playback error (${error.errorCodeName}): ${error.localizedMessage ?: "Unsupported format"}"
                isPlaying = false
            }
        }
        exoPlayer.addListener(listener)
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
            delay(250)
        }
    }

    val activeSub = remember(subtitleCues, positionMs, subtitleDelayMs) {
        SrtVttSubtitleParser.findActiveCue(subtitleCues, positionMs, subtitleDelayMs)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { viewportSize = it },
    ) {
        if (videoUri != null) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = false
                        this.resizeMode = resizeMode
                    }
                },
                update = { view ->
                    view.resizeMode = resizeMode
                },
                modifier = Modifier
                    .fillMaxSize()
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
                                    val target = (exoPlayer.currentPosition + delta).coerceIn(0L, durationMs.coerceAtLeast(0L))
                                    exoPlayer.seekTo(target)
                                    positionMs = target
                                    gestureHudText = if (delta < 0) "-10s" else "+10s"
                                },
                                onLongPress = {
                                    exoPlayer.playbackParameters = PlaybackParameters(2.0f, 1.0f)
                                    gestureHudText = "2.0x Boost"
                                },
                                onPress = {
                                    tryAwaitRelease()
                                    exoPlayer.playbackParameters = PlaybackParameters(speed, 1.0f)
                                    if (gestureHudText == "2.0x Boost") gestureHudText = null
                                },
                            )
                        }
                    }
                    .pointerInput(durationMs, viewportSize, systemVolumePercent, brightness, controlsLocked) {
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
                                        gestureHudText = "Seek: ${target / 1000}s"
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
                                        gestureHudText = "Volume: $nextVol%"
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
                Text("HORUS Media3 Video Player", color = Color.White, style = MaterialTheme.typography.titleLarge)
                Text(
                    "Unified HORUS DSP + EQ + MaxBoost active on video audio",
                    color = Color(0xFFD4AF37),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "HW Codecs (${supportedDecoders.size}): ${supportedDecoders.take(4).joinToString()}",
                    color = Color.LightGray,
                    style = MaterialTheme.typography.labelSmall,
                )
                Button(onClick = onPickVideo) {
                    Icon(Icons.Default.VideoFile, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Open Video File")
                }
            }
        }

        // Top controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(8.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            if (!controlsLocked) {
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
                        Text(decoderPref.name, color = Color(0xFFD4AF37), style = MaterialTheme.typography.labelMedium)
                    }
                    IconButton(
                        onClick = {
                            dspEnabled = !dspEnabled
                            horusAudioProcessor.fullDryBypass = !dspEnabled
                            gestureHudText = if (dspEnabled) "HORUS DSP: ON" else "HORUS DSP: BYPASSED"
                        },
                    ) {
                        Icon(
                            Icons.Default.GraphicEq,
                            contentDescription = "Toggle HORUS DSP",
                            tint = if (dspEnabled) Color(0xFFD4AF37) else Color.Gray,
                        )
                    }
                    IconButton(onClick = onPickVideo) {
                        Icon(Icons.Default.VideoFile, contentDescription = "Open Video", tint = Color.White)
                    }
                    IconButton(onClick = onPickSubtitle) {
                        Icon(Icons.Default.ClosedCaption, contentDescription = "Load Subtitles", tint = Color.White)
                    }
                    IconButton(
                        onClick = {
                            resizeMode = when (resizeMode) {
                                AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                                else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                            }
                        },
                    ) {
                        Icon(Icons.Default.AspectRatio, contentDescription = "Aspect Mode", tint = Color.White)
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
                            Icon(Icons.Default.PictureInPictureAlt, contentDescription = "PiP", tint = Color.White)
                        }
                    }
                    TextButton(
                        onClick = {
                            val speeds = listOf(0.25f, 0.5f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f, 4.0f)
                            val next = speeds[(speeds.indexOf(speed) + 1) % speeds.size]
                            speed = next
                            exoPlayer.playbackParameters = PlaybackParameters(next, 1.0f)
                        },
                    ) {
                        Icon(Icons.Default.Speed, contentDescription = null, tint = Color.White)
                        Spacer(Modifier.width(2.dp))
                        Text("${speed}x", color = Color.White)
                    }
                }
            }
            IconButton(onClick = { controlsLocked = !controlsLocked }) {
                Icon(
                    if (controlsLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                    contentDescription = "Lock Controls",
                    tint = if (controlsLocked) Color(0xFFD4AF37) else Color.White,
                )
            }
        }

        gestureHudText?.let { hud ->
            Surface(
                color = Color(0xAA000000),
                modifier = Modifier.align(Alignment.Center),
                shape = MaterialTheme.shapes.medium,
            ) {
                Text(
                    hud,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        errorMsg?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.align(Alignment.Center).padding(20.dp),
            ) {
                Text(err, modifier = Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }

        if (!controlsLocked) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(12.dp)
                    .align(Alignment.BottomCenter),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                activeSub?.let { sub ->
                    Surface(color = Color(0xBB000000), shape = MaterialTheme.shapes.small) {
                        Text(sub, color = Color.White, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                }
                if (subtitleCues.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { subtitleDelayMs -= 500L }) { Text("Sub -0.5s", color = Color.LightGray) }
                        Text("Delay ${subtitleDelayMs}ms", color = Color(0xFFD4AF37), style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = { subtitleDelayMs += 500L }) { Text("Sub +0.5s", color = Color.LightGray) }
                    }
                }
                if (videoUri != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(
                            onClick = {
                                if (isPlaying) exoPlayer.pause() else exoPlayer.play()
                            },
                        ) {
                            Icon(
                                if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = "Play/Pause",
                                tint = Color.White,
                            )
                        }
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
                    }
                }
            }
        }
    }
}
