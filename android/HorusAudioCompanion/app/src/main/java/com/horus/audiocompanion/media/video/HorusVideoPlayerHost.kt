package com.horus.audiocompanion.media.video

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.provider.Settings
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import androidx.media3.common.PlaybackParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor

internal data class SwitchableExoPlayerHandle(
    val player: ExoPlayer,
    val generation: Int,
)

/**
 * Owns the single live [ExoPlayer] and performs ATOMIC decoder-mode switches on the Main thread:
 * capture snapshot -> pause + detach PlayerView -> release old (runCatching) -> build new ->
 * increment surface generation -> hand the snapshot to [onSwitched].
 * Only one player (and one hardware codec / shared audio processor owner) is ever alive.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun rememberSwitchableExoPlayer(
    context: Context,
    audioProcessor: HorusMedia3AudioProcessor,
    userAgent: String,
    decoderPref: VideoDecoderPreference,
    playerView: () -> PlayerView?,
    textureView: () -> TextureView?,
    onSwitched: (DecoderSwitchSnapshot) -> Unit,
): SwitchableExoPlayerHandle {
    var player by remember { mutableStateOf(HorusVideoExoPlayerFactory.build(context, audioProcessor, userAgent, decoderPref)) }
    var generation by remember { mutableIntStateOf(0) }
    var active by remember { mutableStateOf(decoderPref) }
    var activeAgent by remember { mutableStateOf(userAgent) }
    val switchGuard = remember { DecoderSwitchGuard() }
    LaunchedEffect(decoderPref, userAgent) {
        if (decoderPref == active && userAgent == activeAgent) return@LaunchedEffect
        if (!switchGuard.tryStart()) return@LaunchedEffect
        try {
            val old = player
            val snapshot = HorusDecoderSwitch.capture(old)
            runCatching { old.clearVideoSurface() }
            runCatching { old.stop() }
            runCatching { old.release() }
            delay(100L)
            runCatching { playerView()?.player = null }
            runCatching { textureView()?.let { old.clearVideoTextureView(it) } }
            generation = HorusSurfaceRebindPolicy.nextSurfaceGeneration(generation)

            val candidate = runCatching {
                HorusVideoExoPlayerFactory.build(context, audioProcessor, userAgent, decoderPref)
            }.getOrNull()
            if (candidate == null) {
                val rollback = HorusVideoExoPlayerFactory.build(context, audioProcessor, activeAgent, active)
                player = rollback
                onSwitched(snapshot)
                return@LaunchedEffect
            }
            player = candidate
            active = decoderPref
            activeAgent = userAgent
            onSwitched(snapshot)
        } finally {
            switchGuard.finish()
        }
    }
    return SwitchableExoPlayerHandle(player, generation)
}

internal fun installTextureSurfaceListener(view: TextureView, onReady: (Boolean) -> Unit) {
    view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) = onReady(HorusSurfaceRebindPolicy.isTextureSurfaceReady(view))
        override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) = onReady(HorusSurfaceRebindPolicy.isTextureSurfaceReady(view))
        override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean { onReady(false); return true }
        override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) = Unit
    }
}

internal object HorusSurfaceRebindPolicy {
    fun isTextureSurfaceReady(view: TextureView): Boolean =
        view.isAvailable && view.surfaceTexture != null && view.width > 0 && view.height > 0

    fun nextSurfaceGeneration(current: Int): Int = current + 1

    fun shouldRebindPlayer(currentBoundPlayer: Any?, nextPlayer: Any): Boolean =
        currentBoundPlayer !== nextPlayer

    fun shouldTriggerNoFrameFallback(
        hasVideoTrack: Boolean,
        isPlaying: Boolean,
        playWhenReady: Boolean,
        playbackState: Int,
        hasRenderedFrame: Boolean,
        fallbackAlreadyTried: Boolean,
    ): Boolean = hasVideoTrack && isPlaying && playWhenReady &&
        playbackState == androidx.media3.common.Player.STATE_READY &&
        !hasRenderedFrame && !fallbackAlreadyTried

    fun syncBoostToProcessor(
        processor: HorusMedia3AudioProcessor,
        current: VideoStudioDspState,
        boostEnabled: Boolean,
        boostDb: Float,
        hdmiPassthrough: Boolean = false,
        bassStrength: Int = 0,
    ): VideoStudioDspState {
        val safeGain = com.horus.audiocompanion.audio.HorusDspMath.clampDigitalGainDb(boostDb)
        val hasEq = !hdmiPassthrough && (current.dspEnabled || current.eqBandsDb.any { kotlin.math.abs(it) > 0.05f })
        val hasBoost = !hdmiPassthrough && boostEnabled && safeGain > 0.05f
        val hasBass = !hdmiPassthrough && bassStrength > 0
        val digitalGain = if (hasBoost) safeGain else 0.0f
        val (_, preamp) = com.horus.audiocompanion.audio.HorusDspMath.computeSafePreampDb(current.eqBandsDb, digitalGain)
        val updated = current.copy(dspEnabled = hasEq || hasBoost, boostDb = safeGain, livePreampDb = preamp)
        processor.updateDsp(
            bandsDb = updated.eqBandsDb,
            preampDb = preamp,
            digitalGainDb = digitalGain,
            eqBypass = !hasEq,
            fullDryBypass = hdmiPassthrough || (!hasEq && !hasBoost && !hasBass),
            safetyLimiterEnabled = true,
            bassStrength = if (hdmiPassthrough) 0 else bassStrength,
        )
        return updated
    }

    fun resolveVideoQueue(current: android.net.Uri, queue: List<android.net.Uri>): List<android.net.Uri> =
        (if (queue.contains(current)) queue else listOf(current) + queue).distinct()

    fun skipPrevious(exoPlayer: ExoPlayer, repeatMode: VideoRepeatMode) {
        if (exoPlayer.mediaItemCount > 1) {
            if (exoPlayer.hasPreviousMediaItem()) exoPlayer.seekToPreviousMediaItem()
            else if (repeatMode == VideoRepeatMode.ALL) exoPlayer.seekTo(exoPlayer.mediaItemCount - 1, 0L)
            else exoPlayer.seekTo(0L)
        } else {
            exoPlayer.seekTo((exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L))
        }
    }

    fun skipNext(exoPlayer: ExoPlayer, repeatMode: VideoRepeatMode, durationMs: Long) {
        if (exoPlayer.mediaItemCount > 1) {
            if (exoPlayer.hasNextMediaItem()) exoPlayer.seekToNextMediaItem()
            else if (repeatMode == VideoRepeatMode.ALL) exoPlayer.seekTo(0, 0L)
        } else {
            exoPlayer.seekTo((exoPlayer.currentPosition + 10_000L).coerceAtMost(durationMs.coerceAtLeast(0L)))
        }
    }

    fun resolveInitialBrightness(context: Context): Float {
        val w = (context as? Activity)?.window?.attributes?.screenBrightness ?: -1.0f
        if (w >= 0f) return w
        return runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
        }.getOrDefault(0.5f).coerceIn(0.05f, 1.0f)
    }

    fun applyWindowBrightness(context: Context, norm: Float) {
        val act = context as? Activity ?: return
        act.window.attributes = act.window.attributes.apply { screenBrightness = norm }
    }
}

@Composable
internal fun HorusVideoBackHandler(
    context: Context,
    panels: VideoOverlayPanelFlags,
    showQuickActions: Boolean,
    onUpdatePanels: (VideoOverlayPanelFlags) -> Unit,
    onCloseQuickActions: () -> Unit,
    onExitPlayer: () -> Unit,
) {
    BackHandler(enabled = true) {
        when {
            panels.showSubtitleDialog -> onUpdatePanels(panels.copy(showSubtitleDialog = false))
            panels.showAudioTrackDialog -> onUpdatePanels(panels.copy(showAudioTrackDialog = false))
            panels.showSpeedDialog -> onUpdatePanels(panels.copy(showSpeedDialog = false))
            panels.showAudioDrawer -> onUpdatePanels(panels.copy(showAudioDrawer = false))
            panels.showIptvDrawer -> onUpdatePanels(panels.copy(showIptvDrawer = false))
            showQuickActions -> onCloseQuickActions()
            panels.controlsLocked -> onUpdatePanels(panels.copy(controlsLocked = false))
            else -> {
                (context as? Activity)?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                onExitPlayer()
            }
        }
    }
}

internal fun Modifier.horusVideoGestures(
    controlsLocked: Boolean,
    viewportSize: IntSize,
    durationMs: Long,
    speed: Float,
    systemVolumePercent: Int,
    brightness: Float,
    exoPlayer: ExoPlayer,
    scope: CoroutineScope,
    onZoomDelta: (Float) -> Unit,
    onPositionPreview: (Long, Boolean) -> Unit,
    onCommitSeek: (Long) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onVolumeChange: (Int) -> Unit,
    onHudText: (String?) -> Unit,
    onSingleTap: () -> Unit = {},
    onVerticalGestureIndicator: (String?, Float?) -> Unit = { _, _ -> },
): Modifier = this
    .pointerInput(controlsLocked, exoPlayer) {
        if (!controlsLocked) {
            detectTransformGestures { _, _, zoom, _ -> onZoomDelta(zoom) }
        }
    }
    .pointerInput(durationMs, viewportSize, controlsLocked, speed, exoPlayer) {
        if (!controlsLocked) {
            detectTapGestures(
                onTap = { onSingleTap() },
                onDoubleTap = { offset ->
                    val delta = if (offset.x < viewportSize.width / 2f) -10_000L else 10_000L
                    val target = (exoPlayer.currentPosition.coerceAtLeast(0L) + delta).coerceIn(0L, durationMs.coerceAtLeast(0L))
                    onCommitSeek(target)
                    onHudText("${if (delta < 0) "-10s" else "+10s"} (${MxGestureMath.formatDurationMs(target)})")
                    scope.launch { delay(900); onHudText(null) }
                },
                onLongPress = {
                    exoPlayer.playbackParameters = PlaybackParameters(2.0f, 1.0f)
                    onHudText("2.0x")
                },
                onPress = {
                    tryAwaitRelease()
                    exoPlayer.playbackParameters = PlaybackParameters(speed, 1.0f)
                    onHudText(null)
                },
            )
        }
    }
    .pointerInput(durationMs, viewportSize, systemVolumePercent, brightness, controlsLocked, exoPlayer) {
        if (!controlsLocked) {
            var startPos = 0L
            var startVolNorm = systemVolumePercent / 100f
            var startBright = brightness
            var totalX = 0f
            var totalY = 0f
            var isHorizontal = false
            var isLeftSide = true
            var latestSeek = 0L
            detectDragGestures(
                onDragStart = { startOffset ->
                    startPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                    startVolNorm = (systemVolumePercent / 100f).coerceIn(0f, 1f)
                    startBright = brightness
                    totalX = 0f
                    totalY = 0f
                    isHorizontal = false
                    isLeftSide = startOffset.x < viewportSize.width / 2f
                    latestSeek = startPos
                },
                onDrag = { change, dragAmount ->
                    change.consume()
                    totalX += dragAmount.x
                    totalY += dragAmount.y
                    if (kotlin.math.abs(totalX) > kotlin.math.abs(totalY) * 1.2f) isHorizontal = true
                    if (isHorizontal) {
                        latestSeek = MxGestureMath.computeSeekPositionMs(startPos, totalX, viewportSize.width.toFloat(), durationMs)
                        onPositionPreview(latestSeek, true)
                        onHudText(MxGestureMath.formatSeekHud(startPos, latestSeek))
                        onVerticalGestureIndicator(null, null)
                    } else if (isLeftSide) {
                        val nextB = MxGestureMath.computeBrightnessNormalized(startBright, totalY, viewportSize.height.toFloat())
                        onBrightnessChange(nextB)
                        onHudText("${(nextB * 100).toInt()}%")
                        onVerticalGestureIndicator("BRIGHT", nextB)
                    } else {
                        val nextVNorm = MxGestureMath.computeVolumeNormalized(startVolNorm, totalY, viewportSize.height.toFloat())
                        val nextVol = (nextVNorm * 100f).toInt().coerceIn(0, 100)
                        onVolumeChange(nextVol)
                        onHudText("$nextVol%")
                        onVerticalGestureIndicator("VOL", nextVNorm)
                    }
                },
                onDragEnd = {
                    if (isHorizontal) {
                        onCommitSeek(latestSeek)
                        onPositionPreview(latestSeek, false)
                    }
                    onHudText(null)
                    onVerticalGestureIndicator(null, null)
                },
                onDragCancel = {
                    onHudText(null)
                    onVerticalGestureIndicator(null, null)
                },
            )
        }
    }
