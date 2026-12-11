package com.horus.audiocompanion.audio

import com.horus.audiocompanion.audio.anc.CrossCorrelationDelayEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class Wp6NoiseCompensationTest {
    @Test
    fun ambientMapping_respectsQuietFloorAndHardCeiling() {
        val proc = NoiseCompensationProcessor()
        assertEquals(0.0f, proc.mapAmbientToLiftDb(-80.0f), 1e-4f)
        assertEquals(0.0f, proc.mapAmbientToLiftDb(-55.0f), 1e-4f)
        assertEquals(3.0f, proc.mapAmbientToLiftDb(-37.5f), 0.05f)
        assertEquals(NoiseCompensationProcessor.MAX_LIFT_DB, proc.mapAmbientToLiftDb(-10.0f), 1e-4f)
        assertEquals(0.0f, proc.mapAmbientToLiftDb(Float.NaN), 1e-4f)
    }

    @Test
    fun attackReleaseAndInstantBypass_behaveDeterministically() {
        val proc = NoiseCompensationProcessor(sampleRateHz = 48_000, attackMs = 50f, releaseMs = 200f)
        val loudSpeech = FloatArray(1024) { i ->
            (0.25f * sin(2.0 * PI * 1500.0 * i / 48_000.0)).toFloat()
        }
        repeat(10) { proc.observeAmbientBlock(loudSpeech) }
        assertTrue("Expected positive smoothed lift in noisy environment", proc.smoothedLiftDb > 1.0f)

        // Instant off on route change or mic loss
        proc.instantBypass(NoiseCompensationBypassReason.ROUTE_CHANGED)
        assertEquals(0.0f, proc.smoothedLiftDb, 1e-5f)
        assertEquals(NoiseCompensationBypassReason.ROUTE_CHANGED, proc.activeBypassReason)

        proc.observeAmbientBlock(loudSpeech)
        assertTrue(proc.smoothedLiftDb > 0.0f)
        proc.instantBypass(NoiseCompensationBypassReason.MIC_LOST)
        assertEquals(0.0f, proc.smoothedLiftDb, 1e-5f)
        assertEquals(NoiseCompensationBypassReason.MIC_LOST, proc.activeBypassReason)
    }

    @Test
    fun playbackLimiter_enforcesMinus1DbtpCeilingDuringCompensation() {
        val proc = NoiseCompensationProcessor(sampleRateHz = 48_000, attackMs = 10f, releaseMs = 100f)
        val loudAmbient = FloatArray(2048) { i ->
            (0.4f * sin(2.0 * PI * 1800.0 * i / 48_000.0)).toFloat()
        }
        repeat(15) { proc.observeAmbientBlock(loudAmbient) }
        assertTrue(proc.smoothedLiftDb > 2.0f)

        val pcm = FloatArray(1024) { i ->
            (0.85f * sin(2.0 * PI * 2200.0 * i / 48_000.0)).toFloat()
        }
        val limited = proc.processPlaybackInPlace(pcm)
        assertTrue("Expected limiter engagement when hot signal boosted", limited > 0)
        for (sample in pcm) {
            assertTrue("Exceeded -1.0 dBTP ceiling: $sample", abs(sample) <= NoiseCompensationProcessor.LIMITER_CEILING_LINEAR + 1e-5f)
        }
    }

    @Test
    fun latencyLabCrossCorrelation_toleratesDcOffsetOnRecordedLoopback() {
        val sr = 48_000
        val pulse = CrossCorrelationDelayEstimator.generateProbePulse(sr, 2048, 0.35f)
        val emitOffset = 4_800
        val trueLag = 1_440 // 30.0 ms
        val recorded = FloatArray(sr) { 0.12f } // strong mic DC offset
        for (i in pulse.indices) {
            recorded[emitOffset + trueLag + i] += pulse[i] * 0.25f
        }
        val est = CrossCorrelationDelayEstimator.estimateLag(pulse, recorded, emitOffset, sr)
        assertTrue(est.valid)
        assertEquals(trueLag, est.lagSamples)
        assertTrue(est.correlationPeak > 0.90f)
    }
}
