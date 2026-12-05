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
    fun lowFrequencySine_detectsBassHeavyAndClippingRiskWhenSaturated() {
        val bass = FloatArray(4096) { idx ->
            (0.4f * sin(2.0 * PI * 80.0 * idx / 48000.0)).toFloat()
        }
        val res = ai.analyzePcmSnapshot(bass, 48000)
        assertEquals(AudioSceneClass.BASS_HEAVY, res.scene)
        assertFalse(res.clippingRiskDetected)

        val clipped = FloatArray(1024) { 1.0f }
        val clipRes = ai.analyzePcmSnapshot(clipped, 48000)
        assertTrue(clipRes.clippingRiskDetected)
    }
}
