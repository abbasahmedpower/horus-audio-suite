package com.horus.audiocompanion.media.video

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.provider.Settings
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor
import com.horus.audiocompanion.data.HorusPreferencesRepository
import kotlinx.coroutines.flow.Flow
import java.util.Collections
import java.util.IdentityHashMap

internal data class SwitchableExoPlayerHandle(
    val player: ExoPlayer,
    val generation: Int,
    val releaseOnce: (ExoPlayer) -> Unit,
)

/**
 * Single-release lifecycle guard preventing duplicate `stop()`/`release()` calls when
 * a player is swapped inside `LaunchedEffect` and subsequently triggers `DisposableEffect.onDispose`.
 */
internal class HorusPlayerReleaseGuard {
    private val released: MutableSet<ExoPlayer> = Collections.newSetFromMap(IdentityHashMap())

    @Synchronized
    fun releaseOnce(
        player: ExoPlayer,
        detachView: () -> Unit = {},
        textureView: TextureView? = null,
    ): Boolean {
        if (!released.add(player)) return false
        // Always detach views & clear surfaces BEFORE stopping/releasing Media3 resources
        runCatching { detachView() }
        runCatching { player.clearVideoSurface() }
        runCatching { textureView?.let { player.clearVideoTextureView(it) } }
        runCatching { player.stop() }
        runCatching { player.release() }
        return true
    }
}

/**
 * State-holder helper keeping [HorusPreferencesRepository] construction out of presentation screens.
 */
@Composable
internal fun rememberVideoOutputSettings(
    context: Context,
    externalFlow: Flow<VideoOutputSettings>? = null,
): State<VideoOutputSettings> {
    val flow = remember(context, externalFlow) {
        externalFlow ?: HorusPreferencesRepository(context.applicationContext).videoOutputSettings
    }
    return flow.collectAsState(initial = VideoOutputSettings())
}

internal fun detachPlayerViewIfBound(view: PlayerView?, target: ExoPlayer): Boolean {
    if (view != null && view.player === target) {
        view.player = null
        return true
    }
    return false
}

internal fun captureHorusPlaybackSnapshot(
    player: ExoPlayer,
    hdmiPassthrough: Boolean,
    muted: Boolean,
): HorusPlaybackStateSnapshot = runCatching {
    val tracks = player.currentTracks
    fun findSelected(trackType: Int): SemanticTrackDescriptor? {
        for (group in tracks.groups) {
            if (group.type != trackType) continue
            for (tIdx in 0 until group.length) {
                if (!group.isTrackSelected(tIdx)) continue
                val fmt = group.getTrackFormat(tIdx)
                return SemanticTrackDescriptor(
                    trackType = trackType,
                    formatId = fmt.id,
                    mimeType = fmt.sampleMimeType,
                    language = fmt.language,
                    label = fmt.label,
                    roleFlags = fmt.roleFlags,
                    channelCount = fmt.channelCount,
                    sampleRateHz = fmt.sampleRate,
                    width = fmt.width,
                    height = fmt.height,
                )
            }
        }
        return null
    }
    val itemCount = player.mediaItemCount.coerceAtLeast(0)
    val playlist = (0 until itemCount).mapNotNull { idx ->
        runCatching { player.getMediaItemAt(idx).localConfiguration?.uri?.toString() }.getOrNull()
    }
    HorusPlaybackStateSnapshot(
        mediaItemId = player.currentMediaItem?.mediaId,
        mediaUriString = player.currentMediaItem?.localConfiguration?.uri?.toString(),
        playlistUris = playlist,
        mediaItemIndex = player.currentMediaItemIndex.coerceAtLeast(0),
        positionMs = player.currentPosition.coerceAtLeast(0L),
        playWhenReady = player.playWhenReady,
        playbackSpeed = player.playbackParameters.speed.takeIf { it.isFinite() && it > 0f } ?: 1.0f,
        repeatMode = player.repeatMode,
        shuffleModeEnabled = player.shuffleModeEnabled,
        volume = player.volume,
        isMuted = muted || player.volume <= 0.001f,
        selectedAudioTrack = findSelected(C.TRACK_TYPE_AUDIO),
        selectedSubtitleTrack = findSelected(C.TRACK_TYPE_TEXT),
        selectedVideoTrack = findSelected(C.TRACK_TYPE_VIDEO),
        audioOutputPath = Media3DecoupledDecoderPolicy.resolveAudioOutputPath(hdmiPassthrough),
    )
}.getOrDefault(HorusPlaybackStateSnapshot())

internal fun restoreSemanticTracksFromSnapshot(
    player: ExoPlayer,
    tracks: Tracks,
    snapshot: HorusPlaybackStateSnapshot,
): Boolean {
    val available = buildList {
        tracks.groups.forEachIndexed { gIdx, group ->
            for (tIdx in 0 until group.length) {
                val fmt = group.getTrackFormat(tIdx)
                add(
                    AvailableTrackEntry(
                        groupIndex = gIdx,
                        trackIndex = tIdx,
                        descriptor = SemanticTrackDescriptor(
                            trackType = group.type,
                            formatId = fmt.id,
                            mimeType = fmt.sampleMimeType,
                            language = fmt.language,
                            label = fmt.label,
                            roleFlags = fmt.roleFlags,
                            channelCount = fmt.channelCount,
                            sampleRateHz = fmt.sampleRate,
                            width = fmt.width,
                            height = fmt.height,
                        ),
                        supported = group.isTrackSupported(tIdx),
                    ),
                )
            }
        }
    }
    if (available.isEmpty()) return false
    var applied = false
    val paramsBuilder = player.trackSelectionParameters.buildUpon()
    listOf(snapshot.selectedAudioTrack, snapshot.selectedSubtitleTrack).forEach { saved ->
        val matched = PlaybackStateRestorationCoordinator.matchTrack(saved, available)
        if (matched is TrackMatchResult.Matched) {
            val group = tracks.groups.getOrNull(matched.groupIndex)
            if (group != null) {
                paramsBuilder.setOverrideForType(
                    TrackSelectionOverride(group.mediaTrackGroup, listOf(matched.trackIndex)),
                )
                applied = true
            }
        }
    }
    if (applied) {
        player.trackSelectionParameters = paramsBuilder.build()
    }
    return applied
}

/**
 * Owns the single live [ExoPlayer] and performs ATOMIC decoder-mode switches on the Main thread:
 * capture snapshot -> detach PlayerView & TextureView -> single-release old -> build new ->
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
    hdmiPassthrough: Boolean = false,
    videoPolicyOverride: VideoDecoderPolicy? = null,
    audioPolicyOverride: AudioDecoderPolicy? = null,
    muted: Boolean = false,
    onPlaybackSnapshotCaptured: (HorusPlaybackStateSnapshot) -> Unit = {},
): SwitchableExoPlayerHandle {
    val releaseGuard = remember { HorusPlayerReleaseGuard() }
    var player by remember {
        mutableStateOf(
            HorusVideoExoPlayerFactory.build(
                context = context,
                horusAudioProcessor = audioProcessor,
                customUserAgent = userAgent,
                decoderPref = decoderPref,
                hdmiPassthrough = hdmiPassthrough,
                videoPolicyOverride = videoPolicyOverride,
                audioPolicyOverride = audioPolicyOverride,
            ),
        )
    }
    var generation by remember { mutableIntStateOf(0) }
    var active by remember { mutableStateOf(decoderPref) }
    var activeAgent by remember { mutableStateOf(userAgent) }
    var activeVideoOverride by remember { mutableStateOf(videoPolicyOverride) }
    var activeAudioOverride by remember { mutableStateOf(audioPolicyOverride) }
    var activePassthrough by remember { mutableStateOf(hdmiPassthrough) }
    val switchGuard = remember { DecoderSwitchGuard() }
    LaunchedEffect(decoderPref, userAgent, videoPolicyOverride, audioPolicyOverride, hdmiPassthrough) {
        if (decoderPref == active &&
            userAgent == activeAgent &&
            videoPolicyOverride == activeVideoOverride &&
            audioPolicyOverride == activeAudioOverride &&
            hdmiPassthrough == activePassthrough
        ) {
            return@LaunchedEffect
        }
        if (!switchGuard.tryStart()) return@LaunchedEffect
        try {
            val old = player
            val snapshot = HorusDecoderSwitch.capture(old)
            val fullSnapshot = captureHorusPlaybackSnapshot(old, activePassthrough, muted)
            releaseGuard.releaseOnce(
                player = old,
                detachView = { detachPlayerViewIfBound(playerView(), old) },
                textureView = textureView(),
            )
            delay(100L)
            generation = HorusSurfaceRebindPolicy.nextSurfaceGeneration(generation)

            val candidate = runCatching {
                HorusVideoExoPlayerFactory.build(
                    context = context,
                    horusAudioProcessor = audioProcessor,
                    customUserAgent = userAgent,
                    decoderPref = decoderPref,
                    hdmiPassthrough = hdmiPassthrough,
                    videoPolicyOverride = videoPolicyOverride,
                    audioPolicyOverride = audioPolicyOverride,
                )
            }.getOrNull()
            if (candidate == null) {
                val rollback = HorusVideoExoPlayerFactory.build(
                    context = context,
                    horusAudioProcessor = audioProcessor,
                    customUserAgent = activeAgent,
                    decoderPref = active,
                    hdmiPassthrough = activePassthrough,
                    videoPolicyOverride = activeVideoOverride,
                    audioPolicyOverride = activeAudioOverride,
                )
                player = rollback
                onPlaybackSnapshotCaptured(fullSnapshot)
                onSwitched(snapshot)
                return@LaunchedEffect
            }
            player = candidate
            active = decoderPref
            activeAgent = userAgent
            activeVideoOverride = videoPolicyOverride
            activeAudioOverride = audioPolicyOverride
            activePassthrough = hdmiPassthrough
            onPlaybackSnapshotCaptured(fullSnapshot)
            onSwitched(snapshot)
        } finally {
            switchGuard.finish()
        }
    }
    return SwitchableExoPlayerHandle(
        player = player,
        generation = generation,
        releaseOnce = { target ->
            releaseGuard.releaseOnce(
                player = target,
                detachView = { detachPlayerViewIfBound(playerView(), target) },
                textureView = textureView(),
            )
        },
    )
}

/**
 * Delegating [TextureView.SurfaceTextureListener] that ALWAYS preserves any existing
 * listener (such as Media3 `ExoPlayerImpl`'s internal `ComponentListener`) so surface
 * availability callbacks are never hijacked or dropped.
 */
internal class HorusDelegatingSurfaceTextureListener(
    private val delegate: TextureView.SurfaceTextureListener?,
    private val onReady: (Boolean) -> Unit,
    private val isReady: () -> Boolean,
) : TextureView.SurfaceTextureListener {
    override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
        delegate?.onSurfaceTextureAvailable(surface, width, height)
        onReady(isReady())
    }

    override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
        delegate?.onSurfaceTextureSizeChanged(surface, width, height)
        onReady(isReady())
    }

    override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean {
        onReady(false)
        return delegate?.onSurfaceTextureDestroyed(surface) ?: true
    }

    override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) {
        delegate?.onSurfaceTextureUpdated(surface)
    }
}

internal fun installTextureSurfaceListener(view: TextureView, onReady: (Boolean) -> Unit) {
    val existing = view.surfaceTextureListener
    if (existing is HorusDelegatingSurfaceTextureListener) return
    view.surfaceTextureListener = HorusDelegatingSurfaceTextureListener(
        delegate = existing,
        onReady = onReady,
        isReady = { HorusSurfaceRebindPolicy.isTextureSurfaceReady(view) },
    )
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
        val windowBrightness = (context as? Activity)?.window?.attributes?.screenBrightness ?: -1.0f
        val rawBrightness = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrNull()
        val maxBrightness = runCatching {
            val resId = context.resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
            if (resId != 0) context.resources.getInteger(resId) else null
        }.getOrNull()
        return HorusVideoGestureController.normalizeInitialBrightness(
            windowScreenBrightness = windowBrightness,
            systemRawBrightness = rawBrightness,
            systemMaxBrightness = maxBrightness,
        )
    }

    fun applyWindowBrightness(context: Context, norm: Float) {
        val act = (context as? Activity)?.takeIf { !it.isDestroyed && !it.isFinishing } ?: return
        val clamped = norm.coerceIn(
            HorusVideoGestureController.MIN_BRIGHTNESS,
            HorusVideoGestureController.MAX_BRIGHTNESS,
        )
        act.window.attributes = act.window.attributes.apply { screenBrightness = clamped }
    }

    fun restoreSystemBrightness(context: Context) {
        val act = (context as? Activity)?.takeIf { !it.isDestroyed && !it.isFinishing } ?: return
        act.window.attributes = act.window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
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

@Composable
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
): Modifier {
    val density = LocalDensity.current
    val edgeMarginPx = with(density) { 20.dp.toPx() }
    val touchSlopPx = with(density) { 12.dp.toPx() }

    val latestViewportSize by rememberUpdatedState(viewportSize)
    val latestDurationMs by rememberUpdatedState(durationMs)
    val latestSpeed by rememberUpdatedState(speed)
    val latestSystemVolumePercent by rememberUpdatedState(systemVolumePercent)
    val latestBrightness by rememberUpdatedState(brightness)
    val latestOnZoomDelta by rememberUpdatedState(onZoomDelta)
    val latestOnPositionPreview by rememberUpdatedState(onPositionPreview)
    val latestOnCommitSeek by rememberUpdatedState(onCommitSeek)
    val latestOnBrightnessChange by rememberUpdatedState(onBrightnessChange)
    val latestOnVolumeChange by rememberUpdatedState(onVolumeChange)
    val latestOnHudText by rememberUpdatedState(onHudText)
    val latestOnSingleTap by rememberUpdatedState(onSingleTap)
    val latestOnVerticalGestureIndicator by rememberUpdatedState(onVerticalGestureIndicator)

    return this
        .pointerInput(controlsLocked, exoPlayer) {
            if (!controlsLocked) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount >= 2) {
                            val zoomChange = event.calculateZoom()
                            if (zoomChange != 1f) {
                                latestOnZoomDelta(zoomChange)
                                event.changes.forEach { it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
        }
        .pointerInput(controlsLocked, exoPlayer) {
            if (!controlsLocked) {
                detectTapGestures(
                    onTap = { latestOnSingleTap() },
                    onDoubleTap = { offset ->
                        val widthPx = size.width.takeIf { it > 0 }?.toFloat()
                            ?: latestViewportSize.width.toFloat().coerceAtLeast(1f)
                        val dur = latestDurationMs.coerceAtLeast(0L)
                        val delta = if (offset.x < widthPx / 2f) -10_000L else 10_000L
                        val target = (exoPlayer.currentPosition.coerceAtLeast(0L) + delta).coerceIn(0L, dur)
                        latestOnCommitSeek(target)
                        latestOnHudText("${if (delta < 0) "-10s" else "+10s"} (${MxGestureMath.formatDurationMs(target)})")
                        scope.launch { delay(900); latestOnHudText(null) }
                    },
                    onLongPress = {
                        exoPlayer.playbackParameters = PlaybackParameters(2.0f, 1.0f)
                        latestOnHudText("2.0x")
                    },
                    onPress = {
                        tryAwaitRelease()
                        exoPlayer.playbackParameters = PlaybackParameters(latestSpeed, 1.0f)
                        latestOnHudText(null)
                    },
                )
            }
        }
        .pointerInput(controlsLocked, exoPlayer) {
            if (!controlsLocked) {
                var startPos = 0L
                var startVolNorm = 0.5f
                var startBright = HorusVideoGestureController.DEFAULT_FALLBACK_BRIGHTNESS
                var totalX = 0f
                var totalY = 0f
                var gestureZone = VideoGestureZone.EDGE_IGNORED
                var axisLock = VideoGestureAxisLock.UNDECIDED
                var latestSeek = 0L
                var lastDispatchedVolume = -1

                detectDragGestures(
                    onDragStart = { startOffset ->
                        val widthPx = size.width.takeIf { it > 0 }?.toFloat()
                            ?: latestViewportSize.width.toFloat().coerceAtLeast(1f)
                        val heightPx = size.height.takeIf { it > 0 }?.toFloat()
                            ?: latestViewportSize.height.toFloat().coerceAtLeast(1f)

                        startPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                        startVolNorm = (latestSystemVolumePercent / 100f).coerceIn(0f, 1f)
                        startBright = latestBrightness.coerceIn(
                            HorusVideoGestureController.MIN_BRIGHTNESS,
                            HorusVideoGestureController.MAX_BRIGHTNESS,
                        )
                        totalX = 0f
                        totalY = 0f
                        latestSeek = startPos
                        lastDispatchedVolume = latestSystemVolumePercent.coerceIn(0, 100)
                        gestureZone = HorusVideoGestureController.classifyPhysicalZone(
                            startX = startOffset.x,
                            startY = startOffset.y,
                            viewportWidth = widthPx,
                            viewportHeight = heightPx,
                            edgeMarginPx = edgeMarginPx,
                        )
                        axisLock = if (gestureZone == VideoGestureZone.EDGE_IGNORED) {
                            VideoGestureAxisLock.IGNORED
                        } else {
                            VideoGestureAxisLock.UNDECIDED
                        }
                    },
                    onDrag = { change, dragAmount ->
                        if (axisLock == VideoGestureAxisLock.IGNORED) return@detectDragGestures
                        totalX += dragAmount.x
                        totalY += dragAmount.y

                        val nextLock = HorusVideoGestureController.resolveAxisLock(
                            currentLock = axisLock,
                            zone = gestureZone,
                            totalDx = totalX,
                            totalDy = totalY,
                            touchSlopPx = touchSlopPx,
                        )
                        axisLock = nextLock
                        if (axisLock == VideoGestureAxisLock.UNDECIDED || axisLock == VideoGestureAxisLock.IGNORED) {
                            return@detectDragGestures
                        }

                        change.consume()
                        val widthPx = size.width.takeIf { it > 0 }?.toFloat()
                            ?: latestViewportSize.width.toFloat().coerceAtLeast(1f)
                        val heightPx = size.height.takeIf { it > 0 }?.toFloat()
                            ?: latestViewportSize.height.toFloat().coerceAtLeast(1f)

                        when (axisLock) {
                            VideoGestureAxisLock.SEEK -> {
                                latestSeek = MxGestureMath.computeSeekPositionMs(
                                    startPos,
                                    totalX,
                                    widthPx,
                                    latestDurationMs,
                                )
                                latestOnPositionPreview(latestSeek, true)
                                latestOnHudText(MxGestureMath.formatSeekHud(startPos, latestSeek))
                                latestOnVerticalGestureIndicator(null, null)
                            }
                            VideoGestureAxisLock.BRIGHTNESS -> {
                                val nextB = HorusVideoGestureController.computeBrightnessForDrag(
                                    startBrightness = startBright,
                                    totalDeltaYPx = totalY,
                                    viewportHeightPx = heightPx,
                                )
                                latestOnBrightnessChange(nextB)
                                latestOnHudText("${(nextB * 100f).toInt()}%")
                                latestOnVerticalGestureIndicator("BRIGHT", nextB)
                            }
                            VideoGestureAxisLock.VOLUME -> {
                                val nextVNorm = HorusVideoGestureController.computeVolumeNormalizedForDrag(
                                    startVolumeNorm = startVolNorm,
                                    totalDeltaYPx = totalY,
                                    viewportHeightPx = heightPx,
                                )
                                val nextVol = HorusVideoGestureController.volumeNormalizedToPercent(nextVNorm)
                                if (nextVol != lastDispatchedVolume) {
                                    lastDispatchedVolume = nextVol
                                    latestOnVolumeChange(nextVol)
                                }
                                latestOnHudText("$nextVol%")
                                latestOnVerticalGestureIndicator("VOL", nextVNorm)
                            }
                            else -> Unit
                        }
                    },
                    onDragEnd = {
                        if (axisLock == VideoGestureAxisLock.SEEK) {
                            latestOnCommitSeek(latestSeek)
                            latestOnPositionPreview(latestSeek, false)
                        }
                        latestOnHudText(null)
                        latestOnVerticalGestureIndicator(null, null)
                    },
                    onDragCancel = {
                        if (axisLock == VideoGestureAxisLock.SEEK) {
                            latestOnPositionPreview(startPos, false)
                        }
                        latestOnHudText(null)
                        latestOnVerticalGestureIndicator(null, null)
                    },
                )
            }
        }
}
