package com.horus.audiocompanion.media.video

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.provider.Settings
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor

/**
 * Owns the single live [ExoPlayer] and performs ATOMIC decoder-mode switches on the Main thread:
 * capture snapshot -> pause + detach PlayerView -> release old (runCatching) -> build new ->
 * hand the snapshot to [onSwitched] so the screen re-prepares at the same position.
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
): ExoPlayer {
    var player by remember { mutableStateOf(HorusVideoExoPlayerFactory.build(context, audioProcessor, userAgent, decoderPref)) }
    var active by remember { mutableStateOf(decoderPref) }
    var activeAgent by remember { mutableStateOf(userAgent) }
    LaunchedEffect(decoderPref, userAgent) {
        if (decoderPref == active && userAgent == activeAgent) return@LaunchedEffect
        val old = player
        val snapshot = HorusDecoderSwitch.capture(old)
        runCatching { old.pause() }
        runCatching { old.clearVideoSurface() }
        runCatching { textureView()?.let { old.clearVideoTextureView(it) } }
        runCatching { playerView()?.player = null }
        runCatching { old.stop() }
        runCatching { old.release() }
        player = HorusVideoExoPlayerFactory.build(context, audioProcessor, userAgent, decoderPref)
        active = decoderPref
        activeAgent = userAgent
        onSwitched(snapshot)
    }
    return player
}

internal object HorusSurfaceRebindPolicy {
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
    ): VideoStudioDspState {
        val safeGain = com.horus.audiocompanion.audio.HorusDspMath.clampDigitalGainDb(boostDb)
        val (_, preamp) = com.horus.audiocompanion.audio.HorusDspMath.computeSafePreampDb(current.eqBandsDb, safeGain)
        val updated = current.copy(dspEnabled = boostEnabled, boostDb = safeGain, livePreampDb = preamp)
        processor.updateDsp(updated.eqBandsDb, preamp, safeGain, !boostEnabled, !boostEnabled, true)
        return updated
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
