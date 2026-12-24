package com.horus.audiocompanion.media.video

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player

enum class DecoderFailureCategory {
    VIDEO_DECODER_INIT_FAILED,
    AUDIO_DECODER_INIT_FAILED,
    UNSUPPORTED_FORMAT,
    CODEC_CRASH,
    SURFACE_FAILURE,
    AUDIO_SINK_FAILURE,
    RESOURCE_EXHAUSTION,
    DRM_RESTRICTION,
    UNKNOWN_PLAYBACK_FAILURE,
}

data class DecoderFailureEvent(
    val mediaItemId: String,
    val trackType: Int,
    val decoderName: String?,
    val mimeType: String?,
    val category: DecoderFailureCategory,
    val playerGeneration: Long,
    val errorCode: Int = PlaybackException.ERROR_CODE_UNSPECIFIED,
)

sealed class FallbackAction {
    data class SwitchAudioPolicyOnly(
        val nextAudioPolicy: AudioDecoderPolicy,
        val preservedVideoPolicy: VideoDecoderPolicy,
        val nextGeneration: Long,
        val reason: String,
    ) : FallbackAction()

    data class SwitchVideoPolicyOnly(
        val nextVideoPolicy: VideoDecoderPolicy,
        val preservedAudioPolicy: AudioDecoderPolicy,
        val nextGeneration: Long,
        val reason: String,
    ) : FallbackAction()

    data class RebindSurfaceOnly(val reason: String) : FallbackAction()

    data class AudioSinkRecovery(
        val forcePcmDisablePassthrough: Boolean,
        val reason: String,
    ) : FallbackAction()

    data class IgnoreStaleGeneration(
        val eventGeneration: Long,
        val activeGeneration: Long,
    ) : FallbackAction()

    data class TerminalError(
        val category: DecoderFailureCategory,
        val reason: String,
        val preserveMetadata: Boolean = true,
    ) : FallbackAction()
}

/**
 * Classifies real Media3 [PlaybackException] error codes + track context without relying
 * purely on fragile human-readable message regexes.
 */
object PlaybackErrorClassifier {
    fun classify(
        errorCode: Int,
        trackType: Int,
        isSurfaceFailure: Boolean = false,
        isCodecCrashCause: Boolean = false,
        isResourceExhaustedCause: Boolean = false,
    ): DecoderFailureCategory {
        if (errorCode in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED) {
            return DecoderFailureCategory.DRM_RESTRICTION
        }
        if (isSurfaceFailure) {
            return DecoderFailureCategory.SURFACE_FAILURE
        }
        if (isResourceExhaustedCause) {
            return DecoderFailureCategory.RESOURCE_EXHAUSTION
        }
        return when (errorCode) {
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED,
            -> DecoderFailureCategory.AUDIO_SINK_FAILURE

            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            -> DecoderFailureCategory.UNSUPPORTED_FORMAT

            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            -> when (trackType) {
                C.TRACK_TYPE_AUDIO -> DecoderFailureCategory.AUDIO_DECODER_INIT_FAILED
                C.TRACK_TYPE_VIDEO -> DecoderFailureCategory.VIDEO_DECODER_INIT_FAILED
                else -> DecoderFailureCategory.UNKNOWN_PLAYBACK_FAILURE
            }

            PlaybackException.ERROR_CODE_DECODING_FAILED -> when {
                isCodecCrashCause -> DecoderFailureCategory.CODEC_CRASH
                trackType == C.TRACK_TYPE_AUDIO -> DecoderFailureCategory.AUDIO_DECODER_INIT_FAILED
                trackType == C.TRACK_TYPE_VIDEO -> DecoderFailureCategory.VIDEO_DECODER_INIT_FAILED
                else -> DecoderFailureCategory.CODEC_CRASH
            }

            else -> DecoderFailureCategory.UNKNOWN_PLAYBACK_FAILURE
        }
    }
}

/**
 * R02-B: Bounded, generation-guarded, independent A/V Decoder Fallback State Machine.
 * - DRM_RESTRICTION never triggers decoder retries.
 * - Audio failure attempts audio-only recovery while preserving video policy.
 * - Video failure attempts video-only recovery while preserving audio policy.
 * - Surface and AudioSink failures take dedicated recovery paths without blind decoder flips.
 * - Attempted candidates are tracked per mediaItem/track/decoder/category so infinite loops are impossible.
 */
class DecoderFallbackStateMachine(
    initialVideoPolicy: VideoDecoderPolicy = VideoDecoderPolicy.AUTO,
    initialAudioPolicy: AudioDecoderPolicy = AudioDecoderPolicy.PLATFORM_PCM_PREFERRED,
) {
    private data class AttemptKey(
        val mediaItemId: String,
        val trackType: Int,
        val decoderName: String,
        val mimeType: String,
        val category: DecoderFailureCategory,
    )

    var activeGeneration: Long = 1L
        private set
    var currentVideoPolicy: VideoDecoderPolicy = initialVideoPolicy
        private set
    var currentAudioPolicy: AudioDecoderPolicy = initialAudioPolicy
        private set

    private val attemptedKeys = linkedSetOf<AttemptKey>()
    private val attemptedAudioPolicies = linkedSetOf<AudioDecoderPolicy>()
    private val attemptedVideoPolicies = linkedSetOf<VideoDecoderPolicy>()
    private var sinkRecoveryTriedForMedia: String? = null
    private var surfaceRebindTriedForMedia: String? = null

    fun beginManualModeSwitch(
        nextVideoPolicy: VideoDecoderPolicy,
        nextAudioPolicy: AudioDecoderPolicy,
    ): Long {
        activeGeneration += 1L
        currentVideoPolicy = nextVideoPolicy
        currentAudioPolicy = nextAudioPolicy
        return activeGeneration
    }

    fun resetForNewMedia(
        videoPolicy: VideoDecoderPolicy,
        audioPolicy: AudioDecoderPolicy,
    ): Long {
        attemptedKeys.clear()
        attemptedAudioPolicies.clear()
        attemptedVideoPolicies.clear()
        sinkRecoveryTriedForMedia = null
        surfaceRebindTriedForMedia = null
        return beginManualModeSwitch(videoPolicy, audioPolicy)
    }

    fun onFailure(event: DecoderFailureEvent): FallbackAction {
        if (event.playerGeneration != activeGeneration) {
            return FallbackAction.IgnoreStaleGeneration(event.playerGeneration, activeGeneration)
        }

        if (event.category == DecoderFailureCategory.DRM_RESTRICTION) {
            return FallbackAction.TerminalError(
                category = DecoderFailureCategory.DRM_RESTRICTION,
                reason = "DRM restriction cannot be bypassed via decoder fallback",
            )
        }

        if (event.category == DecoderFailureCategory.SURFACE_FAILURE) {
            if (surfaceRebindTriedForMedia == event.mediaItemId) {
                return FallbackAction.TerminalError(
                    category = DecoderFailureCategory.SURFACE_FAILURE,
                    reason = "Surface rebind already attempted for this media item",
                )
            }
            surfaceRebindTriedForMedia = event.mediaItemId
            return FallbackAction.RebindSurfaceOnly("Reattaching valid display surface without switching decoder")
        }

        if (event.category == DecoderFailureCategory.AUDIO_SINK_FAILURE) {
            if (sinkRecoveryTriedForMedia == event.mediaItemId) {
                return FallbackAction.TerminalError(
                    category = DecoderFailureCategory.AUDIO_SINK_FAILURE,
                    reason = "Audio sink recovery already exhausted for this media item",
                )
            }
            sinkRecoveryTriedForMedia = event.mediaItemId
            return FallbackAction.AudioSinkRecovery(
                forcePcmDisablePassthrough = true,
                reason = "AudioSink failed; recovering with PCM output and offload/passthrough disabled",
            )
        }

        val key = AttemptKey(
            mediaItemId = event.mediaItemId,
            trackType = event.trackType,
            decoderName = event.decoderName.orEmpty(),
            mimeType = event.mimeType.orEmpty(),
            category = event.category,
        )
        if (!attemptedKeys.add(key)) {
            return FallbackAction.TerminalError(
                category = event.category,
                reason = "Candidate already attempted (${event.decoderName ?: event.mimeType ?: "unknown"})",
            )
        }

        if (event.category == DecoderFailureCategory.RESOURCE_EXHAUSTION) {
            return attemptVideoFallback(event, "Codec resource exhaustion")
        }

        return when {
            event.category == DecoderFailureCategory.AUDIO_DECODER_INIT_FAILED ||
                event.trackType == C.TRACK_TYPE_AUDIO -> attemptAudioFallback(event)
            event.category == DecoderFailureCategory.VIDEO_DECODER_INIT_FAILED ||
                event.category == DecoderFailureCategory.CODEC_CRASH ||
                event.trackType == C.TRACK_TYPE_VIDEO -> attemptVideoFallback(event, event.category.name)
            else -> FallbackAction.TerminalError(
                category = event.category,
                reason = "No verified fallback candidate for ${event.category.name}",
            )
        }
    }

    private fun attemptAudioFallback(event: DecoderFailureEvent): FallbackAction {
        attemptedAudioPolicies.add(currentAudioPolicy)
        val candidates = listOf(
            AudioDecoderPolicy.PREFER_SOFTWARE,
            AudioDecoderPolicy.PLATFORM_PCM_PREFERRED,
            AudioDecoderPolicy.PLATFORM_DEFAULT,
        ).filterNot { it in attemptedAudioPolicies }

        val next = candidates.firstOrNull()
            ?: return FallbackAction.TerminalError(
                category = event.category,
                reason = "All eligible audio decoder policies exhausted",
            )
        attemptedAudioPolicies.add(next)
        currentAudioPolicy = next
        activeGeneration += 1L
        return FallbackAction.SwitchAudioPolicyOnly(
            nextAudioPolicy = next,
            preservedVideoPolicy = currentVideoPolicy,
            nextGeneration = activeGeneration,
            reason = "Audio fallback to $next while preserving video policy $currentVideoPolicy",
        )
    }

    private fun attemptVideoFallback(event: DecoderFailureEvent, detail: String): FallbackAction {
        attemptedVideoPolicies.add(currentVideoPolicy)
        val next = when (currentVideoPolicy) {
            VideoDecoderPolicy.PREFER_HARDWARE, VideoDecoderPolicy.AUTO -> VideoDecoderPolicy.PREFER_SOFTWARE
            VideoDecoderPolicy.PREFER_SOFTWARE -> VideoDecoderPolicy.PREFER_HARDWARE
        }
        if (next in attemptedVideoPolicies) {
            return FallbackAction.TerminalError(
                category = event.category,
                reason = "All eligible video decoder policies exhausted ($detail)",
            )
        }
        attemptedVideoPolicies.add(next)
        currentVideoPolicy = next
        activeGeneration += 1L
        return FallbackAction.SwitchVideoPolicyOnly(
            nextVideoPolicy = next,
            preservedAudioPolicy = currentAudioPolicy,
            nextGeneration = activeGeneration,
            reason = "Video fallback to $next ($detail) while preserving audio policy $currentAudioPolicy",
        )
    }
}

/**
 * Stable semantic track descriptor that remains valid after an old [Player] and its
 * `TrackGroup` instances have been released and recreated.
 */
data class SemanticTrackDescriptor(
    val trackType: Int,
    val formatId: String? = null,
    val mimeType: String? = null,
    val language: String? = null,
    val label: String? = null,
    val roleFlags: Int = 0,
    val channelCount: Int = -1,
    val sampleRateHz: Int = -1,
    val width: Int = -1,
    val height: Int = -1,
)

data class AvailableTrackEntry(
    val groupIndex: Int,
    val trackIndex: Int,
    val descriptor: SemanticTrackDescriptor,
    val supported: Boolean = true,
)

sealed class TrackMatchResult {
    data class Matched(val groupIndex: Int, val trackIndex: Int, val score: Int) : TrackMatchResult()
    data class Missing(val reason: String) : TrackMatchResult()
}

/**
 * R02-B: Complete playback snapshot preserved across Media3 decoder-mode rebuilds.
 */
data class HorusPlaybackStateSnapshot(
    val mediaItemId: String? = null,
    val mediaUriString: String? = null,
    val playlistUris: List<String> = emptyList(),
    val mediaItemIndex: Int = 0,
    val positionMs: Long = 0L,
    val playWhenReady: Boolean = true,
    val playbackSpeed: Float = 1.0f,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val shuffleModeEnabled: Boolean = false,
    val volume: Float = 1.0f,
    val isMuted: Boolean = false,
    val selectedAudioTrack: SemanticTrackDescriptor? = null,
    val selectedSubtitleTrack: SemanticTrackDescriptor? = null,
    val selectedVideoTrack: SemanticTrackDescriptor? = null,
    val externalSubtitleUri: String? = null,
    val externalSubtitleOffsetMs: Long = 0L,
    val externalSubtitleCharset: String = "UTF-8/windows-1256",
    val audioOutputPath: AudioOutputPathMode = AudioOutputPathMode.PCM_DSP_ELIGIBLE,
    val surfaceAttached: Boolean = false,
)

/**
 * Remaps semantic track descriptors onto newly prepared Media3 track groups without
 * reusing stale TrackGroup references or silently selecting unrelated tracks.
 */
object PlaybackStateRestorationCoordinator {
    fun matchTrack(
        saved: SemanticTrackDescriptor?,
        available: List<AvailableTrackEntry>,
    ): TrackMatchResult {
        if (saved == null) return TrackMatchResult.Missing("NO_SAVED_TRACK")
        val sameType = available.filter { it.supported && it.descriptor.trackType == saved.trackType }
        if (sameType.isEmpty()) return TrackMatchResult.Missing("NO_SUPPORTED_TRACKS_OF_TYPE")

        var best: AvailableTrackEntry? = null
        var bestScore = 0

        for (candidate in sameType) {
            val d = candidate.descriptor
            var score = 0
            if (!saved.formatId.isNullOrBlank() && saved.formatId == d.formatId) score += 100
            if (!saved.language.isNullOrBlank() && saved.language.equals(d.language, ignoreCase = true)) score += 40
            if (!saved.mimeType.isNullOrBlank() && saved.mimeType.equals(d.mimeType, ignoreCase = true)) score += 20
            if (!saved.label.isNullOrBlank() && saved.label.equals(d.label, ignoreCase = true)) score += 25
            if (saved.channelCount > 0 && saved.channelCount == d.channelCount) score += 10
            if (saved.sampleRateHz > 0 && saved.sampleRateHz == d.sampleRateHz) score += 10
            if (saved.roleFlags != 0 && saved.roleFlags == d.roleFlags) score += 10
            if (saved.width > 0 && saved.width == d.width && saved.height == d.height) score += 15

            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }

        // Require at least one strong semantic attribute match (language/formatId/label/mime+params)
        return if (best != null && bestScore >= 25) {
            TrackMatchResult.Matched(best.groupIndex, best.trackIndex, bestScore)
        } else {
            TrackMatchResult.Missing("NO_SEMANTIC_MATCH_FOR_${saved.language ?: saved.formatId ?: "track"}")
        }
    }
}
