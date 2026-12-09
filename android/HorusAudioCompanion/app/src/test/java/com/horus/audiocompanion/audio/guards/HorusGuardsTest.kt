package com.horus.audiocompanion.audio.guards

import com.horus.audiocompanion.data.VideoPermissionState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusGuardsTest {

    @Test
    fun limiterGuard_enforcesHardCeilingAndReportsTelemetry() {
        val guard = LimiterGuard(defaultCeilingDbfs = -1.0f)
        // Unsafe ceiling requests > -0.3 dBFS or NaN must be clamped
        assertEquals(-0.3f, guard.enforceCeilingDbfs(0.0f), 1e-5f)
        assertEquals(GuardSeverity.INTERVENING, guard.status.value.severity)
        assertEquals(-1.0f, guard.enforceCeilingDbfs(Float.NaN), 1e-5f)
        assertEquals(-1.0f, guard.enforceCeilingDbfs(-1.0f), 1e-5f)
        assertEquals(GuardSeverity.OK, guard.status.value.severity)

        guard.recordTelemetry(gainReductionDb = 4.5f, hardClampedSamples = 0L)
        assertEquals(GuardSeverity.INTERVENING, guard.status.value.severity)
        guard.recordTelemetry(gainReductionDb = 6.0f, hardClampedSamples = 3L)
        assertEquals(GuardSeverity.WARNING, guard.status.value.severity)
    }

    @Test
    fun hearingGuard_warnsAndCapsProlongedHighBoostOnEarbuds() {
        val guard = HearingGuard(
            earbudWarnGainDb = 10.0f,
            prolongedExposureCapMs = 30L * 60_000L,
            safeCappedGainDb = 6.0f,
        )
        // 15 min at +14 dB on earbuds -> warns, not yet capped
        val d1 = guard.evaluate(requestedGainDb = 14.0f, isEarbudsOrHeadset = true, elapsedMsAtLevel = 15L * 60_000L)
        assertTrue(d1.warningRequired)
        assertFalse(d1.cappedByExposure)
        assertEquals(14.0f, d1.allowedGainDb, 1e-5f)
        assertEquals(GuardSeverity.WARNING, guard.status.value.severity)

        // Another 15 min (30 min total) -> capped to +6.0 dB
        val d2 = guard.evaluate(requestedGainDb = 14.0f, isEarbudsOrHeadset = true, elapsedMsAtLevel = 15L * 60_000L)
        assertTrue(d2.cappedByExposure)
        assertEquals(6.0f, d2.allowedGainDb, 1e-5f)
        assertEquals(GuardSeverity.INTERVENING, guard.status.value.severity)

        guard.resetExposure()
        assertEquals(GuardSeverity.OK, guard.status.value.severity)
    }

    @Test
    fun sessionGuard_validatesRejectsOwnAndPrunesStaleSessions() {
        val guard = SessionGuard(ownPackageName = "com.horus.audiocompanion", staleTimeoutMs = 60_000L)
        assertFalse(guard.validateAndTrackOpen("com.horus.audiocompanion", 12, nowMs = 1_000L))
        assertFalse(guard.validateAndTrackOpen("com.spotify.music", 0, nowMs = 1_000L))
        assertFalse(guard.validateAndTrackOpen("", 55, nowMs = 1_000L))

        assertTrue(guard.validateAndTrackOpen("com.spotify.music", 101, nowMs = 1_000L))
        assertTrue(guard.validateAndTrackOpen("com.youtube.music", 102, nowMs = 50_000L))

        val released = mutableListOf<Pair<String, Int>>()
        val pruned = guard.pruneStaleSessions(nowMs = 65_000L) { pkg, sid -> released.add(pkg to sid) }
        assertEquals(listOf("com.spotify.music" to 101), pruned)
        assertEquals(pruned, released)
        assertEquals(GuardSeverity.INTERVENING, guard.status.value.severity)

        guard.markClosed("com.youtube.music", 102, nowMs = 66_000L)
        assertEquals(GuardSeverity.OK, guard.status.value.severity)
    }

    @Test
    fun controlGuard_reappliesOnRegainedControlAndBlocksAfterMaxLosses() {
        val guard = ControlGuard(maxReapplyAttempts = 2)
        assertTrue(guard.onControlLost(77))
        assertEquals(GuardSeverity.WARNING, guard.status.value.severity)

        var reapplied = false
        assertTrue(guard.onControlRegained(77) { reapplied = true; true })
        assertTrue(reapplied)
        assertEquals(GuardSeverity.INTERVENING, guard.status.value.severity)

        assertTrue(guard.onControlLost(88))
        assertTrue(guard.onControlLost(88))
        assertFalse(guard.onControlLost(88))
        assertEquals(GuardSeverity.BLOCKED, guard.status.value.severity)
    }

    @Test
    fun routePermissionThermalAndHonestyGuards_andRegistryFlow() = runBlocking {
        val registry = HorusGuardsRegistry()

        // RouteGuard switches profile on Bluetooth earbuds
        val routeDecision = registry.routeGuard.onRouteChanged(GuardOutputRoute.BLUETOOTH_EARBUDS, "Redmi Buds 4 Lite")
        assertTrue(routeDecision.routeChanged)
        assertEquals(8.0f, routeDecision.maxSafeBoostDb, 1e-5f)

        // PermissionGuard detects partial access and missing permissions
        val missing = registry.permissionGuard.refresh(
            audioGranted = true,
            videoPermissionState = VideoPermissionState.PARTIAL_ACCESS,
            bluetoothGranted = true,
            notificationsGranted = false,
        )
        assertEquals(listOf("Notifications"), missing)
        assertEquals(GuardSeverity.WARNING, registry.permissionGuard.status.value.severity)

        // ThermalGuard steps down DSP load when SEVERE / CRITICAL
        val severePolicy = registry.thermalGuard.evaluate(ThermalLevel.SEVERE)
        assertFalse(severePolicy.allowVisualizer)
        assertEquals(5, severePolicy.maxEqBands)
        assertEquals(12.0f, severePolicy.maxBoostCapDb, 1e-5f)

        val criticalPolicy = registry.thermalGuard.evaluate(ThermalLevel.CRITICAL)
        assertEquals(0, criticalPolicy.maxEqBands)
        assertEquals(0.0f, criticalPolicy.maxBoostCapDb, 1e-5f)
        assertEquals(GuardSeverity.BLOCKED, registry.thermalGuard.status.value.severity)

        // HonestyGuard vetoes false "Boost Active" claim when effect is not enabled/in control
        val vetoed = registry.honestyGuard.resolveHonestState(
            evidence = VerifiedAudioEvidence(
                effectCreated = false,
                effectEnabled = false,
                hasControl = false,
                verifiedGainDb = 0.0f,
                playbackDetected = true,
            ),
            claimedActiveByCaller = true,
        )
        assertEquals(HonestBoostUiState.PLAYBACK_DETECTED, vetoed)
        assertEquals(GuardSeverity.INTERVENING, registry.honestyGuard.status.value.severity)

        // Verified active evidence -> PROCESSING_ACTIVE
        val active = registry.honestyGuard.resolveHonestState(
            evidence = VerifiedAudioEvidence(
                effectCreated = true,
                effectEnabled = true,
                hasControl = true,
                verifiedGainDb = 6.0f,
                playbackDetected = true,
            ),
            claimedActiveByCaller = true,
        )
        assertEquals(HonestBoostUiState.PROCESSING_ACTIVE, active)
        assertEquals(GuardSeverity.OK, registry.honestyGuard.status.value.severity)

        // Registry Flow combines all 8 guards
        val all = registry.allStatuses.first()
        assertEquals(8, all.size)
        assertEquals(GuardId.entries.toSet(), all.map { it.id }.toSet())
    }
}
