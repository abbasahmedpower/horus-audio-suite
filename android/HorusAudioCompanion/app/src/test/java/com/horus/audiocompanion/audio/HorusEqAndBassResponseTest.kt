package com.horus.audiocompanion.audio

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class HorusEqAndBassResponseTest {
    private fun measureRmsDb(samples: FloatArray, skipInitialSamples: Int = 1024): Double {
        var sumSq = 0.0
        var count = 0
        for (i in skipInitialSamples until samples.size) {
            val v = samples[i].toDouble()
            sumSq += v * v
            count++
        }
        val rms = sqrt((sumSq / count.coerceAtLeast(1)).coerceAtLeast(1e-18))
        return 20.0 * log10(rms)
    }

    private fun generateStereoSine(freqHz: Double, amplitude: Float = 0.2f, frames: Int = 4096, sr: Int = 48000): FloatArray =
        FloatArray(frames * 2) { idx ->
            val n = idx / 2
            (sin(2.0 * PI * freqHz * n / sr) * amplitude).toFloat()
        }

    @Test
    fun bassBoostAndLowBands_measurablyIncrease60HzEnergyWithoutClipping() {
        val sr = 48000
        val flatPcm = SoftwarePcmProcessor(sampleRate = sr, limiterCeilingDb = -1.0f)
        flatPcm.updateFilters(FloatArray(10) { 0f }, preampDb = 0f, digitalGainDb = 0f)
        val flatBuf = generateStereoSine(62.0, amplitude = 0.15f, sr = sr)
        flatPcm.processStereoInterleavedRange(flatBuf, flatBuf.size, bypass = false, eqBypass = false, safetyLimiterEnabled = true)
        val flatDb = measureRmsDb(flatBuf)

        val bassPcm = SoftwarePcmProcessor(sampleRate = sr, limiterCeilingDb = -1.0f)
        val bassBands = floatArrayOf(10f, 10f, 4f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        bassPcm.updateFilters(bassBands, preampDb = 0f, digitalGainDb = 0f)
        val bassBuf = generateStereoSine(62.0, amplitude = 0.15f, sr = sr)
        bassPcm.processStereoInterleavedRange(bassBuf, bassBuf.size, bypass = false, eqBypass = false, safetyLimiterEnabled = true)
        val bassDb = measureRmsDb(bassBuf)

        val deltaDb = bassDb - flatDb
        assertTrue("Expected >= +6.0 dB low-frequency boost at 62 Hz, got $deltaDb dB", deltaDb >= 6.0)
        val peak = bassBuf.maxOf { abs(it) }
        assertTrue("Expected finite bounded peak <= 0.892, got $peak", peak.isFinite() && peak <= 0.892f)
    }

    @Test
    fun highFrequencyCut_measurablyAttenuates8kHzEnergy() {
        val sr = 48000
        val flatPcm = SoftwarePcmProcessor(sampleRate = sr, limiterCeilingDb = -1.0f)
        flatPcm.updateFilters(FloatArray(10) { 0f }, preampDb = 0f, digitalGainDb = 0f)
        val flatBuf = generateStereoSine(8000.0, amplitude = 0.25f, sr = sr)
        flatPcm.processStereoInterleavedRange(flatBuf, flatBuf.size, bypass = false, eqBypass = false, safetyLimiterEnabled = true)
        val flatDb = measureRmsDb(flatBuf)

        val cutPcm = SoftwarePcmProcessor(sampleRate = sr, limiterCeilingDb = -1.0f)
        val cutBands = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, -12f, -6f)
        cutPcm.updateFilters(cutBands, preampDb = 0f, digitalGainDb = 0f)
        val cutBuf = generateStereoSine(8000.0, amplitude = 0.25f, sr = sr)
        cutPcm.processStereoInterleavedRange(cutBuf, cutBuf.size, bypass = false, eqBypass = false, safetyLimiterEnabled = true)
        val cutDb = measureRmsDb(cutBuf)

        val deltaDb = cutDb - flatDb
        assertTrue("Expected <= -6.0 dB attenuation at 8 kHz, got $deltaDb dB", deltaDb <= -6.0)
    }
}
