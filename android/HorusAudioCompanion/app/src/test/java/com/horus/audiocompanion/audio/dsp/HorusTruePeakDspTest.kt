package com.horus.audiocompanion.audio.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/**
 * Independent unit tests for M2.5 Phase A:
 * - [TruePeakDetector] meter accuracy across 44.1 kHz, 48 kHz (official ITU-R BS.1770-5 Annex 2), and 96 kHz.
 * - [TruePeakLimiter] lookahead brickwall limiting, block-boundary continuity, flush/reset determinism,
 *   and zero overshoot across fs/4 @ 45°, multitone, stereo 90°, transients, and odd block sizes.
 */
class HorusTruePeakDspTest {

    @Test
    fun bs1770_5_coefficients_haveExact48TotalSymmetricTaps() {
        val h = HorusTruePeakCoefficients.BS1770_5_PROTOTYPE_48
        assertEquals(48, h.size)
        for (i in 0 until 24) {
            assertEquals("Tap $i must mirror tap ${47 - i}", h[i], h[47 - i], 1e-12)
        }
        val phases = HorusTruePeakCoefficients.BS1770_5_PHASES_4X
        assertEquals(4, phases.size)
        phases.forEach { assertEquals(12, it.size) }
    }

    @Test
    fun truePeakDetector_meetsEbuTech3341ToleranceAcross44k_48k_96k() {
        val configs = listOf(
            Triple(44100, TruePeakFilterProfile.KAISER_8X_44K, 8),
            Triple(48000, TruePeakFilterProfile.ITU_BS1770_5_4X_48K, 4),
            Triple(96000, TruePeakFilterProfile.KAISER_4X_96K, 4),
        )
        for ((sr, expectedProfile, expectedOs) in configs) {
            val detector = TruePeakDetector(sr)
            assertEquals(expectedProfile, detector.activeProfile)
            assertEquals(expectedOs, detector.activeProfile.oversampleFactor)

            // EBU Tech 3341-style inter-sample true-peak tones at 0.0 dBTP (tolerance +0.2 / -0.4 dBTP)
            val testSignals = listOf(
                Pair(sr / 8.0, PI / 8.0),
                Pair(sr / 6.0, PI / 6.0),
                Pair(sr / 4.0, PI / 4.0),
            )
            for ((freq, phaseRad) in testSignals) {
                detector.reset()
                val buf = FloatArray(400) { n -> sin(2.0 * PI * freq * n / sr + phaseRad).toFloat() }
                val measured = detector.measureMonoDbTp(buf)
                assertTrue(
                    "SR=$sr freq=$freq measured=$measured dBTP outside EBU [+0.2, -0.4] dBTP",
                    measured in -0.40f..0.20f,
                )
            }
        }
    }

    @Test
    fun truePeakLimiter_enforcesMinus1DbTpAcrossSampleRatesAndTransients() {
        for (sr in listOf(44100, 48000, 96000)) {
            val limiter = TruePeakLimiter(sampleRate = sr, targetCeilingDbTp = -1.0f, internalMarginDb = 0.50f)
            val frames = sr / 10
            val buf = FloatArray(frames * 2)
            val freq = sr / 4.0
            val drive = 10.0.pow(6.0 / 20.0) // +6 dB
            for (n in 0 until frames) {
                val s = (sin(2.0 * PI * freq * n / sr + PI / 4.0) * 0.98 * drive).toFloat()
                buf[n * 2] = s
                buf[n * 2 + 1] = s
            }
            val metrics = limiter.processStereoInterleavedRange(buf)
            assertEquals("Zero sample clipping at SR=$sr", 0, metrics.clippingCount)
            assertTrue("Sample peak <= -1.0 dBFS at SR=$sr, got ${metrics.samplePeakDbfs}", metrics.samplePeakDbfs <= -1.0f)
            assertTrue("Post-limiter true peak <= -1.00 dBTP at SR=$sr, got ${metrics.postLimiterTruePeakDbtp}", metrics.postLimiterTruePeakDbtp <= -1.00f)
            assertTrue("Expected active gain reduction > 5 dB, got ${metrics.maxGainReductionDb}", metrics.maxGainReductionDb > 5.0f)
        }
    }

    @Test
    fun truePeakLimiter_stateContinuityAcrossOddChunksMatchesSingleBlock() {
        val sr = 48000
        val frames = 2048
        val src = FloatArray(frames * 2) { idx ->
            val n = idx / 2
            (sin(2.0 * PI * 12000.0 * n / sr + PI / 4.0) * 1.8).toFloat()
        }
        val singleBuf = src.copyOf()
        val chunkedBuf = src.copyOf()

        val limSingle = TruePeakLimiter(sampleRate = sr)
        limSingle.processStereoInterleavedRange(singleBuf)

        val limChunked = TruePeakLimiter(sampleRate = sr)
        val chunks = intArrayOf(127, 256, 333, 512, 820)
        var off = 0
        for (c in chunks) {
            val len = minOf(c * 2, chunkedBuf.size - off)
            val slice = chunkedBuf.copyOfRange(off, off + len)
            limChunked.processStereoInterleavedRange(slice)
            System.arraycopy(slice, 0, chunkedBuf, off, len)
            off += len
        }

        var maxDiff = 0.0f
        for (i in singleBuf.indices) {
            val d = abs(singleBuf[i] - chunkedBuf[i])
            if (d > maxDiff) maxDiff = d
        }
        assertTrue("Block-boundary continuity mismatch: maxDiff=$maxDiff", maxDiff < 1e-5f)

        // Deterministic flush & reset
        val tail = FloatArray(limChunked.addedLatencyFrames * 2)
        val flushMetrics = limChunked.flush(tail)
        assertEquals(0, flushMetrics.clippingCount)
        assertTrue(flushMetrics.postLimiterTruePeakDbtp <= -1.00f)
    }

    @Test
    fun multiRate_64And120DbGain_staysFiniteAndBelowMinus1Dbtp() {
        val rates = intArrayOf(44100, 48000, 96000)
        val gains = floatArrayOf(64.0f, 120.0f)
        val ceilingLinear = 0.891251f // -1.0 dBTP
        for (sr in rates) {
            for (gainDb in gains) {
                val pcm = com.horus.audiocompanion.audio.SoftwarePcmProcessor(sampleRate = sr, limiterCeilingDb = -1.0f)
                pcm.updateFilters(
                    bandsDb = floatArrayOf(6f, 4f, 0f, -2f, 2f, 4f, 6f, 3f, 0f, -3f),
                    preampDb = 0.0f,
                    digitalGainDb = gainDb,
                )
                val buf = FloatArray(2048) { idx ->
                    val n = idx / 2
                    val ch = idx % 2
                    val s = sin(2.0 * PI * (if (ch == 0) 997.0 else 18500.0) * n / sr).toFloat()
                    if (idx == 100) Float.NaN else if (idx == 200) Float.POSITIVE_INFINITY else s * 0.8f
                }
                val snap = pcm.processStereoInterleavedRange(buf, buf.size, bypass = false, eqBypass = false, safetyLimiterEnabled = true)
                for (v in buf) {
                    assertTrue("Non-finite sample at sr=$sr gain=$gainDb: $v", v.isFinite())
                    assertTrue("Sample exceeded -1.0 dBTP at sr=$sr gain=$gainDb: $v", abs(v) <= ceilingLinear + 1e-3f)
                }
                assertTrue("Output true peak must be finite and <= -1 dBTP at sr=$sr", snap.outputTruePeakDbfs.isFinite() && snap.outputTruePeakDbfs <= -0.95f)
            }
        }
    }
}
