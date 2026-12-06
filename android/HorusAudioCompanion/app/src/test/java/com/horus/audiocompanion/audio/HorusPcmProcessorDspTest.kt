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

    @Test
    fun processor_eqBypassPreservesMaxBoostWhileDryBypassIsIdentity() {
        val sr = 48000
        val frames = 512
        val input = FloatArray(frames * 2) { f ->
            (0.10f * sin(2.0 * PI * 1000.0 * (f / 2) / sr)).toFloat()
        }

        // Case 1: eqBypass = true (e.g. SoundProfile.ORIGINAL or A/B EQ), MaxBoost = +12 dB -> MUST boost!
        val p1 = SoftwarePcmProcessor(sampleRate = sr, limiterCeilingDb = -1.0f)
        p1.updateFilters(FloatArray(10) { 0f }, preampDb = 0f, digitalGainDb = 12.0f)
        val boosted = input.copyOf()
        p1.processStereoInterleaved(boosted, bypass = false, eqBypass = true, safetyLimiterEnabled = true)
        val inPeak = input.maxOf { abs(it) }
        val boostPeak = boosted.maxOf { abs(it) }
        assertTrue("Expected MaxBoost to raise peak when EQ is bypassed ($boostPeak vs $inPeak)", boostPeak > inPeak * 2.5f)

        // Case 2: full dry bypass = true -> after 64-frame click-free crossfade ramp, output equals dry input
        val p2 = SoftwarePcmProcessor(sampleRate = sr, limiterCeilingDb = -1.0f)
        p2.updateFilters(FloatArray(10) { 0f }, preampDb = 0f, digitalGainDb = 12.0f)
        val dry = input.copyOf()
        p2.processStereoInterleaved(dry, bypass = true)
        val settledDryPeak = dry.drop(128).maxOf { abs(it) }
        assertEquals(inPeak, settledDryPeak, 1e-4f)
    }
}
