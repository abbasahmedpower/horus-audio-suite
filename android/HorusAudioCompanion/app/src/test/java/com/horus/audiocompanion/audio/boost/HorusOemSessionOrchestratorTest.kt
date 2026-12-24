package com.horus.audiocompanion.audio.boost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP-02.01B — Five focused, deterministic JVM unit test areas:
 * 1. Session lifecycle and admission
 * 2. Effect ownership and fallback
 * 3. Experimental Limiter A/B
 * 4. Route rebind
 * 5. Diagnostics and privacy
 */
class HorusOemSessionOrchestratorTest {

    private class FakeSingleEngineHandle(
        override val engineKind: OemEffectEngineKind,
        override val sessionId: Int,
        override val profile: ExperimentalLimiterProfile = ExperimentalLimiterProfile.PROFILE_A_BASELINE,
        override val limiterConfig: ExperimentalLimiterConfig? = null,
        var controlGranted: Boolean = true,
        var failApply: Boolean = false,
    ) : OemSingleEngineHandle {
        override val engineClassName: String = "Fake${engineKind.name}"
        override val requestedPriority: Int = OemEngineTelemetry.DEFAULT_EFFECT_PRIORITY
        private var enabledState = false
        private var releasedState = false
        var releaseCount = 0
        var applyCount = 0

        override fun applyGainDb(gainDb: Float, enabled: Boolean): OemEngineApplyResult {
            applyCount++
            if (releasedState || failApply) {
                return OemEngineApplyResult(false, controlGranted, false, -1, "FAILED", "Injected apply failure")
            }
            enabledState = enabled && gainDb > 0.05f
            return OemEngineApplyResult(
                applied = true,
                hasControl = controlGranted,
                isEnabled = enabledState,
                enableCallResult = 0,
                appliedConfiguration = "${engineKind.name}(gain=$gainDb,profile=${profile.name})",
            )
        }

        override fun hasControl(): Boolean = !releasedState && controlGranted
        override fun isEnabled(): Boolean = !releasedState && enabledState
        override fun isReleased(): Boolean = releasedState
        override fun release() {
            if (!releasedState) {
                releasedState = true
                enabledState = false
                releaseCount++
            }
        }
    }

    private class FakeDualEngineFactory(
        var failDpCreate: Boolean = false,
        var failLeCreate: Boolean = false,
        var dpHasControl: Boolean = true,
        var leHasControl: Boolean = true,
    ) : OemDualEngineFactory {
        val createdDp = mutableListOf<FakeSingleEngineHandle>()
        val createdLe = mutableListOf<FakeSingleEngineHandle>()

        override fun createDynamicsProcessing(
            sessionId: Int,
            priority: Int,
            profile: ExperimentalLimiterProfile,
            limiterConfig: ExperimentalLimiterConfig?,
            onControlLost: (Int) -> Unit,
            onEnableChanged: (Int, Boolean) -> Unit,
        ): Result<OemSingleEngineHandle> {
            if (failDpCreate) return Result.failure(UnsupportedOperationException("DP unavailable"))
            val h = FakeSingleEngineHandle(
                engineKind = OemEffectEngineKind.DYNAMICS_PROCESSING,
                sessionId = sessionId,
                profile = profile,
                limiterConfig = limiterConfig,
                controlGranted = dpHasControl,
            )
            createdDp += h
            return Result.success(h)
        }

        override fun createLoudnessEnhancer(
            sessionId: Int,
            onControlLost: (Int) -> Unit,
            onEnableChanged: (Int, Boolean) -> Unit,
        ): Result<OemSingleEngineHandle> {
            if (failLeCreate) return Result.failure(UnsupportedOperationException("LE unavailable"))
            val h = FakeSingleEngineHandle(
                engineKind = OemEffectEngineKind.LOUDNESS_ENHANCER,
                sessionId = sessionId,
                controlGranted = leHasControl,
            )
            createdLe += h
            return Result.success(h)
        }
    }

    // TEST 1 — Session lifecycle and admission
    @Test
    fun test1_sessionLifecycleAndAdmission() {
        val orchestrator = HorusOemSessionOrchestrator(ownPackageName = "com.horus.audiocompanion")
        // Legacy Session-0 must NOT auto-enable when no external session exists
        assertFalse(orchestrator.shouldUseGlobalSessionZero())

        // Valid OPEN creates one tracked session; duplicate OPEN is idempotent
        val first = orchestrator.open("com.example.player", 42, senderPackage = "com.example.player", senderUid = 10123, nowMs = 1000L)
        assertTrue(first is OemSessionAdmissionResult.Accepted && !first.wasDuplicate)
        assertEquals(SenderAttributionTier.VERIFIED_MATCH, (first as OemSessionAdmissionResult.Accepted).session.attributionTier)
        val dup = orchestrator.open("com.example.player", 42, senderPackage = "com.example.player", senderUid = 10123, nowMs = 1050L)
        assertTrue(dup is OemSessionAdmissionResult.Accepted && dup.wasDuplicate)
        assertEquals(setOf(42), orchestrator.activeSessionIds())

        // Invalid metadata and HORUS own package are rejected
        assertTrue(orchestrator.open("", 44, nowMs = 1100L) is OemSessionAdmissionResult.Rejected)
        assertTrue(orchestrator.open("bad pkg!", 44, nowMs = 1110L) is OemSessionAdmissionResult.Rejected)
        assertTrue(orchestrator.open("com.example.player", 0, nowMs = 1120L) is OemSessionAdmissionResult.Rejected)
        assertTrue(orchestrator.open("com.horus.audiocompanion", 45, nowMs = 1130L) is OemSessionAdmissionResult.Rejected)

        // Valid CLOSE removes the session; duplicate CLOSE is safe
        assertNotNull(orchestrator.close("com.example.player", 42))
        assertNull(orchestrator.close("com.example.player", 42))
        assertTrue(orchestrator.activeSessionIds().isEmpty())
    }

    // TEST 2 — Effect ownership and fallback
    @Test
    fun test2_effectOwnershipAndFallback() {
        val orchestrator = HorusOemSessionOrchestrator("com.horus.audiocompanion")
        orchestrator.open("com.example.music", 101, nowMs = 1000L)
        val factory = FakeDualEngineFactory()
        val coordinator = HorusOemDualEngineCoordinator(factory, orchestrator)

        // DP success -> one active engine, no duplicate LoudnessEnhancer
        val dpSnap = coordinator.attachSession(101, gainDb = 6.0f, enabled = true)
        assertEquals(OemEffectEngineKind.DYNAMICS_PROCESSING, dpSnap.activeEngine)
        assertEquals(1, coordinator.activeEngineCount())
        assertEquals(1, factory.createdDp.size)
        assertEquals(0, factory.createdLe.size)
        assertEquals(HorusOemAudioStatus.ACTIVE_EXTERNAL_PER_SESSION, dpSnap.status)

        // Confirmed DP failure -> releases prior handle and activates LoudnessEnhancer fallback exclusively
        factory.failDpCreate = true
        val leSnap = coordinator.attachSession(101, gainDb = 6.0f, enabled = true)
        assertEquals(OemEffectEngineKind.LOUDNESS_ENHANCER, leSnap.activeEngine)
        assertEquals(1, coordinator.activeEngineCount())
        assertEquals(1, factory.createdDp.first().releaseCount)
        assertEquals(1, factory.createdLe.size)

        // No-control state is NEVER reported as active
        val statusNoControl = HorusOemStatusMapper.resolve(
            internalPcmActive = false,
            hasDiscoveredExternalSession = true,
            legacyGlobalEnabled = false,
            effectInitialized = true,
            initializationFailed = false,
            sessionUnsupported = false,
            routeChanging = false,
            hasControl = false,
            isEnabled = true,
        )
        assertEquals(HorusOemAudioStatus.CONTROL_NOT_HELD, statusNoControl)
    }

    // TEST 3 — Experimental Limiter A/B
    @Test
    fun test3_experimentalLimiterAbProfile() {
        val orchestrator = HorusOemSessionOrchestrator("com.horus.audiocompanion")
        val factory = FakeDualEngineFactory()
        val coordinator = HorusOemDualEngineCoordinator(factory, orchestrator)

        // Default toggle is false and baseline is selected by default (no automatic Xiaomi activation)
        assertFalse(coordinator.isExperimentalLimiterEnabled())
        assertEquals(ExperimentalLimiterProfile.PROFILE_A_BASELINE, coordinator.snapshotTelemetry().activeProfile)

        // No eligible diagnostic session -> leaves audio untouched
        val noSession = coordinator.setExperimentalDynamicsLimiterEnabled(true)
        assertFalse(noSession.succeeded)
        assertEquals("NO_ELIGIBLE_DIAGNOSTIC_SESSION", noSession.statusCode)
        assertFalse(coordinator.isExperimentalLimiterEnabled())

        // Two external sessions; explicitly select session 201 for A/B diagnostic test
        orchestrator.open("com.example.a", 201, nowMs = 1000L)
        orchestrator.open("com.example.b", 202, nowMs = 1010L)
        coordinator.attachSession(201, gainDb = 6.0f, enabled = true)
        coordinator.attachSession(202, gainDb = 6.0f, enabled = true)
        orchestrator.selectDiagnosticSession(201)

        // Explicit enable selects Profile B ONLY on session 201; session 202 stays Profile A
        val enabledRes = coordinator.setExperimentalDynamicsLimiterEnabled(true)
        assertTrue(enabledRes.succeeded)
        assertEquals(ExperimentalLimiterProfile.PROFILE_B_EXPERIMENTAL_LIMITER, enabledRes.activeProfile)
        assertEquals(ExperimentalLimiterProfile.PROFILE_B_EXPERIMENTAL_LIMITER, coordinator.activeHandleFor(201)?.profile)
        assertEquals(ExperimentalLimiterProfile.PROFILE_A_BASELINE, coordinator.activeHandleFor(202)?.profile)

        // Disable returns session 201 to baseline
        val disabledRes = coordinator.setExperimentalDynamicsLimiterEnabled(false)
        assertTrue(disabledRes.succeeded)
        assertEquals(ExperimentalLimiterProfile.PROFILE_A_BASELINE, disabledRes.activeProfile)
        assertFalse(coordinator.isExperimentalLimiterEnabled())
    }

    // TEST 4 — Route rebind
    @Test
    fun test4_routeRebindCoalescingAndRecovery() {
        val orchestrator = HorusOemSessionOrchestrator("com.horus.audiocompanion")
        orchestrator.open("com.example.player", 301, nowMs = 1000L)
        val factory = FakeDualEngineFactory()
        val coordinator = HorusOemDualEngineCoordinator(factory, orchestrator, routeDebounceMs = 200L, maxRebindRetries = 1)

        coordinator.attachSession(301, gainDb = 6.0f, enabled = true)
        val initialHandle = factory.createdDp.first()

        // Valid handle on route switch is verified in-place without needless recreation
        val firstRoute = coordinator.onRouteChanged("Bluetooth A2DP", nowMs = 1000L)
        assertEquals(1, firstRoute.size)
        assertFalse(firstRoute.first().recreated)
        assertTrue(firstRoute.first().validWithoutRecreate)
        assertEquals(0, initialHandle.releaseCount)

        // Duplicate route event within debounce window is coalesced
        val duplicateEvent = coordinator.onRouteChanged("Bluetooth A2DP", nowMs = 1050L)
        assertTrue(duplicateEvent.isEmpty())

        // Invalid/uncontrolled handle is released safely; failed rebind reports truthful unavailable error
        initialHandle.controlGranted = false
        factory.failDpCreate = true
        factory.failLeCreate = true
        val failedRebind = coordinator.onRouteChanged("Phone Speaker", nowMs = 1500L)
        assertEquals(1, failedRebind.size)
        assertTrue(failedRebind.first().recreated)
        assertFalse(failedRebind.first().succeeded)
        assertEquals(1, initialHandle.releaseCount)
        assertTrue(failedRebind.first().reason.startsWith("OEM_EFFECT_UNAVAILABLE"))
    }

    // TEST 5 — Diagnostics and privacy
    @Test
    fun test5_diagnosticsRedactionAndTruthfulFields() {
        val telemetry = OemEngineTelemetry(
            status = HorusOemAudioStatus.CONTROL_NOT_HELD,
            activeEngine = OemEffectEngineKind.DYNAMICS_PROCESSING,
            engineClassName = "android.media.audiofx.DynamicsProcessing",
            sessionId = 401,
            hasControl = false,
            isEnabled = false,
            requestedGainDb = 6.0f,
            activeProfile = ExperimentalLimiterProfile.PROFILE_A_BASELINE,
            experimentalLimiterEnabled = false,
            lastError = "Failed on /storage/emulated/0/Music/track.mp3 for AA:BB:CC:DD:EE:FF user@example.com",
        )
        val snapshot = HorusOemAudioDiagnosticSnapshot(
            manufacturer = "UNKNOWN",
            model = "UNKNOWN",
            buildDisplay = "UNKNOWN",
            sdkInt = 35,
            appVersion = "10.2.0",
            appBuildVariant = "debug",
            exposedEffects = emptyList(),
            effectQueryStatus = HorusDiagnosticStatus.VERIFIED_VALUE,
            outputDevices = listOf(
                DiagnosticOutputDeviceRecord("BLUETOOTH_A2DP", 8, "Buds 11:22:33:44:55:66", true),
            ),
            observableCurrentRoute = "Bluetooth A2DP",
            horusOwnPlaybackActive = false,
            announcedExternalSessionCount = 1,
            publicPlaybackConfigCount = null,
            telemetry = telemetry,
            ignoringBatteryOptimizations = null,
            recordAudioPermissionGranted = false,
            bluetoothConnectPermissionGranted = null,
            serviceStatus = HorusDiagnosticStatus.UNKNOWN,
        )

        val report = HorusOemAudioDiagnostics.formatReport(snapshot)
        assertFalse(report.contains("AA:BB:CC:DD:EE:FF"))
        assertFalse(report.contains("11:22:33:44:55:66"))
        assertFalse(report.contains("/storage/emulated/0/Music/track.mp3"))
        assertFalse(report.contains("user@example.com"))
        assertTrue(report.contains("[REDACTED_BT_MAC]"))
        assertTrue(report.contains("[REDACTED_PATH]"))
        assertTrue(report.contains("control_verification=CONTROL_NOT_HELD"))
        assertTrue(report.contains("selected_ab_profile=PROFILE_A_BASELINE"))
        assertTrue(report.contains("private_audioflinger_session_ids=NOT_EXPOSED_BY_ANDROID"))
        assertTrue(report.contains("public_playback_configs=UNKNOWN"))
    }

    // WP-02.01C — Production gain wiring & diagnostic A/B isolation
    @Test
    fun test6_productionGainUpdateAndDiagnosticIsolation() {
        val orchestrator = HorusOemSessionOrchestrator("com.horus.audiocompanion")
        val factory = FakeDualEngineFactory()
        val coordinator = HorusOemDualEngineCoordinator(factory, orchestrator)

        orchestrator.open("com.example.youtube", 501, nowMs = 1000L)
        orchestrator.open("com.example.spotify", 502, nowMs = 1010L)

        // Production gain update attaches active sessions automatically using Profile A baseline
        coordinator.updateProductionGain(gainDb = 8.0f, enabled = true)
        assertEquals(2, coordinator.activeEngineCount())
        assertEquals(ExperimentalLimiterProfile.PROFILE_A_BASELINE, coordinator.activeHandleFor(501)?.profile)
        assertEquals(ExperimentalLimiterProfile.PROFILE_A_BASELINE, coordinator.activeHandleFor(502)?.profile)
        assertEquals(ProductionSessionStatus.EFFECT_ATTACHED_CONTROL_VERIFIED, coordinator.snapshotTelemetry(501).productionStatus)

        // Select 501 for diagnostic Profile B; subsequent production gain updates must keep 502 on Profile A
        orchestrator.selectDiagnosticSession(501)
        assertTrue(coordinator.setExperimentalDynamicsLimiterEnabled(true).succeeded)
        coordinator.updateProductionGain(gainDb = 10.0f, enabled = true)
        assertEquals(ExperimentalLimiterProfile.PROFILE_B_EXPERIMENTAL_LIMITER, coordinator.activeHandleFor(501)?.profile)
        assertEquals(ExperimentalLimiterProfile.PROFILE_A_BASELINE, coordinator.activeHandleFor(502)?.profile)
    }
}
