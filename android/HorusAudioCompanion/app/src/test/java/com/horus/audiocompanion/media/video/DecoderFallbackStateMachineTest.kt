package com.horus.audiocompanion.media.video

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderFallbackStateMachineTest {

    @Test
    fun audioOnlyFailure_preservesHardwareVideoPolicy() {
        val sm = DecoderFallbackStateMachine(
            initialVideoPolicy = VideoDecoderPolicy.PREFER_HARDWARE,
            initialAudioPolicy = AudioDecoderPolicy.PLATFORM_PCM_PREFERRED,
        )
        val action = sm.onFailure(
            DecoderFailureEvent(
                mediaItemId = "movie-1",
                trackType = C.TRACK_TYPE_AUDIO,
                decoderName = "c2.vendor.eac3",
                mimeType = "audio/eac3",
                category = DecoderFailureCategory.AUDIO_DECODER_INIT_FAILED,
                playerGeneration = sm.activeGeneration,
            ),
        )
        assertTrue(action is FallbackAction.SwitchAudioPolicyOnly)
        val sw = action as FallbackAction.SwitchAudioPolicyOnly
        assertEquals(AudioDecoderPolicy.PREFER_SOFTWARE, sw.nextAudioPolicy)
        assertEquals(VideoDecoderPolicy.PREFER_HARDWARE, sw.preservedVideoPolicy)
        assertEquals(VideoDecoderPolicy.PREFER_HARDWARE, sm.currentVideoPolicy)
    }

    @Test
    fun videoFailure_preservesAudioPolicyAndBoundsRetries() {
        val sm = DecoderFallbackStateMachine(
            initialVideoPolicy = VideoDecoderPolicy.PREFER_HARDWARE,
            initialAudioPolicy = AudioDecoderPolicy.PLATFORM_PCM_PREFERRED,
        )
        val first = sm.onFailure(
            DecoderFailureEvent(
                mediaItemId = "movie-1",
                trackType = C.TRACK_TYPE_VIDEO,
                decoderName = "c2.mtk.hevc.decoder",
                mimeType = "video/hevc",
                category = DecoderFailureCategory.VIDEO_DECODER_INIT_FAILED,
                playerGeneration = sm.activeGeneration,
            ),
        )
        assertTrue(first is FallbackAction.SwitchVideoPolicyOnly)
        val switch1 = first as FallbackAction.SwitchVideoPolicyOnly
        assertEquals(VideoDecoderPolicy.PREFER_SOFTWARE, switch1.nextVideoPolicy)
        assertEquals(AudioDecoderPolicy.PLATFORM_PCM_PREFERRED, switch1.preservedAudioPolicy)

        // Second video failure on SW exhausts alternatives cleanly (zero infinite loop)
        val second = sm.onFailure(
            DecoderFailureEvent(
                mediaItemId = "movie-1",
                trackType = C.TRACK_TYPE_VIDEO,
                decoderName = "c2.android.hevc.decoder",
                mimeType = "video/hevc",
                category = DecoderFailureCategory.VIDEO_DECODER_INIT_FAILED,
                playerGeneration = sm.activeGeneration,
            ),
        )
        assertTrue(second is FallbackAction.TerminalError)
        assertTrue((second as FallbackAction.TerminalError).preserveMetadata)
    }

    @Test
    fun drmNeverRetries_surfaceAndSinkUseDedicatedPaths_andStaleGenerationsAreRejected() {
        val sm = DecoderFallbackStateMachine()
        val gen1 = sm.activeGeneration

        // DRM classification and terminal non-retry
        assertEquals(
            DecoderFailureCategory.DRM_RESTRICTION,
            PlaybackErrorClassifier.classify(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED, C.TRACK_TYPE_VIDEO),
        )
        val drmAction = sm.onFailure(
            DecoderFailureEvent("drm-1", C.TRACK_TYPE_VIDEO, null, "video/avc", DecoderFailureCategory.DRM_RESTRICTION, gen1),
        )
        assertTrue(drmAction is FallbackAction.TerminalError)
        assertEquals(DecoderFailureCategory.DRM_RESTRICTION, (drmAction as FallbackAction.TerminalError).category)

        // Surface failure rebinds surface without flipping decoder
        val surfaceAction = sm.onFailure(
            DecoderFailureEvent("vid-2", C.TRACK_TYPE_VIDEO, null, "video/avc", DecoderFailureCategory.SURFACE_FAILURE, gen1),
        )
        assertTrue(surfaceAction is FallbackAction.RebindSurfaceOnly)

        // AudioSink failure uses PCM recovery without flipping video decoder
        assertEquals(
            DecoderFailureCategory.AUDIO_SINK_FAILURE,
            PlaybackErrorClassifier.classify(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, C.TRACK_TYPE_AUDIO),
        )
        val sinkAction = sm.onFailure(
            DecoderFailureEvent("vid-2", C.TRACK_TYPE_AUDIO, null, "audio/eac3", DecoderFailureCategory.AUDIO_SINK_FAILURE, gen1),
        )
        assertTrue(sinkAction is FallbackAction.AudioSinkRecovery)
        assertTrue((sinkAction as FallbackAction.AudioSinkRecovery).forcePcmDisablePassthrough)

        // Rapid manual switch advances generation; stale callback from gen1 is rejected
        val gen2 = sm.beginManualModeSwitch(VideoDecoderPolicy.PREFER_SOFTWARE, AudioDecoderPolicy.PLATFORM_PCM_PREFERRED)
        assertTrue(gen2 > gen1)
        val stale = sm.onFailure(
            DecoderFailureEvent("vid-2", C.TRACK_TYPE_VIDEO, "c2.mtk.avc", "video/avc", DecoderFailureCategory.CODEC_CRASH, gen1),
        )
        assertTrue(stale is FallbackAction.IgnoreStaleGeneration)
    }
}
