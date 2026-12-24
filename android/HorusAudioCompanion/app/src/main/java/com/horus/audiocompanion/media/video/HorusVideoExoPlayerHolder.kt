package com.horus.audiocompanion.media.video

import android.app.Activity
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.horus.audiocompanion.engine.HorusLog
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import com.horus.audiocompanion.ExternalAudioIntentResolver
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor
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
        hdmiPassthrough: Boolean = false,
        videoPolicyOverride: VideoDecoderPolicy? = null,
        audioPolicyOverride: AudioDecoderPolicy? = null,
    ): ExoPlayer {
        val requestedMode = PlaybackModePolicy.fromLegacy(decoderPref)
        val (derivedVideoPolicy, derivedAudioPolicy) = Media3DecoupledDecoderPolicy.deriveTrackPolicies(
            requestedMode = requestedMode,
            hasBundledAudioExtension = false,
            hdmiPassthrough = hdmiPassthrough,
        )
        val activeVideoPolicy = videoPolicyOverride ?: derivedVideoPolicy
        val activeAudioPolicy = audioPolicyOverride ?: derivedAudioPolicy
        val codecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val all = runCatching {
                MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
            }.getOrDefault(emptyList())
            if (HorusMedia3FeatureFlags.enableDecoupledMedia3Policies) {
                val apiLevel = android.os.Build.VERSION.SDK_INT
                val byName = all.associateBy { it.name }
                val candidates = all.map { info ->
                    DecoderCandidate(
                        name = info.name,
                        mimeType = mimeType,
                        hardwareAccelerated = info.hardwareAccelerated,
                        softwareOnly = info.softwareOnly,
                        isExtension = false,
                        apiLevel = apiLevel,
                    )
                }
                val selected = Media3DecoupledDecoderPolicy.selectCandidatesForMime(
                    mimeType = mimeType,
                    all = candidates,
                    videoPolicy = activeVideoPolicy,
                    audioPolicy = activeAudioPolicy,
                    requestedMode = requestedMode,
                )
                selected.orderedCandidates.mapNotNull { byName[it.name] }.ifEmpty { all }
            } else {
                HorusDecoderSwitch.orderByVerifiedPreference(
                    all = all,
                    pref = decoderPref,
                    isSoftware = { it.softwareOnly },
                    isHardware = { it.hardwareAccelerated && !it.softwareOnly },
                )
            }
        }
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                ctx: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                val sink = DefaultAudioSink.Builder(ctx)
                    .setAudioProcessors(arrayOf(horusAudioProcessor))
                    .setEnableFloatOutput(enableFloatOutput)
                    .build()
                sink.setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED)
                return sink
            }
        }.setMediaCodecSelector(codecSelector)
            .setEnableDecoderFallback(true)
        if (decoderPref == VideoDecoderPreference.HW_PLUS) {
            // Media3 1.5.1 verified API: HW+ is hardware-first plus async codec queueing and fallback.
            renderersFactory.forceEnableMediaCodecAsynchronousQueueing()
        }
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
        onFirstFrameRendered: () -> Unit = {},
        onMediaItemTransition: (Uri?) -> Unit = {},
        audioSessionRebindCoordinator: HorusAudioSessionRebindCoordinator? = null,
        playerGeneration: () -> Long = { 0L },
    ): Player.Listener = object : Player.Listener {
        private var hasRenderedFrame = false

        private fun dispatchAudioSessionId(audioSessionId: Int) {
            val coordinator = audioSessionRebindCoordinator
            if (coordinator != null) {
                coordinator.onAudioSessionIdChanged(playerGeneration(), audioSessionId)
            } else if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0) {
                onAudioSessionBound(audioSessionId)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            onMediaItemTransition(mediaItem?.localConfiguration?.uri)
        }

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
            dispatchAudioSessionId(audioSessionId)
        }

        override fun onTracksChanged(tracks: Tracks) {
            val (a, t) = VideoTracksExtractor.extract(tracks)
            onTracksUpdated(a, t)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            onBufferingChanged(playbackState == Player.STATE_BUFFERING)
            if (playbackState == Player.STATE_READY) {
                onDurationReady(exoPlayer.duration.coerceAtLeast(0L))
                dispatchAudioSessionId(exoPlayer.audioSessionId)
                if (exoPlayer.isPlaying && !hasRenderedFrame) onStartNoFrameWatchdog()
            }
        }

        override fun onRenderedFirstFrame() {
            hasRenderedFrame = true
            onCancelNoFrameWatchdog()
            onFirstFrameRendered()
        }

        override fun onPlayerError(error: PlaybackException) {
            onPlayingChanged(false)
            val isSinkError = PlaybackErrorClassifier.classify(error.errorCode, C.TRACK_TYPE_UNKNOWN) ==
                DecoderFailureCategory.AUDIO_SINK_FAILURE
            if ((HorusDecoderSwitch.isDecoderFailure(error.errorCode) || isSinkError) &&
                runCatching { onDecoderFailure(error) }.getOrDefault(false)
            ) {
                return
            }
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
