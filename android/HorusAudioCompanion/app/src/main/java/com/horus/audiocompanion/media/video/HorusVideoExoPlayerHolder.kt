package com.horus.audiocompanion.media.video

import android.app.Activity
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import com.horus.audiocompanion.ExternalAudioIntentResolver
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor
import com.horus.audiocompanion.engine.HorusLog
import com.horus.audiocompanion.media.iptv.FailoverAction
import com.horus.audiocompanion.media.iptv.HorusIptvParser
import com.horus.audiocompanion.media.iptv.HorusIptvRepository
import com.horus.audiocompanion.media.iptv.IptvPlaybackPolicy
import com.horus.audiocompanion.media.iptv.IptvStreamConnectionState
import com.horus.audiocompanion.media.iptv.StreamFailoverCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pure JVM-testable URI validator and error-notice secret redactor for Video & IPTV playback.
 * Enforces Phase 2 S1/S2 invariants:
 * - Blocks private app storage (`file:///data/data/...`, `/proc/`, `/sys/`) and `..` traversal.
 * - Requires valid `http://` or `https://` host syntax for network streams & failover backups.
 * - Redacts Xtream credentials, URL userinfo, Bearer tokens, and MACs from player error banners.
 */
object HorusVideoUriValidator {
    private val BEARER_TOKEN_RE = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+""")

    fun isSafeNetworkStreamUrl(url: String?): Boolean {
        val raw = url?.trim().orEmpty()
        return raw.isNotEmpty() && HorusIptvParser.isSafeStreamUrl(raw)
    }

    fun isSafePlaybackUri(uriString: String?): Boolean {
        val raw = uriString?.trim().orEmpty()
        if (!ExternalAudioIntentResolver.isSafeMediaUri(raw)) return false
        val scheme = raw.substringBefore(':', missingDelimiterValue = "").lowercase()
        return if (scheme == "http" || scheme == "https") {
            HorusIptvParser.isSafeStreamUrl(raw)
        } else {
            true
        }
    }

    fun sanitizePlayerErrorNotice(errorCodeName: String, rawDetail: String?): String {
        val detail = rawDetail?.trim().orEmpty()
        val combined = if (detail.isEmpty()) errorCodeName else "$errorCodeName: $detail"
        // Pre-redact multi-token `Bearer <jwt>` before `Authorization:` header key-value redaction consumes `Bearer`.
        val preRedacted = BEARER_TOKEN_RE.replace(combined, "Bearer_[REDACTED]")
        return HorusLog.redactSecrets(preRedacted)
    }
}

@OptIn(UnstableApi::class)
internal object HorusVideoExoPlayerFactory {
    fun build(
        context: Context,
        horusAudioProcessor: HorusMedia3AudioProcessor,
        customUserAgent: String,
        decoderPref: VideoDecoderPreference = VideoDecoderPreference.HW,
    ): ExoPlayer {
        val codecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val all = runCatching {
                MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
            }.getOrDefault(emptyList())
            // Allow MediaTek decoders (c2.mtk.*, OMX.MTK.*) for HW/HW+ modes
            val filtered = all.filter { info ->
                val name = info.name.lowercase()
                val isMediaTek = name.startsWith("c2.mtk.") || name.startsWith("omx.mtk.")
                val isSoftware = info.softwareOnly
                when (decoderPref) {
                    VideoDecoderPreference.SW -> isSoftware
                    VideoDecoderPreference.HW, VideoDecoderPreference.HW_PLUS -> !isSoftware || isMediaTek
                }
            }
            HorusDecoderSwitch.orderByPreference(filtered.ifEmpty { all }, decoderPref, mimeType) { it.softwareOnly }
        }
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                ctx: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(ctx)
                .setAudioProcessors(arrayOf(horusAudioProcessor))
                .setEnableFloatOutput(enableFloatOutput)
                .build()
        }.setMediaCodecSelector(codecSelector)
            .setEnableDecoderFallback(true)
        val perChannelFactory = IptvPlaybackPolicy.createPerChannelDataSourceFactory(context, customUserAgent)
        val extractorsFactory = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        return ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(perChannelFactory, extractorsFactory))
            .setLoadControl(IptvPlaybackPolicy.createLiveLoadControl())
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    fun createListener(
        exoPlayer: ExoPlayer,
        videoUri: () -> Uri?,
        isIptvActive: () -> Boolean,
        failoverCoordinator: StreamFailoverCoordinator,
        scope: CoroutineScope,
        onPlayingChanged: (Boolean) -> Unit,
        onAudioSessionBound: (Int) -> Unit,
        onTracksUpdated: (List<MediaTrackOption>, List<MediaTrackOption>) -> Unit,
        onDurationReady: (Long) -> Unit,
        onErrorNotice: (String?) -> Unit,
        onBufferingChanged: (Boolean) -> Unit = {},
        onDecoderFailure: (PlaybackException) -> Boolean = { false },
        onStartNoFrameWatchdog: () -> Unit = {},
        onCancelNoFrameWatchdog: () -> Unit = {},
    ): Player.Listener = object : Player.Listener {
        private var hasRenderedFrame = false

        override fun onIsPlayingChanged(playing: Boolean) {
            onPlayingChanged(playing)
            if (playing) {
                failoverCoordinator.onConnected()
                HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.PLAYING, null)
                if (!hasRenderedFrame) onStartNoFrameWatchdog()
            } else {
                onCancelNoFrameWatchdog()
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (audioSessionId > 0) onAudioSessionBound(audioSessionId)
        }

        override fun onTracksChanged(tracks: Tracks) {
            val (a, t) = VideoTracksExtractor.extract(tracks)
            onTracksUpdated(a, t)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            onBufferingChanged(playbackState == Player.STATE_BUFFERING)
            if (playbackState == Player.STATE_READY) {
                onDurationReady(exoPlayer.duration.coerceAtLeast(0L))
                if (exoPlayer.audioSessionId > 0) onAudioSessionBound(exoPlayer.audioSessionId)
            }
        }

        override fun onRenderedFirstFrame() {
            hasRenderedFrame = true
            onCancelNoFrameWatchdog()
        }

        override fun onPlayerError(error: PlaybackException) {
            onPlayingChanged(false)
            if (HorusDecoderSwitch.isDecoderFailure(error.errorCode) && runCatching { onDecoderFailure(error) }.getOrDefault(false)) return
            if (isIptvActive()) {
                when (val action = failoverCoordinator.onStreamError(error.errorCodeName)) {
                    is FailoverAction.RetryCurrent -> {
                        val notice = "${action.attempt}/${action.maxAttempts} (${action.delayMs / 1000}s)"
                        HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.RECONNECTING, notice)
                        onErrorNotice(notice)
                        scope.launch {
                            delay(action.delayMs)
                            if (videoUri() != null) {
                                exoPlayer.prepare()
                                exoPlayer.playWhenReady = true
                            }
                        }
                    }
                    is FailoverAction.SwitchToBackup -> {
                        if (HorusVideoUriValidator.isSafeNetworkStreamUrl(action.backupUrl)) {
                            HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.RECONNECTING, error.errorCodeName)
                            exoPlayer.setMediaItem(MediaItem.fromUri(Uri.parse(action.backupUrl.trim())))
                            exoPlayer.prepare()
                            exoPlayer.playWhenReady = true
                        } else {
                            val failText = HorusVideoUriValidator.sanitizePlayerErrorNotice(
                                error.errorCodeName,
                                "Rejected unsafe backup stream URL",
                            )
                            HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.FAILED, failText)
                            onErrorNotice(failText)
                        }
                    }
                    is FailoverAction.Exhausted -> {
                        val failText = HorusVideoUriValidator.sanitizePlayerErrorNotice(error.errorCodeName, action.reason)
                        HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.FAILED, failText)
                        onErrorNotice(failText)
                    }
                }
            } else {
                onErrorNotice(HorusVideoUriValidator.sanitizePlayerErrorNotice(error.errorCodeName, error.localizedMessage))
            }
        }
    }

    fun setImmersiveFullscreen(context: Context, immersive: Boolean) {
        val act = context as? Activity ?: return
        val window = act.window ?: return
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (immersive) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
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
