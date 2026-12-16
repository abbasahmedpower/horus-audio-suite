package com.horus.audiocompanion.audio.anc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Phase 3 Commit 1 (P0 / A3) deterministic JVM unit tests for [CrossCorrelationDelayEstimator]:
 * - Known synthetic delays (40 ms, 120 ms, 240 ms)
 * - Sub-sample fractional delay estimation via 3-point parabolic interpolation
 * - Robust statistics (median, MAD, IQR, CI95, sample-clock drift PPM)
 * - Rejection of multipath ambiguity, clipping, silence, and low-SNR noise-only captures
 * - Minimum-sample gating for P95 (UNVERIFIED / PRELIMINARY / VERIFIED)
 * - Strict measurement identity & JSON codec round-trip
 */
class HorusLoopbackP0Test {

    @Test
    fun syntheticDelays_40ms_120ms_240ms_estimatedAccurately() {
        val sr = 48_000
        val pulse = CrossCorrelationDelayEstimator.generateProbePulse(sr, pulseLengthSamples = 512)
        val emitOffset = 2_400

        for (targetMs in listOf(40.0, 120.0, 240.0)) {
            val lagSamples = (sr * targetMs / 1000.0).toInt()
            val recorded = FloatArray((sr * 0.45).toInt())
            for (i in pulse.indices) {
                recorded[emitOffset + lagSamples + i] = pulse[i] * 0.5f
            }
            val est = CrossCorrelationDelayEstimator.estimateLag(
                referencePulse = pulse,
                recorded = recorded,
                emitOffsetSamples = emitOffset,
                sampleRateHz = sr,
                minLagSamples = 1,
                maxLagSamples = (sr * 0.35).toInt(),
            )
            assertTrue("Expected valid estimate for $targetMs ms, got ${est.rejectionReason}", est.valid)
            assertEquals(lagSamples, est.lagSamples)
            assertEquals(targetMs.toFloat(), est.roundTripMs!!, 0.05f)
            assertTrue("Expected strong PSR > 3.0, got ${est.peakToSidelobeRatio}", est.peakToSidelobeRatio > 3.0f)
            assertEquals(LoopbackRejectionReason.NONE, est.rejectionReason)
        }
    }

    @Test
    fun fractionalSampleDelay_parabolicInterpolationImprovesSubSampleAccuracy() {
        val sr = 48_000
        val n = 512
        val trueDelaySamples = 1_920.38 // 40.0079 ms (fractional +0.38 sample)
        val emitOffset = 1_000

        // Synthesize continuous chirp evaluated at exact t and at t - trueDelaySamples/sr
        fun chirpAt(samplePos: Double): Float {
            if (samplePos < 0.0 || samplePos > (n - 1).toDouble()) return 0.0f
            val durationSec = n.toDouble() / sr.toDouble()
            val t = samplePos / sr.toDouble()
            val phase = 2.0 * PI * (800.0 * t + 0.5 * (4800.0 - 800.0) * t * t / durationSec)
            val hann = 0.5 * (1.0 - cos(2.0 * PI * samplePos / (n - 1).toDouble()))
            return (0.125 * hann * sin(phase)).toFloat()
        }

        val ref = FloatArray(n) { i -> chirpAt(i.toDouble()) }
        val recorded = FloatArray(6_000) { idx ->
            val rel = idx.toDouble() - emitOffset.toDouble() - trueDelaySamples
            chirpAt(rel) * 0.6f
        }

        val est = CrossCorrelationDelayEstimator.estimateLag(
            referencePulse = ref,
            recorded = recorded,
            emitOffsetSamples = emitOffset,
            sampleRateHz = sr,
            minLagSamples = 1,
            maxLagSamples = 3_000,
        )
        assertTrue(est.valid)
        assertNotNull(est.fractionalLagSamples)
        assertTrue(
            "Fractional lag ${est.fractionalLagSamples} should be within 0.15 samples of $trueDelaySamples",
            abs(est.fractionalLagSamples!! - trueDelaySamples) < 0.15,
        )
    }

    @Test
    fun multipathAmbiguity_clipping_silence_andNoiseOnly_areExplicitlyRejected() {
        val sr = 48_000
        val pulse = CrossCorrelationDelayEstimator.generateProbePulse(sr, pulseLengthSamples = 512)
        val emitOffset = 1_000

        // 1. Silence
        val silent = CrossCorrelationDelayEstimator.estimateLag(pulse, FloatArray(16_000), emitOffset, sr, maxLagSamples = 10_000)
        assertFalse(silent.valid)
        assertEquals(LoopbackRejectionReason.SILENCE, silent.rejectionReason)

        // 2. Clipping
        val clipped = FloatArray(16_000)
        for (i in pulse.indices) {
            clipped[emitOffset + 2400 + i] = (pulse[i] * 20.0f).coerceIn(-1.0f, 1.0f)
        }
        val clipRes = CrossCorrelationDelayEstimator.estimateLag(pulse, clipped, emitOffset, sr, maxLagSamples = 10_000)
        assertFalse(clipRes.valid)
        assertEquals(LoopbackRejectionReason.CLIPPING_DETECTED, clipRes.rejectionReason)
        assertTrue(clipRes.clippedSampleCount > 0)

        // 3. Multipath ambiguity (two equal-energy echoes separated by 1200 samples)
        val multi = FloatArray(16_000)
        for (i in pulse.indices) {
            multi[emitOffset + 2000 + i] += pulse[i] * 0.50f
            multi[emitOffset + 3200 + i] += pulse[i] * 0.49f
        }
        val multiRes = CrossCorrelationDelayEstimator.estimateLag(pulse, multi, emitOffset, sr, maxLagSamples = 10_000)
        assertFalse("Multipath equal-echo capture must be rejected", multiRes.valid)
        assertEquals(LoopbackRejectionReason.MULTIPATH_AMBIGUITY, multiRes.rejectionReason)
        assertTrue(multiRes.secondPeakRatio >= CrossCorrelationDelayEstimator.MAX_MULTIPATH_SECOND_PEAK_RATIO)

        // 4. Noise-only (deterministic PRNG white noise)
        val rng = Random(42L)
        val noise = FloatArray(16_000) { ((rng.nextFloat() * 2f - 1f) * 0.08f) }
        val noiseRes = CrossCorrelationDelayEstimator.estimateLag(pulse, noise, emitOffset, sr, maxLagSamples = 10_000)
        assertFalse("Pure white noise must be rejected", noiseRes.valid)
        assertEquals(LoopbackRejectionReason.LOW_SNR_OR_NOISE_ONLY, noiseRes.rejectionReason)
    }

    @Test
    fun multiPulseStatistics_enforcesP95Gating_computesMadIqrAndClockDriftPpm() {
        // 2 valid trials -> P95 MUST be UNVERIFIED (null)
        val twoTrials = listOf(
            ImpulseDelayEstimate(lagSamples = 4800, roundTripMs = 100.0f, correlationPeak = 0.85f, valid = true),
            ImpulseDelayEstimate(lagSamples = 4848, roundTripMs = 101.0f, correlationPeak = 0.84f, valid = true),
            ImpulseDelayEstimate(lagSamples = null, roundTripMs = null, correlationPeak = 0.05f, valid = false),
        )
        val agg2 = CrossCorrelationDelayEstimator.aggregateMultiPulseTrials(twoTrials)
        assertEquals(2, agg2.validTrials)
        assertEquals(1, agg2.rejectedTrials)
        assertEquals(PercentileConfidenceStatus.UNVERIFIED, agg2.p95Status)
        assertNull("P95 must stay null with < 3 valid trials", agg2.p95RoundTripMs)

        // 3 valid trials -> PRELIMINARY
        val threeTrials = listOf(
            ImpulseDelayEstimate(4800, 100.0f, 0.85f, true),
            ImpulseDelayEstimate(4824, 100.5f, 0.86f, true),
            ImpulseDelayEstimate(4872, 101.5f, 0.82f, true),
        )
        val agg3 = CrossCorrelationDelayEstimator.aggregateMultiPulseTrials(threeTrials)
        assertEquals(PercentileConfidenceStatus.PRELIMINARY, agg3.p95Status)
        assertNotNull(agg3.p95RoundTripMs)

        // 5 valid trials with synthetic +200 ppm sample-clock drift over 100,000 samples spacing (+20 samples total)
        val offsets = intArrayOf(0, 25_000, 50_000, 75_000, 100_000)
        val fiveTrials = listOf(
            ImpulseDelayEstimate(9600, 200.00f, 0.90f, true, fractionalLagSamples = 9600.0),
            ImpulseDelayEstimate(9605, 200.10f, 0.91f, true, fractionalLagSamples = 9605.0),
            ImpulseDelayEstimate(9610, 200.21f, 0.90f, true, fractionalLagSamples = 9610.0),
            ImpulseDelayEstimate(9615, 200.31f, 0.89f, true, fractionalLagSamples = 9615.0),
            ImpulseDelayEstimate(9620, 200.42f, 0.92f, true, fractionalLagSamples = 9620.0),
        )
        val agg5 = CrossCorrelationDelayEstimator.aggregateMultiPulseTrials(fiveTrials, emitOffsetsSamples = offsets)
        assertEquals(5, agg5.validTrials)
        assertEquals(PercentileConfidenceStatus.VERIFIED, agg5.p95Status)
        assertEquals(200.21f, agg5.medianRoundTripMs!!, 0.01f)
        assertNotNull(agg5.madMs)
        assertNotNull(agg5.iqrMs)
        assertNotNull(agg5.ci95HalfWidthMs)
        assertNotNull(agg5.p95RoundTripMs)
        assertEquals(200.0f, agg5.estimatedClockDriftPpm!!, 1.0f)
    }

    @Test
    fun measurementIdentityAndCodec_preservesExplicitA2dpLoopbackIdentityAndRobustFields() {
        assertEquals(
            "A2DP_SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY",
            LoopbackMeasurementIdentity.forRoute(AudioRouteKind.BLUETOOTH_A2DP),
        )
        val rec = LatencyLabRecord(
            deviceManufacturer = "Xiaomi",
            deviceModel = "23117RA68G",
            androidSdk = 36,
            routeKind = AudioRouteKind.BLUETOOTH_A2DP,
            routeDisplayName = "Redmi Buds 4 Lite (Bluetooth A2DP)",
            measuredRoundTripMs = 212.4f,
            measuredInputBufferMs = 20.0f,
            measuredOutputBufferMs = 45.0f,
            measuredDspBlockMs = 0.5f,
            jitterMs = 2.1f,
            correlationPeak = 0.88f,
            hfpDroppedA2dp = false,
            sampleRateHz = 48_000,
            measuredAtEpochMs = 1_797_000_000_000L,
            verdict = AncFeasibilityVerdict.INFEASIBLE_BLUETOOTH_A2DP_CAUSALITY,
            honestySummary = "A2DP loopback measured",
            trialCount = 5,
            madMs = 1.2f,
            iqrMs = 2.4f,
            p95RoundTripMs = 216.0f,
            p95Status = PercentileConfidenceStatus.VERIFIED,
            estimatedClockDriftPpm = 45.0f,
        )
        val encoded = LatencyLabStoreCodec.encodeMap(mapOf(rec.storageKey to rec))
        val decoded = LatencyLabStoreCodec.decodeMap(encoded)[rec.storageKey]
        assertNotNull(decoded)
        assertEquals(LoopbackMeasurementIdentity.A2DP_SPEAKER_TO_PHONE_MIC, decoded!!.measurementIdentity)
        assertEquals(1.2f, decoded.madMs!!, 0.01f)
        assertEquals(2.4f, decoded.iqrMs!!, 0.01f)
        assertEquals(216.0f, decoded.p95RoundTripMs!!, 0.01f)
        assertEquals(PercentileConfidenceStatus.VERIFIED, decoded.p95Status)
        assertEquals(45.0f, decoded.estimatedClockDriftPpm!!, 0.5f)
        assertEquals("UNVERIFIED", decoded.absoluteSplStatus)
    }
}
