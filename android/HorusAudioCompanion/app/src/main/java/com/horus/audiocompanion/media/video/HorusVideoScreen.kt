package com.horus.audiocompanion.media.video

import android.app.Activity
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

@Composable
fun HorusVideoPlayerScreen(
    videoUri: Uri?,
    subtitleCues: List<SubtitleCue>,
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
    val initialWindowBrightness = remember(context) {
        (context as? Activity)?.window?.attributes?.screenBrightness ?: -1.0f
    }
    var brightness by remember { mutableFloatStateOf(initialWindowBrightness) }
    var isSeekingPreview by remember { mutableStateOf(false) }
    var seekPreviewMs by remember { mutableLongStateOf(0L) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var viewportSize by remember { mutableStateOf(IntSize(1080, 720)) }

    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var surfaceHolder by remember { mutableStateOf<SurfaceHolder?>(null) }

    fun applyBrightness(norm: Float) {
        brightness = norm
        val act = context as? Activity ?: return
        val lp = act.window.attributes
        lp.screenBrightness = norm
        act.window.attributes = lp
    }

    DisposableEffect(videoUri, surfaceHolder) {
        val holder = surfaceHolder
        if (videoUri == null || holder == null) {
            onDispose { }
        } else {
            val mp = MediaPlayer()
            mediaPlayer = mp
            errorMsg = null
            runCatching {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                mp.setDataSource(context, videoUri)
                mp.setDisplay(holder)
                mp.setOnPreparedListener { prepared ->
                    durationMs = prepared.duration.toLong().coerceAtLeast(0L)
                    prepared.start()
                    isPlaying = true
                }
                mp.setOnCompletionListener {
                    isPlaying = false
                }
                mp.setOnErrorListener { _, what, extra ->
                    errorMsg = "Unsupported codec or playback error ($what/$extra)"
                    isPlaying = false
                    true
                }
                mp.prepareAsync()
            }.onFailure { t ->
                errorMsg = t.message ?: "Failed to open video"
            }

            onDispose {
                runCatching { mp.stop() }
                runCatching { mp.release() }
                if (mediaPlayer === mp) mediaPlayer = null
                isPlaying = false
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            // Restore exact prior window brightness without touching a destroyed window
            val act = context as? Activity
            if (act != null && !act.isDestroyed && !act.isFinishing) {
                val lp = act.window.attributes
                lp.screenBrightness = initialWindowBrightness
                act.window.attributes = lp
            }
        }
    }

    LaunchedEffect(isPlaying, mediaPlayer) {
        while (isPlaying) {
            val mp = mediaPlayer
            if (mp != null) {
                runCatching {
                    if (mp.isPlaying) {
                        positionMs = mp.currentPosition.toLong().coerceAtLeast(0L)
                    }
                }
            }
            delay(250)
        }
    }

    val activeSub = remember(subtitleCues, positionMs) {
        SrtVttSubtitleParser.findActiveCue(subtitleCues, positionMs)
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
                    SurfaceView(ctx).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(h: SurfaceHolder) {
                                surfaceHolder = h
                            }
                            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hgt: Int) = Unit
                            override fun surfaceDestroyed(h: SurfaceHolder) {
                                if (surfaceHolder === h) surfaceHolder = null
                            }
                        })
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(durationMs, viewportSize) {
                        detectTapGestures(
                            onDoubleTap = { offset ->
                                val mp = mediaPlayer ?: return@detectTapGestures
                                val delta = if (offset.x < viewportSize.width / 2f) -10_000L else 10_000L
                                val target = (positionMs + delta).coerceIn(0L, durationMs.coerceAtLeast(0L))
                                runCatching { mp.seekTo(target.toInt()) }
                                positionMs = target
                                gestureHudText = if (delta < 0) "-10s" else "+10s"
                            },
                        )
                    }
                    .pointerInput(durationMs, viewportSize, systemVolumePercent, brightness) {
                        var startPos = 0L
                        var startVol = systemVolumePercent
                        var startBright = brightness
                        var totalX = 0f
                        var totalY = 0f
                        var isHorizontal = false
                        var isLeftSide = true
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                startPos = positionMs
                                startVol = systemVolumePercent
                                startBright = brightness
                                totalX = 0f
                                totalY = 0f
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
                                    runCatching { mediaPlayer?.seekTo(seekPreviewMs.toInt()) }
                                    isSeekingPreview = false
                                }
                                gestureHudText = null
                            },
                        )
                    },
            )
        } else {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("HORUS Video Player (SAF)", color = Color.White, style = MaterialTheme.typography.titleLarge)
                Text(
                    "Platform MediaPlayer audio path • No broad storage permission",
                    color = Color.LightGray,
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = onPickVideo) {
                    Icon(Icons.Default.VideoFile, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Open Video File")
                }
            }
        }

        // Top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(12.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = onPickVideo) {
                    Icon(Icons.Default.VideoFile, contentDescription = "Open Video", tint = Color.White)
                }
                IconButton(onClick = onPickSubtitle) {
                    Icon(Icons.Default.ClosedCaption, contentDescription = "Load SRT/VTT", tint = Color.White)
                }
                TextButton(
                    onClick = {
                        val speeds = listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f)
                        val next = speeds[(speeds.indexOf(speed) + 1) % speeds.size]
                        speed = next
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            runCatching {
                                mediaPlayer?.playbackParams = PlaybackParams().setSpeed(next)
                            }
                        }
                    },
                ) {
                    Icon(Icons.Default.Speed, contentDescription = null, tint = Color.White)
                    Spacer(Modifier.width(4.dp))
                    Text("${speed}x", color = Color.White)
                }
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

        // Subtitle overlay + bottom controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(12.dp)
                .align(Alignment.BottomCenter),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            activeSub?.let { sub ->
                Surface(color = Color(0xBB000000), shape = MaterialTheme.shapes.small) {
                    Text(sub, color = Color.White, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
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
                            val mp = mediaPlayer ?: return@IconButton
                            if (isPlaying) {
                                runCatching { mp.pause() }
                                isPlaying = false
                            } else {
                                runCatching { mp.start() }
                                isPlaying = true
                            }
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
                            runCatching { mediaPlayer?.seekTo(seekPreviewMs.toInt()) }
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
