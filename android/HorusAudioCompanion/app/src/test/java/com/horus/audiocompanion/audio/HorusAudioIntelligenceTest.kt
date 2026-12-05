package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class HorusAudioIntelligenceTest {
    private val ai: HorusAudioIntelligence = DeterministicRuleAudioIntelligence()

    @Test
    fun emptyOrSilentBuffer_returnsUnknownOrSilence() {
        val emptyRes = ai.analyzePcmSnapshot(FloatArray(0), 48000)
        assertEquals(AudioSceneClass.UNKNOWN, emptyRes.scene)
        assertFalse(emptyRes.clippingRiskDetected)

        val silentRes = ai.analyzePcmSnapshot(FloatArray(1024) { 0.001f }, 48000)
        assertEquals(AudioSceneClass.SILENCE_OR_IDLE, silentRes.scene)
    }

    @Test
    fun stereoAntiphaseDc_doesNotCountChannelBoundaryAsZeroCrossing() {
        // Left = +0.5, Right = -0.5 -> 0 temporal crossings per channel!
        val stereo = FloatArray(4096) { idx -> if (idx % 2 == 0) 0.5f else -0.5f }
        val res = ai.analyzePcmSnapshot(stereo, sampleRate = 48000, channelCount = 2)
        assertEquals(AudioSceneClass.BASS_HEAVY, res.scene)
        assertTrue(res.explanation.contains("0.0 Hz"))
    }

    @Test
    fun multiSampleRateLowFrequencySine_detectsBassHeavyConsistently() {
        for (sr in listOf(44100, 48000, 96000)) {
            val frames = 4096
            val stereo = FloatArray(frames * 2)
            for (f in 0 until frames) {
                val s = (0.4f * sin(2.0 * PI * 80.0 * f / sr)).toFloat()
                stereo[f * 2] = s
                stereo[f * 2 + 1] = s
            }
            val res = ai.analyzePcmSnapshot(stereo, sampleRate = sr, channelCount = 2)
            assertEquals("Expected BASS_HEAVY at $sr Hz", AudioSceneClass.BASS_HEAVY, res.scene)
            assertFalse(res.clippingRiskDetected)
        }

        val clipped = FloatArray(1024) { 1.0f }
        val clipRes = ai.analyzePcmSnapshot(clipped, 48000)
        assertTrue(clipRes.clippingRiskDetected)
    }
}
