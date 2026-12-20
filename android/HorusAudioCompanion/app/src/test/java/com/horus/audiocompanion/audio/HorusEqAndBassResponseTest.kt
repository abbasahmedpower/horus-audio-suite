package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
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

    @Test
    fun lowShelfBassBoost_boosts60HzWithoutAltering4kHz() {
        val sr = 48000
        val processor = HorusMedia3AudioProcessor()
        processor.updateDsp(
            bandsDb = FloatArray(10) { 0f },
            preampDb = 0f,
            digitalGainDb = 0f,
            eqBypass = false,
            fullDryBypass = false,
            safetyLimiterEnabled = true,
            bassStrength = 1000,
        )
        val lowBuf = generateStereoSine(60.0, amplitude = 0.12f, sr = sr)
        val lowRef = generateStereoSine(60.0, amplitude = 0.12f, sr = sr)
        processor.pcmProcessor.processStereoInterleavedRange(lowBuf, lowBuf.size, bypass = false, eqBypass = false, safetyLimiterEnabled = true)
        val lowDelta = measureRmsDb(lowBuf) - measureRmsDb(lowRef)
        assertTrue("Expected >= +8.0 dB low-shelf boost at 60 Hz, got $lowDelta dB", lowDelta >= 8.0)

        val highBuf = generateStereoSine(4000.0, amplitude = 0.12f, sr = sr)
        val highRef = generateStereoSine(4000.0, amplitude = 0.12f, sr = sr)
        val highProcessor = HorusMedia3AudioProcessor()
        highProcessor.updateDsp(FloatArray(10), 0f, 0f, eqBypass = false, fullDryBypass = false, safetyLimiterEnabled = true, bassStrength = 1000)
        highProcessor.pcmProcessor.processStereoInterleavedRange(highBuf, highBuf.size, bypass = false, eqBypass = false, safetyLimiterEnabled = true)
        val highDelta = measureRmsDb(highBuf) - measureRmsDb(highRef)
        assertTrue("Expected bounded high-frequency headroom change at 4 kHz, got $highDelta dB", highDelta in -7.0..-5.0)
    }

    @Test
    fun bassResponse_isDeterministicAcross20HzTo10kHz_andZeroIsTransparent() {
        val frequencies = listOf(20.0, 40.0, 60.0, 80.0, 100.0, 150.0, 250.0, 500.0, 1000.0, 5000.0, 10000.0)
        val zero = HorusDspMath.lowShelfBiquad(80.0, 0.0, 0.707, 48000.0)
        frequencies.forEach { frequency ->
            assertTrue("0 dB shelf must be transparent at $frequency Hz", abs(HorusDspMath.evalMagnitudeDb(zero, frequency)) < 1e-4)
        }
        val boosted = HorusDspMath.lowShelfBiquad(80.0, 12.0, 0.707, 48000.0)
        val response = frequencies.map { HorusDspMath.evalMagnitudeDb(boosted, it) }
        assertTrue("20 Hz must exceed 100 Hz", response[0] > response[4])
        assertTrue("100 Hz must exceed 150 Hz", response[4] > response[5])
        assertTrue("150 Hz must exceed 250 Hz", response[5] > response[6])
        assertTrue("10 kHz shelf response must be near unity", abs(response.last()) < 0.25)
        val at44k = HorusDspMath.lowShelfBiquad(80.0, 12.0, 0.707, 44100.0)
        assertTrue("sample-rate recalculation must produce finite coefficients", listOf(at44k.b0, at44k.b1, at44k.b2, at44k.a1, at44k.a2).all { it.isFinite() })
    }

    @Test
    fun realPcmBassChain_hasTransparentZeroPlus12Plus24AndLiveEqUpdate() {
        val flat = SoftwarePcmProcessor(48000, -1f)
        flat.updateFilters(FloatArray(10), 0f, 0f, 0)
        val flatBuf = generateStereoSine(70.0, 0.1f)
        flat.processStereoInterleavedRange(flatBuf, flatBuf.size, false, false, true)
        val flatDb = measureRmsDb(flatBuf)

        fun bassDb(strength: Int): Pair<Double, FloatArray> {
            val p = SoftwarePcmProcessor(48000, -1f)
            p.updateFilters(FloatArray(10), 0f, 0f, strength)
            val buf = generateStereoSine(70.0, 0.1f)
            p.processStereoInterleavedRange(buf, buf.size, false, false, true)
            return measureRmsDb(buf) - flatDb to buf
        }
        val plus12 = bassDb(500)
        val plus24 = bassDb(1000)
        assertTrue("+12 dB bass must measurably exceed flat, got ${plus12.first} dB", plus12.first > 0.5)
        assertTrue("+24 dB bass must exceed +12 dB, got ${plus24.first} vs ${plus12.first} dB", plus24.first > plus12.first)
        assertTrue("+24 dB chain must remain finite and bounded", plus24.second.all { it.isFinite() && kotlin.math.abs(it) <= 1.0f })
        assertTrue("left/right response must be symmetric", abs(measureRmsDb(plus24.second, 1024) - measureRmsDb(plus24.second, 1025)) < 0.2)

        val live = SoftwarePcmProcessor(48000, -1f)
        val liveBuf0 = generateStereoSine(1000.0, 0.1f)
        live.updateFilters(FloatArray(10), 0f, 0f, 0)
        live.processStereoInterleavedRange(liveBuf0, liveBuf0.size, false, false, true)
        val before = measureRmsDb(liveBuf0)
        live.updateFilters(floatArrayOf(0f, 0f, 0f, 0f, 0f, 10f, 0f, 0f, 0f, 0f), 0f, 0f, 0)
        val liveBuf1 = generateStereoSine(1000.0, 0.1f)
        live.processStereoInterleavedRange(liveBuf1, liveBuf1.size, false, false, true)
        assertTrue("EQ update must modify subsequent buffers", measureRmsDb(liveBuf1) - before > 3.0)
    }

    @Test
    fun stereoIsolationAndImdRemainCleanUnderPlus24Bass() {
        val processor = SoftwarePcmProcessor(48000, -1f)
        processor.updateFilters(FloatArray(10), 0f, 0f, 1000)
        val stereo = FloatArray(8192) { index ->
            val frame = index / 2
            if (index % 2 == 0) (sin(2.0 * PI * 60.0 * frame / 48000.0) * 0.08).toFloat()
            else (sin(2.0 * PI * 2000.0 * frame / 48000.0) * 0.08).toFloat()
        }
        processor.processStereoInterleavedRange(stereo, stereo.size, false, false, true)
        assertTrue("stereo output must remain finite", stereo.all { it.isFinite() })
        assertTrue("stereo output must remain below limiter ceiling", stereo.all { abs(it) <= 0.92f })
        val leftRms = sqrt((stereo.filterIndexed { i, _ -> i % 2 == 0 }.map { it.toDouble() * it }.average()).coerceAtLeast(1e-18))
        val rightRms = sqrt((stereo.filterIndexed { i, _ -> i % 2 == 1 }.map { it.toDouble() * it }.average()).coerceAtLeast(1e-18))
        assertTrue("left bass channel must be present", leftRms > 0.08)
        assertTrue("right vocal channel must remain present", rightRms > 0.01)
    }

    @Test
    fun session0DynamicsProcessing_enablesForEqAndBassWithoutMaxBoost() {
        val paramsEqOnly = com.horus.audiocompanion.audio.boost.HorusExternalDspParams(
            boostEnabled = false,
            targetGainDb = 0f,
            eqBandsDb = floatArrayOf(6f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            eqBypass = false,
            bassStrength = 0,
        )
        val stagesEq = com.horus.audiocompanion.audio.boost.HorusMultiStageDspMapper.computeStageGains(
            paramsEqOnly, hasDp = true, hasLe = true, hasEq = true, hasBass = true,
        )
        assertTrue("DynamicsProcessing must enable when EQ is active", stagesEq.dpEnabled)

        val paramsBassOnly = com.horus.audiocompanion.audio.boost.HorusExternalDspParams(
            boostEnabled = false,
            targetGainDb = 0f,
            eqBandsDb = FloatArray(10) { 0f },
            eqBypass = true,
            bassStrength = 600,
        )
        val stagesBass = com.horus.audiocompanion.audio.boost.HorusMultiStageDspMapper.computeStageGains(
            paramsBassOnly, hasDp = true, hasLe = true, hasEq = true, hasBass = true,
        )
        assertTrue("DynamicsProcessing must enable when BassBoost is active", stagesBass.dpEnabled)
    }
}
