package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class FindMyAndWhistleDiagnosticsTest {
    @Test
    fun `rssi tracker rejects multipath outlier spike and reports confidence interval`() {
        val tracker = RssiProximityTracker(windowMs = 10_000L, outlierThresholdDb = 12.0f)
        tracker.recordSample(-55, 1_000L)
        tracker.recordSample(-56, 1_500L)
        tracker.recordSample(-54, 2_000L)
        // Sudden -96 dBm multipath drop -> must be rejected as outlier
        tracker.recordSample(-96, 2_500L)
        tracker.recordSample(-55, 3_000L)

        val est = tracker.estimate(nowMs = 3_500L, sdkInt = 36)
        assertEquals(ProximityZone.NEAR, est.zone)
        assertEquals(4, est.sampleCount)
        assertEquals(1, est.rejectedOutliers)
        assertNotNull(est.minMeters)
        assertNotNull(est.maxMeters)
        assertTrue(est.minMeters!! < est.maxMeters!!)
        assertTrue(est.rangingApiSupported)

        // Stale window -> UNAVAILABLE
        val stale = tracker.estimate(nowMs = 20_000L, sdkInt = 35)
        assertEquals(ProximityZone.UNAVAILABLE, stale.zone)
        assertFalse(stale.rangingApiSupported)
    }

    @Test
    fun `find case gate disables ring button unless verified case command exists`() {
        val unverified = FindMyCapabilityGate.evaluateCaseSounder(hasVerifiedCaseCommand = false)
        assertEquals(CaseSounderAvailability.TELEMETRY_ONLY, unverified.availability)
        assertFalse(unverified.buttonEnabled)
        assertTrue(unverified.reason.contains("never fakes", ignoreCase = true))

        val verified = FindMyCapabilityGate.evaluateCaseSounder(hasVerifiedCaseCommand = true)
        assertEquals(CaseSounderAvailability.ALLOWLISTED_COMMAND_READY, verified.availability)
        assertTrue(verified.buttonEnabled)
    }

    @Test
    fun `whistle detector confirms 4500 Hz narrowband squeal with negative notch only`() {
        val sr = 48_000
        val squeal = FloatArray(1024) { i ->
            (0.45 * sin(2.0 * PI * 4500.0 * i / sr)).toFloat()
        }
        val detected = WhistleDiagnosticEngine.detectNarrowbandOscillation(squeal, sr)
        assertTrue(detected.confirmedOscillation)
        assertEquals(4500, detected.peakFrequencyHz)
        assertTrue(detected.suggestedNotchGainDb < 0f)

        // Broadband / low-frequency mix -> not narrowband high-frequency squeal
        val normalAudio = FloatArray(1024) { i ->
            (0.30 * sin(2.0 * PI * 220.0 * i / sr) + 0.25 * sin(2.0 * PI * 880.0 * i / sr)).toFloat()
        }
        val clean = WhistleDiagnosticEngine.detectNarrowbandOscillation(normalAudio, sr)
        assertFalse(clean.confirmedOscillation)
        assertNull(clean.peakFrequencyHz)
        assertEquals(0f, clean.suggestedNotchGainDb, 1e-6f)

        val isolated = WhistleDiagnosticEngine.isolateAll()
        assertTrue(isolated.emergencyMuted)
        assertTrue(isolated.micLoopMuted)
        assertTrue(isolated.transparencyDisabled)
        assertTrue(isolated.noiseCompDisabled)
        assertTrue(isolated.eqBypassed)
        assertTrue(isolated.bassBoostBypassed)
    }
}
