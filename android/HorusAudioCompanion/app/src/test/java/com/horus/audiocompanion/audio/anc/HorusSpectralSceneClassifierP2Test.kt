package com.horus.audiocompanion.audio.anc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/**
 * Phase 5 Commit 1 (P2) deterministic & adversarial JVM tests for [OffThreadSpectralSceneClassifier]:
 * - All 6 spectral scenes from real P1 [EnvironmentBandAnalyzer] frames
 * - Enter/exit hysteresis + dwell-time immunity against boundary flicker
 * - Sustained shift past dwell count -> deterministic transition
 * - NaN/Inf, clipped frames, zero-energy/uninitialized snapshots, reset & teardown reproducibility
 */
class HorusSpectralSceneClassifierP2Test {

    private fun sineFrame(freqHz: Double, sr: Int = 48_000, peak: Float = 0.4f): FloatArray =
        FloatArray(EnvironmentBandAnalyzer.FFT_SIZE) { i ->
            (peak * sin(2.0 * PI * freqHz * i.toDouble() / sr.toDouble())).toFloat()
        }

    private fun snap(
        low: Float = -80f,
        mid: Float = -80f,
        high: Float = -80f,
        ultra: Float = -80f,
        total: Float = -30f,
        frames: Long = 10L,
        clipped: Boolean = false,
        sr: Int = 48_000,
    ) = EnvironmentBandSnapshot(
        sampleRateHz = sr,
        lowBandDbfs = low,
        midBandDbfs = mid,
        highBandDbfs = high,
        ultraHighBandDbfs = ultra,
        totalDbfs = total,
        estimatedNoiseFloorDbfs = total - 3.0f,
        dominantBinHz = 500.0f,
        framesProcessed = frames,
        clippedSampleCount = if (clipped) 4 else 0,
        clippingDetected = clipped,
        absoluteSplStatus = "UNVERIFIED",
    )

    @Test
    fun classifiesAllSixDistinctSyntheticSpectralScenesFromRealP1Analyzer() {
        val sr = 48_000
        val p1 = EnvironmentBandAnalyzer(sampleRateHz = sr)
        val rng = Random(42L)
        val broadband = FloatArray(EnvironmentBandAnalyzer.FFT_SIZE) { (rng.nextFloat() * 2f - 1f) * 0.25f }

        val cases: List<Pair<FloatArray, SpectralScene>> = listOf(
            FloatArray(EnvironmentBandAnalyzer.FFT_SIZE) to SpectralScene.QUIET_OR_IDLE,
            sineFrame(93.75, sr) to SpectralScene.LOW_BAND_RUMBLE,
            sineFrame(1031.25, sr) to SpectralScene.MID_SPEECH_BAND,
            sineFrame(4968.75, sr) to SpectralScene.HIGH_BAND_HISS,
            sineFrame(12_000.0, sr) to SpectralScene.ULTRA_HIGH_HISS,
            broadband to SpectralScene.BROADBAND_BALANCED,
        )

        for ((frame, expected) in cases) {
            p1.reset()
            val clf = OffThreadSpectralSceneClassifier(requiredDwellFrames = 3)
            var last = clf.currentDecision()
            repeat(3) {
                last = clf.classify(p1.analyzeFrame(frame))
            }
            assertEquals("Failed scene for $expected", expected, last.scene)
            assertEquals(SceneStabilityState.STABLE, last.stabilityState)
            assertTrue("Confidence must be in [0,1]", last.confidence in 0.0f..1.0f)
            assertEquals("UNVERIFIED", last.absoluteSplStatus)
        }
    }

    @Test
    fun boundaryFlickerImmunity_preventsChatterAndTransitionsOnlyAfterSustainedDwell() {
        val clf = OffThreadSpectralSceneClassifier(requiredDwellFrames = 3)

        // Lock into LOW_BAND_RUMBLE (low=-20, mid=-35 -> margin 15 dB)
        val lowSnap = snap(low = -20f, mid = -35f, high = -50f, ultra = -60f, total = -19f)
        repeat(3) { clf.classify(lowSnap) }
        assertEquals(SpectralScene.LOW_BAND_RUMBLE, clf.currentDecision().scene)
        assertEquals(SceneStabilityState.STABLE, clf.currentDecision().stabilityState)

        // Hysteresis check: margin drops to 4.5 dB (between exit 3.5 and enter 6.0) -> stays STABLE LOW_BAND_RUMBLE!
        val midHystSnap = snap(low = -20f, mid = -24.5f, high = -50f, ultra = -60f, total = -19f)
        val stayed = clf.classify(midHystSnap)
        assertEquals(SpectralScene.LOW_BAND_RUMBLE, stayed.scene)
        assertEquals(SceneStabilityState.STABLE, stayed.stabilityState)

        // Adversarial boundary flicker: alternate MID_SPEECH_BAND and LOW_BAND_RUMBLE 20 times -> ZERO scene switch!
        val midSnap = snap(low = -40f, mid = -18f, high = -45f, ultra = -55f, total = -18f)
        repeat(20) { i ->
            val d = clf.classify(if (i % 2 == 0) midSnap else lowSnap)
            assertEquals("Boundary flicker caused scene chatter at step $i", SpectralScene.LOW_BAND_RUMBLE, d.scene)
        }

        // Sustained shift past dwell count (3 consecutive midSnap) -> transitions deterministically
        val t1 = clf.classify(midSnap)
        assertEquals(SceneStabilityState.TRANSITIONING, t1.stabilityState)
        assertEquals(SpectralScene.LOW_BAND_RUMBLE, t1.scene)
        val t2 = clf.classify(midSnap)
        assertEquals(SceneStabilityState.TRANSITIONING, t2.stabilityState)
        assertEquals(SpectralScene.LOW_BAND_RUMBLE, t2.scene)
        val t3 = clf.classify(midSnap)
        assertEquals(SceneStabilityState.STABLE, t3.stabilityState)
        assertEquals(SpectralScene.MID_SPEECH_BAND, t3.scene)
    }

    @Test
    fun handlesNanInfClippedInsufficientAndDeterministicResetTeardown() {
        val clf = OffThreadSpectralSceneClassifier(requiredDwellFrames = 2)

        // 0 frames processed -> INSUFFICIENT_SIGNAL
        val insuff = clf.classify(snap(frames = 0L))
        assertEquals(SceneStabilityState.INSUFFICIENT_SIGNAL, insuff.stabilityState)
        assertEquals(0.0f, insuff.confidence, 0.0f)

        // NaN / Inf fields -> CLIPPED_OR_INVALID
        val nanSnap = snap(low = Float.NaN, total = -20f)
        assertEquals(SceneStabilityState.CLIPPED_OR_INVALID, clf.classify(nanSnap).stabilityState)
        val infSnap = snap(total = Float.POSITIVE_INFINITY)
        assertEquals(SceneStabilityState.CLIPPED_OR_INVALID, clf.classify(infSnap).stabilityState)

        // Real clipped frame via P1 analyzer -> CLIPPED_OR_INVALID
        val p1 = EnvironmentBandAnalyzer(48_000)
        val clippedFrame = FloatArray(EnvironmentBandAnalyzer.FFT_SIZE) { 1.0f }
        val p1Clipped = p1.analyzeFrame(clippedFrame)
        assertTrue(p1Clipped.clippingDetected)
        assertEquals(SceneStabilityState.CLIPPED_OR_INVALID, clf.classify(p1Clipped).stabilityState)

        // Teardown / reset clears all prior state deterministically
        val highSnap = snap(low = -50f, mid = -45f, high = -20f, ultra = -55f, total = -20f)
        clf.classify(highSnap)
        clf.classify(highSnap)
        assertEquals(SpectralScene.HIGH_BAND_HISS, clf.currentDecision().scene)
        assertEquals(SceneStabilityState.STABLE, clf.currentDecision().stabilityState)

        clf.teardown()
        clf.teardown() // idempotent
        assertEquals(SceneStabilityState.INSUFFICIENT_SIGNAL, clf.currentDecision().stabilityState)
        assertEquals(SpectralScene.QUIET_OR_IDLE, clf.currentDecision().scene)

        // Replay after reset reproduces exact transitioning -> stable sequence
        val r1 = clf.classify(highSnap)
        assertEquals(SceneStabilityState.TRANSITIONING, r1.stabilityState)
        val r2 = clf.classify(highSnap)
        assertEquals(SceneStabilityState.STABLE, r2.stabilityState)
        assertEquals(SpectralScene.HIGH_BAND_HISS, r2.scene)
    }
}
