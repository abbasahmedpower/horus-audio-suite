package com.horus.audiocompanion.media.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3DecoderPolicyTest {

    private val videoCodecs = listOf(
        DecoderCandidate("c2.android.hevc.decoder", "video/hevc", hardwareAccelerated = false, softwareOnly = true, apiLevel = 35),
        DecoderCandidate("c2.qti.hevc.decoder", "video/hevc", hardwareAccelerated = true, softwareOnly = false, apiLevel = 35),
    )

    private val platformAudioCodecs = listOf(
        DecoderCandidate("c2.android.aac.decoder", "audio/mp4a-latm", hardwareAccelerated = false, softwareOnly = true, apiLevel = 35),
        DecoderCandidate("c2.vendor.aac.hw", "audio/mp4a-latm", hardwareAccelerated = true, softwareOnly = false, apiLevel = 35),
    )

    @Test
    fun featureFlag_defaultsToTrueInProductionAndSupportsRollback() {
        assertTrue(
            "R-02B activates decoupled Media3 policies by default",
            HorusMedia3FeatureFlags.enableDecoupledMedia3Policies,
        )
        try {
            HorusMedia3FeatureFlags.enableDecoupledMedia3Policies = false
            assertFalse(HorusMedia3FeatureFlags.enableDecoupledMedia3Policies)
        } finally {
            HorusMedia3FeatureFlags.enableDecoupledMedia3Policies = true
        }
    }

    @Test
    fun videoAndAudioPolicies_areStrictlyIndependentByMimeType() {
        // Software audio policy MUST NOT force video decoder to software
        val videoRes = Media3DecoupledDecoderPolicy.selectCandidatesForMime(
            mimeType = "video/hevc",
            all = videoCodecs,
            videoPolicy = VideoDecoderPolicy.PREFER_HARDWARE,
            audioPolicy = AudioDecoderPolicy.PREFER_SOFTWARE,
            requestedMode = PlaybackModePolicy.HW,
        )
        assertEquals("c2.qti.hevc.decoder", videoRes.orderedCandidates.first().name)
        assertEquals(DecoderClassification.HARDWARE_ACCELERATED, videoRes.primaryClassification)

        // Software video policy MUST NOT alter platform PCM audio ordering
        val audioRes = Media3DecoupledDecoderPolicy.selectCandidatesForMime(
            mimeType = "audio/mp4a-latm",
            all = platformAudioCodecs,
            videoPolicy = VideoDecoderPolicy.PREFER_SOFTWARE,
            audioPolicy = AudioDecoderPolicy.PLATFORM_PCM_PREFERRED,
            requestedMode = PlaybackModePolicy.HW,
        )
        assertEquals(platformAudioCodecs.map { it.name }, audioRes.orderedCandidates.map { it.name })

        // Unknown MIME types preserve platform default order untouched
        val unknown = listOf(DecoderCandidate("custom.sub.decoder", "application/x-subrip", null, null, apiLevel = 35))
        val unknownRes = Media3DecoupledDecoderPolicy.selectCandidatesForMime(
            mimeType = "application/x-subrip",
            all = unknown,
            videoPolicy = VideoDecoderPolicy.PREFER_SOFTWARE,
            audioPolicy = AudioDecoderPolicy.PREFER_SOFTWARE,
        )
        assertEquals(unknown, unknownRes.orderedCandidates)
    }

    @Test
    fun hwPlus_selectsBundledExtensionWhenPresent_andReportsHonestFallbackWhenAbsent() {
        val withExt = platformAudioCodecs + DecoderCandidate(
            name = "ffmpeg.audio.eac3",
            mimeType = "audio/eac3",
            hardwareAccelerated = false,
            softwareOnly = true,
            isExtension = true,
            apiLevel = 35,
        )
        val present = Media3DecoupledDecoderPolicy.selectCandidatesForMime(
            mimeType = "audio/eac3",
            all = withExt,
            videoPolicy = VideoDecoderPolicy.PREFER_HARDWARE,
            audioPolicy = AudioDecoderPolicy.BUNDLED_SW_EXTENSION_PREFERRED,
            requestedMode = PlaybackModePolicy.HW_PLUS,
        )
        assertEquals("ffmpeg.audio.eac3", present.orderedCandidates.first().name)
        assertEquals(HwPlusExtensionStatus.AVAILABLE_AND_SELECTED, present.hwPlusExtensionStatus)

        val absent = Media3DecoupledDecoderPolicy.selectCandidatesForMime(
            mimeType = "audio/eac3",
            all = platformAudioCodecs,
            videoPolicy = VideoDecoderPolicy.PREFER_HARDWARE,
            audioPolicy = AudioDecoderPolicy.BUNDLED_SW_EXTENSION_PREFERRED,
            requestedMode = PlaybackModePolicy.HW_PLUS,
        )
        assertEquals(HwPlusExtensionStatus.EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK, absent.hwPlusExtensionStatus)
        assertEquals("EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK", absent.fallbackNote)
    }

    @Test
    fun decoderClassifier_respectsApi29MetadataAndPreservesUncertaintyBelowApi29() {
        val api35Hw = DecoderCandidate("c2.qti.avc.decoder", "video/avc", hardwareAccelerated = true, softwareOnly = false, apiLevel = 35)
        assertEquals(DecoderClassification.HARDWARE_ACCELERATED, DecoderClassifier.classify(api35Hw))

        val api35Unknown = DecoderCandidate("vendor.mystery.codec", "video/avc", hardwareAccelerated = null, softwareOnly = null, apiLevel = 35)
        assertEquals(DecoderClassification.UNKNOWN, DecoderClassifier.classify(api35Unknown))

        val api28Vendor = DecoderCandidate("OMX.qcom.video.decoder.avc", "video/avc", hardwareAccelerated = null, softwareOnly = null, apiLevel = 28)
        assertEquals(
            "Below API 29 must never fabricate verified HARDWARE_ACCELERATED",
            DecoderClassification.LIKELY_HARDWARE,
            DecoderClassifier.classify(api28Vendor),
        )

        val api28Sw = DecoderCandidate("OMX.google.h264.decoder", "video/avc", hardwareAccelerated = null, softwareOnly = null, apiLevel = 28)
        assertEquals(DecoderClassification.LIKELY_SOFTWARE, DecoderClassifier.classify(api28Sw))

        val api28Mystery = DecoderCandidate("vendor.unknown.codec", "video/avc", hardwareAccelerated = null, softwareOnly = null, apiLevel = 28)
        assertEquals(DecoderClassification.UNKNOWN, DecoderClassifier.classify(api28Mystery))
    }

    @Test
    fun autoAndSwModes_handlePassthroughAndUnavailableSoftwareHonesty() {
        val (autoV, autoA) = Media3DecoupledDecoderPolicy.deriveTrackPolicies(
            requestedMode = PlaybackModePolicy.AUTO,
            hasBundledAudioExtension = false,
            hdmiPassthrough = false,
        )
        assertEquals(VideoDecoderPolicy.AUTO, autoV)
        assertEquals(AudioDecoderPolicy.PLATFORM_PCM_PREFERRED, autoA)
        assertEquals(AudioOutputPathMode.PCM_DSP_ELIGIBLE, Media3DecoupledDecoderPolicy.resolveAudioOutputPath(false))
        assertEquals(AudioOutputPathMode.COMPRESSED_PASSTHROUGH_DSP_BYPASSED, Media3DecoupledDecoderPolicy.resolveAudioOutputPath(true))

        val hwOnlyList = listOf(
            DecoderCandidate("c2.mtk.avc.decoder", "video/avc", hardwareAccelerated = true, softwareOnly = false, apiLevel = 35),
        )
        val swFallback = Media3DecoupledDecoderPolicy.selectCandidatesForMime(
            mimeType = "video/avc",
            all = hwOnlyList,
            videoPolicy = VideoDecoderPolicy.PREFER_SOFTWARE,
            audioPolicy = AudioDecoderPolicy.PLATFORM_PCM_PREFERRED,
            requestedMode = PlaybackModePolicy.SW,
        )
        assertEquals("NO_SW_VIDEO_DECODER_AVAILABLE", swFallback.fallbackNote)
        assertEquals(DecoderClassification.HARDWARE_ACCELERATED, swFallback.primaryClassification)
        assertTrue(swFallback.orderedCandidates.size == 1)
    }
}
