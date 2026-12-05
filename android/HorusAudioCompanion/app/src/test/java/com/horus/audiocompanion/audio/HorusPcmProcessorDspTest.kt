package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class HorusPcmProcessorDspTest {
    @Test
    fun processor_handlesMultipleSampleRatesAndCombinedEqPlusMaxBoost() {
        for (sr in listOf(44100, 48000, 96000)) {
            val processor = SoftwarePcmProcessor(sampleRate = sr, limiterCeilingDb = -1.0f)
            val bands = floatArrayOf(6f, 4f, 2f, 0f, -2f, 1f, 3f, 4f, 2f, 1f)
            val (_, safePreamp) = HorusDspMath.computeEqSafePreampDb(bands, headroomDb = 1.0f)
            processor.updateFilters(bands, preampDb = safePreamp, digitalGainDb = 12.0f)

            val frames = 512
            val buf = FloatArray(frames * 2)
            for (f in 0 until frames) {
                val s = (0.4f * sin(2.0 * PI * 1000.0 * f / sr)).toFloat()
                buf[f * 2] = s
                buf[f * 2 + 1] = s
            }
            val t0 = System.nanoTime()
            val snap = processor.processStereoInterleaved(buf)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            assertTrue("Expected finite output peak <= 1.0f at $sr Hz", buf.all { it.isFinite() && abs(it) <= 1.0f })
            assertTrue("Expected fast callback processing < 50ms, got $elapsedMs", elapsedMs < 50.0)
            assertEquals(DspSelectionMode.SOFTWARE_PCM, snap.dspMode)
        }
    }

    @Test
    fun processor_sanitizesNanAndInfInputs() {
        val processor = SoftwarePcmProcessor(sampleRate = 48000)
        val buf = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.25f)
        processor.processStereoInterleaved(buf)
        assertTrue(buf.all { it.isFinite() && abs(it) <= 1.0f })
    }
}
