package com.horus.audiocompanion.media.video

import androidx.compose.runtime.Immutable

/**
 * R-02/R-02B Strangler-Fig feature flag: active (`true`) in production so decoupled
 * per-track Media3 video/audio policies govern playback, while retaining instant rollback
 * to `false` if needed.
 */
object HorusMedia3FeatureFlags {
    @Volatile
    var enableDecoupledMedia3Policies: Boolean = true
}

enum class PlaybackModePolicy {
    AUTO,
    HW,
    HW_PLUS,
    SW,
    ;

    companion object {
        fun fromLegacy(pref: VideoDecoderPreference): PlaybackModePolicy = when (pref) {
            VideoDecoderPreference.HW -> HW
            VideoDecoderPreference.HW_PLUS -> HW_PLUS
            VideoDecoderPreference.SW -> SW
        }
    }
}

enum class VideoDecoderPolicy {
    AUTO,
    PREFER_HARDWARE,
    PREFER_SOFTWARE,
}

enum class AudioDecoderPolicy {
    PLATFORM_PCM_PREFERRED,
    BUNDLED_SW_EXTENSION_PREFERRED,
    PREFER_SOFTWARE,
    PLATFORM_DEFAULT,
}

enum class DecoderClassification {
    HARDWARE_ACCELERATED,
    SOFTWARE_ONLY,
    LIKELY_HARDWARE,
    LIKELY_SOFTWARE,
    UNKNOWN,
    PLATFORM_DEFAULT_UNCLASSIFIED,
}

enum class AudioOutputPathMode {
    PCM_DSP_ELIGIBLE,
    COMPRESSED_PASSTHROUGH_DSP_BYPASSED,
    UNKNOWN,
}

enum class HwPlusExtensionStatus {
    AVAILABLE_AND_SELECTED,
    AVAILABLE_NOT_SELECTED,
    EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK,
    FAILED_TO_INITIALIZE,
    UNKNOWN,
}

data class DecoderCandidate(
    val name: String,
    val mimeType: String,
    val hardwareAccelerated: Boolean? = null,
    val softwareOnly: Boolean? = null,
    val isExtension: Boolean = false,
    val apiLevel: Int = 29,
)

data class DecoderSelectionResult(
    val mimeType: String,
    val orderedCandidates: List<DecoderCandidate>,
    val primaryClassification: DecoderClassification,
    val hwPlusExtensionStatus: HwPlusExtensionStatus,
    val fallbackNote: String? = null,
)

@Immutable
data class ResolvedPlaybackConfiguration(
    val requestedMode: PlaybackModePolicy = PlaybackModePolicy.HW,
    val videoPolicy: VideoDecoderPolicy = VideoDecoderPolicy.PREFER_HARDWARE,
    val audioPolicy: AudioDecoderPolicy = AudioDecoderPolicy.PLATFORM_PCM_PREFERRED,
    val resolvedVideoDecoderName: String? = null,
    val resolvedVideoClassification: DecoderClassification = DecoderClassification.UNKNOWN,
    val resolvedAudioDecoderName: String? = null,
    val resolvedAudioClassification: DecoderClassification = DecoderClassification.UNKNOWN,
    val audioOutputPath: AudioOutputPathMode = AudioOutputPathMode.PCM_DSP_ELIGIBLE,
    val hwPlusExtensionStatus: HwPlusExtensionStatus = HwPlusExtensionStatus.EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK,
    val fallbackReason: String? = null,
) {
    val isHorusDspEligible: Boolean
        get() = audioOutputPath == AudioOutputPathMode.PCM_DSP_ELIGIBLE
}

/**
 * Pure-Kotlin truthful decoder classifier:
 * - API 29+: uses authoritative platform `hardwareAccelerated` / `softwareOnly` metadata.
 * - API < 29: preserves uncertainty (`LIKELY_HARDWARE` / `LIKELY_SOFTWARE` / `UNKNOWN`),
 *   never falsely claiming verified hardware acceleration from codec name alone.
 */
object DecoderClassifier {
    private val SOFTWARE_PREFIXES = listOf("c2.android.", "omx.google.", "ffmpeg", "c2.ffmpeg.")
    private val KNOWN_HW_VENDOR_PREFIXES = listOf(
        "c2.qti.", "c2.mtk.", "c2.exynos.", "c2.sec.", "c2.nvidia.", "c2.hisilicon.",
        "omx.qcom.", "omx.mtk.", "omx.exynos.", "omx.sec.", "omx.nvidia.", "omx.hisi.",
    )

    fun classify(candidate: DecoderCandidate): DecoderClassification {
        if (candidate.isExtension) {
            return DecoderClassification.SOFTWARE_ONLY
        }
        if (candidate.apiLevel >= 29) {
            return when {
                candidate.softwareOnly == true -> DecoderClassification.SOFTWARE_ONLY
                candidate.hardwareAccelerated == true -> DecoderClassification.HARDWARE_ACCELERATED
                candidate.hardwareAccelerated == false && candidate.softwareOnly == false ->
                    DecoderClassification.PLATFORM_DEFAULT_UNCLASSIFIED
                else -> DecoderClassification.UNKNOWN
            }
        }
        return classifyByNameBelowApi29(candidate.name)
    }

    fun classifyByNameBelowApi29(name: String?): DecoderClassification {
        val norm = name?.trim()?.lowercase().orEmpty()
        if (norm.isEmpty()) return DecoderClassification.UNKNOWN
        if (SOFTWARE_PREFIXES.any { norm.startsWith(it) }) return DecoderClassification.LIKELY_SOFTWARE
        if (KNOWN_HW_VENDOR_PREFIXES.any { norm.startsWith(it) }) return DecoderClassification.LIKELY_HARDWARE
        return DecoderClassification.UNKNOWN
    }

    /**
     * Truthful runtime codec classification for Media3 AnalyticsListener callbacks where
     * only the codec name is delivered:
     * - API 29+: queries platform [android.media.MediaCodecList] `isHardwareAccelerated` /
     *   `isSoftwareOnly` when running on Android, and guarantees known software prefixes
     *   (`c2.android.*`, `omx.google.*`, `ffmpeg*`) are classified [DecoderClassification.SOFTWARE_ONLY]
     *   (never hardware).
     * - API < 29: preserves heuristic uncertainty ([DecoderClassification.LIKELY_SOFTWARE] /
     *   [DecoderClassification.LIKELY_HARDWARE] / [DecoderClassification.UNKNOWN]).
     */
    fun classifyRuntimeCodec(
        name: String?,
        mimeType: String? = null,
        apiLevel: Int = runCatching { android.os.Build.VERSION.SDK_INT }.getOrDefault(0),
    ): DecoderClassification {
        val trimmed = name?.trim().orEmpty()
        if (trimmed.isEmpty()) return DecoderClassification.UNKNOWN
        val norm = trimmed.lowercase()

        if (apiLevel >= 29) {
            val platformMatch = queryPlatformCodecCandidate(trimmed, mimeType, apiLevel)
            if (platformMatch != null) {
                return classify(platformMatch)
            }
            if (SOFTWARE_PREFIXES.any { norm.startsWith(it) }) {
                return DecoderClassification.SOFTWARE_ONLY
            }
            // Do not fabricate verified HARDWARE_ACCELERATED without platform MediaCodecInfo metadata
            return classifyByNameBelowApi29(trimmed)
        }
        return classifyByNameBelowApi29(trimmed)
    }

    private fun queryPlatformCodecCandidate(
        decoderName: String,
        mimeType: String?,
        apiLevel: Int,
    ): DecoderCandidate? {
        val deviceSdk = runCatching { android.os.Build.VERSION.SDK_INT }.getOrDefault(0)
        if (deviceSdk < android.os.Build.VERSION_CODES.Q) return null
        return runCatching {
            val infos = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
            val match = infos.firstOrNull { !it.isEncoder && it.name.equals(decoderName, ignoreCase = true) }
                ?: return null
            DecoderCandidate(
                name = match.name,
                mimeType = mimeType ?: match.supportedTypes.firstOrNull().orEmpty(),
                hardwareAccelerated = match.isHardwareAccelerated,
                softwareOnly = match.isSoftwareOnly,
                isExtension = false,
                apiLevel = apiLevel,
            )
        }.getOrNull()
    }

    fun isSoftware(classification: DecoderClassification): Boolean =
        classification == DecoderClassification.SOFTWARE_ONLY ||
            classification == DecoderClassification.LIKELY_SOFTWARE

    fun isHardware(classification: DecoderClassification): Boolean =
        classification == DecoderClassification.HARDWARE_ACCELERATED ||
            classification == DecoderClassification.LIKELY_HARDWARE
}

/**
 * R02-A: Independent Video & Audio Media3 Decoder Policy Engine.
 * Strictly separates video and audio MIME decisions so changing one never mutates the other.
 */
object Media3DecoupledDecoderPolicy {
    fun isVideoMime(mimeType: String?): Boolean =
        mimeType?.trim()?.lowercase()?.startsWith("video/") == true

    fun isAudioMime(mimeType: String?): Boolean =
        mimeType?.trim()?.lowercase()?.startsWith("audio/") == true

    fun deriveTrackPolicies(
        requestedMode: PlaybackModePolicy,
        hasBundledAudioExtension: Boolean = false,
        hdmiPassthrough: Boolean = false,
    ): Pair<VideoDecoderPolicy, AudioDecoderPolicy> = when (requestedMode) {
        PlaybackModePolicy.AUTO ->
            VideoDecoderPolicy.AUTO to if (hdmiPassthrough) {
                AudioDecoderPolicy.PLATFORM_DEFAULT
            } else {
                AudioDecoderPolicy.PLATFORM_PCM_PREFERRED
            }
        PlaybackModePolicy.HW ->
            VideoDecoderPolicy.PREFER_HARDWARE to if (hdmiPassthrough) {
                AudioDecoderPolicy.PLATFORM_DEFAULT
            } else {
                AudioDecoderPolicy.PLATFORM_PCM_PREFERRED
            }
        PlaybackModePolicy.HW_PLUS ->
            VideoDecoderPolicy.PREFER_HARDWARE to if (hasBundledAudioExtension && !hdmiPassthrough) {
                AudioDecoderPolicy.BUNDLED_SW_EXTENSION_PREFERRED
            } else {
                AudioDecoderPolicy.PLATFORM_PCM_PREFERRED
            }
        PlaybackModePolicy.SW ->
            VideoDecoderPolicy.PREFER_SOFTWARE to AudioDecoderPolicy.PREFER_SOFTWARE
    }

    fun resolveAudioOutputPath(hdmiPassthrough: Boolean): AudioOutputPathMode =
        if (hdmiPassthrough) {
            AudioOutputPathMode.COMPRESSED_PASSTHROUGH_DSP_BYPASSED
        } else {
            AudioOutputPathMode.PCM_DSP_ELIGIBLE
        }

    fun selectCandidatesForMime(
        mimeType: String,
        all: List<DecoderCandidate>,
        videoPolicy: VideoDecoderPolicy,
        audioPolicy: AudioDecoderPolicy,
        requestedMode: PlaybackModePolicy = PlaybackModePolicy.AUTO,
    ): DecoderSelectionResult {
        if (all.isEmpty()) {
            val extStatus = if (requestedMode == PlaybackModePolicy.HW_PLUS) {
                HwPlusExtensionStatus.EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK
            } else {
                HwPlusExtensionStatus.UNKNOWN
            }
            return DecoderSelectionResult(
                mimeType = mimeType,
                orderedCandidates = emptyList(),
                primaryClassification = DecoderClassification.UNKNOWN,
                hwPlusExtensionStatus = extStatus,
                fallbackNote = "NO_DECODER_CANDIDATES_FOR_$mimeType",
            )
        }

        if (isVideoMime(mimeType)) {
            return selectVideoCandidates(mimeType, all, videoPolicy, requestedMode)
        }
        if (isAudioMime(mimeType)) {
            return selectAudioCandidates(mimeType, all, audioPolicy, requestedMode)
        }

        // Unknown / non-AV MIME types preserve platform default order untouched
        return DecoderSelectionResult(
            mimeType = mimeType,
            orderedCandidates = all,
            primaryClassification = DecoderClassifier.classify(all.first()),
            hwPlusExtensionStatus = HwPlusExtensionStatus.UNKNOWN,
        )
    }

    private fun selectVideoCandidates(
        mimeType: String,
        all: List<DecoderCandidate>,
        policy: VideoDecoderPolicy,
        requestedMode: PlaybackModePolicy,
    ): DecoderSelectionResult {
        val hw = all.filter { DecoderClassifier.isHardware(DecoderClassifier.classify(it)) && !it.isExtension }
        val sw = all.filter { DecoderClassifier.isSoftware(DecoderClassifier.classify(it)) }
        var note: String? = null
        val ordered = when (policy) {
            VideoDecoderPolicy.PREFER_HARDWARE, VideoDecoderPolicy.AUTO -> {
                if (hw.isNotEmpty()) {
                    hw + all.filterNot { it in hw }
                } else {
                    note = "NO_VERIFIED_HW_VIDEO_DECODER"
                    all
                }
            }
            VideoDecoderPolicy.PREFER_SOFTWARE -> {
                if (sw.isNotEmpty()) {
                    sw + all.filterNot { it in sw }
                } else {
                    note = "NO_SW_VIDEO_DECODER_AVAILABLE"
                    all
                }
            }
        }
        val extStatus = if (requestedMode == PlaybackModePolicy.HW_PLUS) {
            HwPlusExtensionStatus.EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK
        } else {
            HwPlusExtensionStatus.UNKNOWN
        }
        return DecoderSelectionResult(
            mimeType = mimeType,
            orderedCandidates = ordered,
            primaryClassification = DecoderClassifier.classify(ordered.first()),
            hwPlusExtensionStatus = extStatus,
            fallbackNote = note,
        )
    }

    private fun selectAudioCandidates(
        mimeType: String,
        all: List<DecoderCandidate>,
        policy: AudioDecoderPolicy,
        requestedMode: PlaybackModePolicy,
    ): DecoderSelectionResult {
        val extensions = all.filter { it.isExtension }
        val sw = all.filter { DecoderClassifier.isSoftware(DecoderClassifier.classify(it)) }
        val platformPcm = all.filterNot { it.isExtension }
        var note: String? = null
        var extStatus = when {
            extensions.isNotEmpty() -> HwPlusExtensionStatus.AVAILABLE_NOT_SELECTED
            requestedMode == PlaybackModePolicy.HW_PLUS -> HwPlusExtensionStatus.EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK
            else -> HwPlusExtensionStatus.EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK
        }

        val ordered = when (policy) {
            AudioDecoderPolicy.BUNDLED_SW_EXTENSION_PREFERRED -> {
                if (extensions.isNotEmpty()) {
                    extStatus = HwPlusExtensionStatus.AVAILABLE_AND_SELECTED
                    extensions + platformPcm
                } else {
                    extStatus = HwPlusExtensionStatus.EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK
                    note = "EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK"
                    if (platformPcm.isNotEmpty()) platformPcm else all
                }
            }
            AudioDecoderPolicy.PREFER_SOFTWARE -> {
                if (sw.isNotEmpty()) {
                    if (sw.first().isExtension) extStatus = HwPlusExtensionStatus.AVAILABLE_AND_SELECTED
                    sw + all.filterNot { it in sw }
                } else {
                    note = "NO_SW_AUDIO_DECODER_AVAILABLE"
                    all
                }
            }
            AudioDecoderPolicy.PLATFORM_PCM_PREFERRED -> {
                if (platformPcm.isNotEmpty()) platformPcm + extensions else all
            }
            AudioDecoderPolicy.PLATFORM_DEFAULT -> all
        }

        return DecoderSelectionResult(
            mimeType = mimeType,
            orderedCandidates = ordered,
            primaryClassification = DecoderClassifier.classify(ordered.first()),
            hwPlusExtensionStatus = extStatus,
            fallbackNote = note,
        )
    }
}
