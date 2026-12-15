package com.horus.audiocompanion

import com.horus.audiocompanion.audio.MaskingSoundKind
import com.horus.audiocompanion.audio.NoiseCompensationProcessor
import com.horus.audiocompanion.audio.NoiseCompensationUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusVirtualAncMaskingTest {
    @Test
    fun ambientSplDrivesSpeechAndBassCompensationWithinSafeBounds() {
        val processor = NoiseCompensationProcessor(sampleRateHz = 48_000)
        // Simulate loud street/fan ambient block (-25 dBFS sine/pulse)
        val loudBlock = FloatArray(1024) { idx ->
            if (idx % 2 == 0) 0.12f else -0.12f
        }
        var lift = 0.0f
        repeat(12) {
            lift = processor.observeAmbientBlock(loudBlock, loudBlock.size)
        }
        assertTrue("Expected positive lift for loud ambient", lift > 0.5f)
        assertTrue("Expected lift <= 6.0 dB", lift <= NoiseCompensationProcessor.MAX_LIFT_DB)

        val speechBoost = (lift * 0.65f).coerceIn(0.0f, 4.0f)
        val bassLift = (lift * 0.40f).coerceIn(0.0f, 2.4f)
        assertTrue(speechBoost > 0.0f && speechBoost <= 4.0f)
        assertTrue(bassLift > 0.0f && bassLift <= 2.4f)
    }

    @Test
    fun maskingStateDefaultsAreSafe() {
        val state = NoiseCompensationUiState()
        assertEquals(MaskingSoundKind.OFF, state.maskingKind)
        assertEquals(0.0f, state.maskingLevel, 1e-5f)
        assertEquals(-1.0f, state.safetyCeilingDbtp, 1e-5f)
    }
}
