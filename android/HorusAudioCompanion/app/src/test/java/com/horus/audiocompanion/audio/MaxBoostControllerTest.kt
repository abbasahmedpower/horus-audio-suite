package com.horus.audiocompanion.audio

import com.horus.audiocompanion.audio.boost.BoostPolicyTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MaxBoostControllerTest {
    @Test
    fun sliderPercentToGainDb_mapsBoundsAccurately() {
        assertEquals(0.0f, MaxBoostMath.sliderPercentToGainDb(-10), 1e-5f)
        assertEquals(0.0f, MaxBoostMath.sliderPercentToGainDb(0), 1e-5f)
        assertEquals(60.0f, MaxBoostMath.sliderPercentToGainDb(50), 1e-5f)
        assertEquals(120.0f, MaxBoostMath.sliderPercentToGainDb(100), 1e-5f)
        assertEquals(120.0f, MaxBoostMath.sliderPercentToGainDb(250), 1e-5f)
    }

    @Test
    fun systemVolumePercent_respectsMinMaxStepBounds() {
        assertEquals(0, MaxBoostMath.computeSystemVolumePercent(0, 0, 15))
        assertEquals(100, MaxBoostMath.computeSystemVolumePercent(15, 0, 15))
        assertEquals(53, MaxBoostMath.computeSystemVolumePercent(8, 0, 15))
        // Non-zero min step (e.g., Android API 28+ minStep = 1)
        assertEquals(0, MaxBoostMath.computeSystemVolumePercent(1, 1, 15))
        assertEquals(100, MaxBoostMath.computeSystemVolumePercent(15, 1, 15))
        // Degenerate fixed bounds never divide by zero
        assertEquals(100, MaxBoostMath.computeSystemVolumePercent(5, 5, 5))
    }

    @Test
    fun percentToStreamStep_clampsWithinStreamRange() {
        assertEquals(0, MaxBoostMath.percentToStreamStep(-5, 0, 15))
        assertEquals(0, MaxBoostMath.percentToStreamStep(0, 0, 15))
        assertEquals(8, MaxBoostMath.percentToStreamStep(50, 0, 15))
        assertEquals(15, MaxBoostMath.percentToStreamStep(100, 0, 15))
        assertEquals(15, MaxBoostMath.percentToStreamStep(140, 0, 15))
        assertEquals(1, MaxBoostMath.percentToStreamStep(0, 1, 15))
    }

    @Test
    fun softwarePcmProcessor_appliesMaxBoostWithLimiterProtection() {
        val processor = SoftwarePcmProcessor(sampleRate = 48000, limiterCeilingDb = MaxBoostMath.LIMITER_CEILING_DB)
        processor.updateFilters(
            bandsDb = FloatArray(10) { 0f },
            preampDb = 0f,
            digitalGainDb = MaxBoostMath.sliderPercentToGainDb(100), // +12 dB
        )
        // Drive a loud 0.5 amplitude stereo buffer: +12 dB would exceed 1.0 without limiter
        val samples = FloatArray(512) { 0.5f }
        processor.processStereoInterleaved(samples)
        val peak = samples.maxOf { kotlin.math.abs(it) }
        assertTrue("Expected finite bounded peak <= 1.0, got $peak", peak.isFinite() && peak <= 1.0f)
        assertTrue("Expected noticeable boost > 0.5, got $peak", peak > 0.55f)
    }

    @Test
    fun sliderPercentToGainDb_respectsPolicyTierCeiling() {
        assertEquals(24.0f, MaxBoostMath.sliderPercentToGainDb(100, BoostPolicyTier.DEFAULT_SAFE), 1e-5f)
        assertEquals(64.0f, MaxBoostMath.sliderPercentToGainDb(100, BoostPolicyTier.EXTENDED), 1e-5f)
        assertEquals(120.0f, MaxBoostMath.sliderPercentToGainDb(100, BoostPolicyTier.LAB), 1e-5f)
    }
}
