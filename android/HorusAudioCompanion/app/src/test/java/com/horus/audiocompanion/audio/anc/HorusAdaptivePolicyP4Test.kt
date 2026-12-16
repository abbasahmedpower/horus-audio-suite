package com.horus.audiocompanion.audio.anc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 5 Commit 2 (P4) deterministic & adversarial JVM tests for [HorusAdaptivePolicyController]:
 * - Strictly opt-in disabled by default (strict no-op preserving Phase 1B defaults)
 * - Cooldown / rate-limit enforcement via injectable deterministic fake monotonic clock
 * - Hard ceilings on EQ/gain/masking and zero gain escalation on clipping or low-SNR failure
 * - Immediate fail-safe fallback on clipping, route loss, mic permission revocation, analyzer stop,
 *   and invalid snapshot, with clean recovery only after valid STABLE snapshots resume
 */
class HorusAdaptivePolicyP4Test {

    private fun stableDecision(scene: SpectralScene, confidence: Float = 0.85f) = SpectralSceneDecision(
        scene = scene,
        candidateScene = scene,
        stabilityState = SceneStabilityState.STABLE,
        confidence = confidence,
        dwellCount = 3,
        requiredDwellCount = 3,
        dominantMarginDb = 12.0f,
        absoluteSplStatus = "UNVERIFIED",
    )

    private fun transitioningDecision(scene: SpectralScene) = SpectralSceneDecision(
        scene = scene,
        candidateScene = scene,
        stabilityState = SceneStabilityState.TRANSITIONING,
        confidence = 0.4f,
        dwellCount = 1,
        requiredDwellCount = 3,
        dominantMarginDb = 8.0f,
        absoluteSplStatus = "UNVERIFIED",
    )

    @Test
    fun optInDisabledByDefault_isStrictNoOpPreservingPhase1bDefaults() {
        var nowMs = 1_000L
        val policy = HorusAdaptivePolicyController(cooldownMs = 2_500L, monotonicClockMs = { nowMs })
        assertFalse(policy.isOptInEnabled())

        for (scene in SpectralScene.entries) {
            nowMs += 5_000L
            val out = policy.evaluate(stableDecision(scene))
            assertEquals(AdaptivePolicyOutput.NEUTRAL, out)
            assertFalse(out.active)
            assertEquals(AdaptivePolicyStateReason.OPT_IN_DISABLED, out.reason)
            assertFalse(out.transparencyNsEnabled)
            assertFalse(out.transparencyAecEnabled)
            assertEquals(48_000, out.sampleRateHz)
            assertEquals(0.0f, out.overallGainDeltaDb, 0.0f)
        }
    }

    @Test
    fun cooldownRateLimitsSceneTransitionsUsingDeterministicMonotonicClock() {
        var nowMs = 10_000L
        val policy = HorusAdaptivePolicyController(cooldownMs = 2_500L, monotonicClockMs = { nowMs })
        policy.setOptInEnabled(true)

        // Non-stable decision before first activation stays neutral
        val hold = policy.evaluate(transitioningDecision(SpectralScene.LOW_BAND_RUMBLE))
        assertFalse(hold.active)
        assertEquals(AdaptivePolicyStateReason.HOLDING_NON_STABLE_SCENE, hold.reason)

        // First STABLE decision activates immediately
        val first = policy.evaluate(stableDecision(SpectralScene.LOW_BAND_RUMBLE))
        assertTrue(first.active)
        assertEquals(SpectralScene.LOW_BAND_RUMBLE, first.appliedScene)
        assertEquals(AdaptivePolicyStateReason.ACTIVE_SCENE_POLICY, first.reason)
        assertEquals(10_000L, first.lastTransitionMonotonicMs)

        // Scene changes within cooldown (1_000 ms < 2_500 ms) -> rate-limited, keeps LOW_BAND_RUMBLE
        nowMs = 11_000L
        val limited = policy.evaluate(stableDecision(SpectralScene.MID_SPEECH_BAND))
        assertTrue(limited.active)
        assertEquals(SpectralScene.LOW_BAND_RUMBLE, limited.appliedScene)
        assertEquals(AdaptivePolicyStateReason.COOLDOWN_RATE_LIMITED, limited.reason)

        // Still within cooldown at 12_499 ms
        nowMs = 12_499L
        assertEquals(
            AdaptivePolicyStateReason.COOLDOWN_RATE_LIMITED,
            policy.evaluate(stableDecision(SpectralScene.MID_SPEECH_BAND)).reason,
        )

        // At 12_500 ms (elapsed == cooldownMs) -> transitions cleanly to MID_SPEECH_BAND
        nowMs = 12_500L
        val transitioned = policy.evaluate(stableDecision(SpectralScene.MID_SPEECH_BAND))
        assertTrue(transitioned.active)
        assertEquals(SpectralScene.MID_SPEECH_BAND, transitioned.appliedScene)
        assertEquals(AdaptivePolicyStateReason.ACTIVE_SCENE_POLICY, transitioned.reason)
        assertEquals(12_500L, transitioned.lastTransitionMonotonicMs)
    }

    @Test
    fun enforcesHardCeilingsAndForbidsGainEscalationOnLowSnrOrFailure() {
        var nowMs = 1_000L
        val policy = HorusAdaptivePolicyController(cooldownMs = 0L, monotonicClockMs = { nowMs })
        policy.setOptInEnabled(true)

        for (scene in SpectralScene.entries) {
            nowMs += 100L
            val normal = policy.evaluate(stableDecision(scene))
            assertTrue(normal.lowShelfDeltaDb in -3.0f..3.0f)
            assertTrue(normal.midPresenceDeltaDb in -3.0f..3.0f)
            assertTrue(normal.highShelfDeltaDb in -3.0f..3.0f)
            assertTrue("Overall gain must never escalate", normal.overallGainDeltaDb <= 0.0f)
            assertTrue(normal.suggestedMaskingLevel in 0.0f..HorusAdaptivePolicyController.MAX_SUGGESTED_MASKING_LEVEL)
            assertFalse(normal.transparencyNsEnabled)
            assertFalse(normal.transparencyAecEnabled)
            assertEquals(48_000, normal.sampleRateHz)

            // Under low SNR / capture failure: zero positive EQ boost, zero gain escalation, zero masking
            val lowSnr = policy.evaluate(
                stableDecision(scene),
                AdaptivePolicyInterlocks(lowSnrOrCaptureFailed = true),
            )
            assertTrue(lowSnr.lowShelfDeltaDb <= 0.0f)
            assertTrue(lowSnr.midPresenceDeltaDb <= 0.0f)
            assertTrue(lowSnr.highShelfDeltaDb <= 0.0f)
            assertTrue(lowSnr.overallGainDeltaDb <= 0.0f)
            assertEquals(0.0f, lowSnr.suggestedMaskingLevel, 0.0f)
        }
    }

    @Test
    fun immediateFailsafeFallbackOnAllInterlocks_andRecoversOnlyAfterStableSnapshot() {
        var nowMs = 5_000L
        val policy = HorusAdaptivePolicyController(cooldownMs = 10_000L, monotonicClockMs = { nowMs })
        policy.setOptInEnabled(true)

        val cases: List<Pair<() -> AdaptivePolicyOutput, AdaptivePolicyStateReason>> = listOf(
            {
                policy.evaluate(
                    stableDecision(SpectralScene.MID_SPEECH_BAND),
                    AdaptivePolicyInterlocks(clippingDetected = true),
                )
            } to AdaptivePolicyStateReason.FAILSAFE_CLIPPING,
            {
                policy.evaluate(
                    stableDecision(SpectralScene.MID_SPEECH_BAND),
                    AdaptivePolicyInterlocks(audioRouteAvailable = false),
                )
            } to AdaptivePolicyStateReason.FAILSAFE_ROUTE_LOST,
            {
                policy.evaluate(
                    stableDecision(SpectralScene.MID_SPEECH_BAND),
                    AdaptivePolicyInterlocks(micPermissionGranted = false),
                )
            } to AdaptivePolicyStateReason.FAILSAFE_MIC_PERMISSION_REVOKED,
            {
                policy.evaluate(
                    stableDecision(SpectralScene.MID_SPEECH_BAND),
                    AdaptivePolicyInterlocks(analyzerRunning = false),
                )
            } to AdaptivePolicyStateReason.FAILSAFE_ANALYZER_STOPPED,
            {
                policy.evaluate(
                    stableDecision(SpectralScene.MID_SPEECH_BAND, confidence = Float.NaN),
                )
            } to AdaptivePolicyStateReason.FAILSAFE_INVALID_SNAPSHOT,
        )

        for ((triggerFailsafe, expectedReason) in cases) {
            // Activate first
            nowMs += 15_000L
            val active = policy.evaluate(stableDecision(SpectralScene.LOW_BAND_RUMBLE))
            assertTrue(active.active)

            // Trigger interlock immediately (1 ms later — MUST bypass 10 s cooldown!)
            nowMs += 1L
            val tripped = triggerFailsafe()
            assertFalse("Interlock $expectedReason must fall back to neutral immediately", tripped.active)
            assertEquals(expectedReason, tripped.reason)
            assertNull(tripped.appliedScene)
            assertEquals(0.0f, tripped.lowShelfDeltaDb, 0.0f)
            assertEquals(0.0f, tripped.midPresenceDeltaDb, 0.0f)
            assertEquals(0.0f, tripped.highShelfDeltaDb, 0.0f)
            assertEquals(0.0f, tripped.overallGainDeltaDb, 0.0f)
            assertEquals(0.0f, tripped.suggestedMaskingLevel, 0.0f)

            // Non-stable snapshot while recovering MUST stay neutral
            nowMs += 100L
            val stillNeutral = policy.evaluate(transitioningDecision(SpectralScene.LOW_BAND_RUMBLE))
            assertFalse(stillNeutral.active)
            assertEquals(AdaptivePolicyStateReason.HOLDING_NON_STABLE_SCENE, stillNeutral.reason)

            // Fresh STABLE snapshot with clear interlocks recovers cleanly
            nowMs += 100L
            val recovered = policy.evaluate(stableDecision(SpectralScene.HIGH_BAND_HISS))
            assertTrue(recovered.active)
            assertEquals(SpectralScene.HIGH_BAND_HISS, recovered.appliedScene)
            assertEquals(AdaptivePolicyStateReason.ACTIVE_SCENE_POLICY, recovered.reason)
        }
    }
}
