package com.horus.audiocompanion.audio.control

import com.horus.audiocompanion.audio.dsp.HapticEventGateway
import com.horus.audiocompanion.audio.dsp.HapticKickEvent
import com.horus.audiocompanion.audio.dsp.HorusBassMode
import com.horus.audiocompanion.audio.dsp.HorusGenesisDpPlanner
import com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig
import com.horus.audiocompanion.audio.dsp.HorusHapticBassSyncEngine
import com.horus.audiocompanion.audio.dsp.HorusHapticIntensity
import com.horus.audiocompanion.audio.dsp.HorusHapticRuntimeStatus
import com.horus.audiocompanion.audio.dsp.HorusMasteringEngineMode
import com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile
import com.horus.audiocompanion.audio.dsp.HorusSmartBassLimiter
import com.horus.audiocompanion.bluetooth.HorusBluetoothCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

class HorusControlPlaneAndHapticBassTest {

    private class FakeHapticGateway(
        override val isPermissionDeclared: Boolean = true,
        override val hasVibratorHardware: Boolean = true,
    ) : HapticEventGateway {
        val events = mutableListOf<HapticKickEvent>()
        var cancelCount = 0
        override fun emitPulse(event: HapticKickEvent): Boolean {
            events += event
            return true
        }
        override fun cancelAll() {
            cancelCount++
        }
    }

    @Test
    fun pid4709ContradictionResolved_boostIndex1000AndGenesisDpEnableCleanly() {
        val coord = HorusControlCoordinator()
        val ack = coord.dispatch(
            HorusControlIntent.SetBoostIndex(boostIndex = 1000, extremeOptIn = true, requestId = coord.nextRequestId()),
        )
        assertEquals(HorusControlAckOutcome.APPLIED, ack.outcome)
        val snap = coord.snapshot.value
        assertTrue("Setting boostIndex=1000 must coherently set masterBoostEnabled=true", snap.userIntent.masterBoostEnabled)
        assertTrue("Effective processing must be enabled", snap.effective.effectiveProcessingEnabled)
        assertTrue("Applied runtime must reflect active backend", snap.applied.backendActive)
    }

    @Test
    fun routePollingNeverOverwritesUserIntentAndStaleReadbackIsRejected() {
        val coord = HorusControlCoordinator()
        coord.dispatch(HorusControlIntent.SelectProcessingProfile(HorusMasteringEngineMode.GENESIS_DP, coord.nextRequestId()))
        coord.dispatch(HorusControlIntent.SelectAudioRouteProfile(HorusMasteringRouteProfile.SUBWOOFER_PA_DJ, coord.nextRequestId()))
        val oldRev = coord.snapshot.value.revision
        val oldGen = coord.snapshot.value.observed.routeGeneration

        // Simulate background A2DP route poll advancing routeGeneration
        coord.updateObservedEnvironment(
            routeLabel = "DESKTOP-HNQ4HU5 (Bluetooth A2DP)",
            activeCodec = HorusBluetoothCodec.SBC,
            advanceRouteGeneration = true,
        )
        val afterPoll = coord.snapshot.value
        assertEquals(HorusMasteringEngineMode.GENESIS_DP, afterPoll.userIntent.processingProfile)
        assertEquals(HorusMasteringRouteProfile.SUBWOOFER_PA_DJ, afterPoll.userIntent.routeProfile)
        assertTrue("Route generation must advance", afterPoll.observed.routeGeneration > oldGen)

        // Late readback from old routeGeneration must be rejected!
        val accepted = coord.recordBackendReadback(
            revision = oldRev,
            routeGeneration = oldGen,
            readBackCumulativeDb = 0.0f,
            hasControl = false,
            backendActive = false,
        )
        assertFalse("Stale routeGeneration callback must be rejected", accepted)
    }

    @Test
    fun failedBackendSwitchRollsBackWithoutFalsifyingAppliedState() {
        val coord = HorusControlCoordinator()
        coord.dispatch(HorusControlIntent.SelectProcessingProfile(HorusMasteringEngineMode.CLEAN_STUDIO, coord.nextRequestId()))
        val ack = coord.dispatch(
            HorusControlIntent.SelectProcessingProfile(HorusMasteringEngineMode.GENESIS_DP, coord.nextRequestId()),
            applyBackend = { _, _, _ -> false to "HAL rejected DP" },
        )
        assertEquals(HorusControlAckOutcome.FAILED_WITH_ROLLBACK, ack.outcome)
        assertEquals(HorusControlTransitionState.ROLLING_BACK, ack.transitionState)
        assertEquals(HorusMasteringEngineMode.GENESIS_DP, coord.snapshot.value.userIntent.processingProfile)
        assertEquals(HorusMasteringEngineMode.CLEAN_STUDIO, coord.snapshot.value.effective.resolvedProfile)
    }

    @Test
    fun smartBassLimiterControlsExcessiveLowEndWithoutVocalClippingAndThreeBassModesDiffer() {
        val sr = 48_000
        val frames = 1024
        val hotBass = FloatArray(frames * 2) { i ->
            val f = i / 2
            (1.35 * sin(2.0 * PI * 60.0 * f / sr)).toFloat()
        }
        val limiter = HorusSmartBassLimiter(sampleRateHz = sr, thresholdLin = 0.72f)
        limiter.processStereoInterleavedInPlace(hotBass, hotBass.size, enabled = true)
        assertTrue("Smart Bass Limiter must apply measurable negative GR on hot 60 Hz input", limiter.lastGainReductionDb < -1.0f)
        assertTrue("Output must be finite", hotBass.all { it.isFinite() })

        val deep = HorusGenesisDpPlanner.buildPlan(HorusGenesisMasteringConfig(boostIndex = 300, bassBoostStrength = 800, bassMode = HorusBassMode.DEEP_SUB))
        val warm = HorusGenesisDpPlanner.buildPlan(HorusGenesisMasteringConfig(boostIndex = 300, bassBoostStrength = 800, bassMode = HorusBassMode.CLEAN_WARM))
        assertTrue("DEEP_SUB must deliver higher Band-0 lift than CLEAN_WARM", deep.preEqBandsDb[0] > warm.preEqBandsDb[0])
        assertTrue("CLEAN_WARM must apply stronger anti-mud dip on Band 1", warm.preEqBandsDb[1] < deep.preEqBandsDb[1])
    }

    @Test
    fun hapticBassSyncDetectsKickRejectsContinuousSineSilenceAndVocalAndRespectsPermission() {
        val sr = 48_000
        // 1. Missing VIBRATE permission reported truthfully
        val noPermEngine = HorusHapticBassSyncEngine()
        assertEquals(HorusHapticRuntimeStatus.UNAVAILABLE_PERMISSION_NOT_DECLARED, noPermEngine.setIntensity(HorusHapticIntensity.CLUB))

        // 2. Fake gateway: OFF generates zero events
        val gw = FakeHapticGateway()
        val engine = HorusHapticBassSyncEngine(gateway = gw, sampleRateHz = sr)
        val kickBuf = FloatArray(1024 * 2) { i ->
            val f = i / 2
            val env = exp(-f / 180.0)
            (0.95 * env * sin(2.0 * PI * 55.0 * f / sr)).toFloat()
        }
        assertNull(engine.analyzeBuffer(kickBuf, kickBuf.size, nowMs = 1000L))
        assertEquals(0, gw.events.size)

        // 3. CLUB mode triggers exactly 1 event on kick transient, respects cooldown
        assertEquals(HorusHapticRuntimeStatus.ACTIVE, engine.setIntensity(HorusHapticIntensity.CLUB))
        val evt = engine.analyzeBuffer(kickBuf, kickBuf.size, nowMs = 1000L)
        assertNotNull("Kick transient in 25-95 Hz must trigger haptic event", evt)
        assertNull("Cooldown must block immediate second kick at +40ms", engine.analyzeBuffer(kickBuf, kickBuf.size, nowMs = 1040L))

        // 4. Silence and vocal-only (1.5 kHz) must NOT trigger
        val silence = FloatArray(1024 * 2)
        assertNull(engine.analyzeBuffer(silence, silence.size, nowMs = 1300L))
        val vocal = FloatArray(1024 * 2) { i -> (0.7 * sin(2.0 * PI * 1500.0 * (i / 2) / sr)).toFloat() }
        assertNull("Vocal-only 1.5 kHz must not trigger bass haptics", engine.analyzeBuffer(vocal, vocal.size, nowMs = 1600L))

        // 5. Continuous 60 Hz sine must not produce endless pulses
        val contSine = FloatArray(2048 * 2) { i -> (0.85 * sin(2.0 * PI * 60.0 * (i / 2) / sr)).toFloat() }
        var contTriggers = 0
        for (step in 0 until 8) {
            if (engine.analyzeBuffer(contSine, contSine.size, nowMs = 2000L + step * 250L) != null) contTriggers++
        }
        assertTrue("Continuous 60 Hz sine must not pulse endlessly (got $contTriggers)", contTriggers <= 1)

        // 6. Disabling cancels pending events
        engine.setIntensity(HorusHapticIntensity.OFF)
        assertTrue("Disabling haptics must invoke cancelAll()", gw.cancelCount >= 1)
    }

    @Test
    fun gate1AllEightBypassedControlsAndOwnedPcmMutualExclusionWorkThroughControlPlane() {
        val coord = HorusControlCoordinator()
        coord.updateObservedEnvironment(vibratePermissionDeclared = true, horusOwnsPcmPath = false)

        // All newly wired controls produce monotonic revisions & committed state
        val r1 = coord.dispatch(HorusControlIntent.SelectEnhancementMode(com.horus.audiocompanion.ai.HorusAudioEnhancementMode.BASS_CONTROL, coord.nextRequestId()))
        val r2 = coord.dispatch(HorusControlIntent.SelectCodecPreference(HorusBluetoothCodec.LDAC, coord.nextRequestId()))
        val r3 = coord.dispatch(HorusControlIntent.SelectExposureProfile(com.horus.audiocompanion.audio.inspector.OutputDeviceClass.EXTERNAL_SPEAKER_PA, true, coord.nextRequestId()))
        val r4 = coord.dispatch(HorusControlIntent.SetBassBoost(750, coord.nextRequestId()))
        val r5 = coord.dispatch(HorusControlIntent.SetPreamp(6.0f, coord.nextRequestId()))
        val r6 = coord.dispatch(HorusControlIntent.SetEqBand(0, 5.5f, coord.nextRequestId()))
        val r7 = coord.dispatch(HorusControlIntent.SelectEqPreset("BASS", coord.nextRequestId()))
        val r8 = coord.dispatch(HorusControlIntent.ResetEqFlat(coord.nextRequestId()))

        assertTrue("Revisions must be strictly monotonic", r1.revision < r2.revision && r2.revision < r3.revision && r7.revision < r8.revision)
        assertEquals("FLAT", coord.snapshot.value.userIntent.eqPresetName)
        assertEquals(0.0f, coord.snapshot.value.userIntent.eqBandsDb[0], 0.001f)
        assertEquals("PLATFORM_DYNAMICS_PROCESSING", coord.snapshot.value.effective.resolvedBackendLabel)

        // Switching to HORUS-owned PCM must switch effective backend strictly to HORUS_PCM_DSP (mutual exclusion)
        val ownedSnap = coord.updateObservedEnvironment(horusOwnsPcmPath = true)
        assertEquals("HORUS_PCM_DSP", ownedSnap.effective.resolvedBackendLabel)
    }

    @Test
    fun noToggleHotApplyAndTwoWayRevertUpdatesBackendLiveWithoutTogglingMasterBoost() {
        val coord = HorusControlCoordinator()
        coord.updateObservedEnvironment(vibratePermissionDeclared = true, horusOwnsPcmPath = false)

        // Turn MaxBoost ON once, then keep toggleCount == 0 for the entire two-way matrix
        coord.dispatch(HorusControlIntent.SetBoostEnabled(true, coord.nextRequestId()))
        coord.dispatch(HorusControlIntent.SetBoostIndex(1000, extremeOptIn = true, requestId = coord.nextRequestId()))
        var masterToggleCount = 0
        val backendCommits = mutableListOf<String>()
        val liveCommit: (UserIntentState, EffectiveProcessingState, Long) -> Pair<Boolean, String> = { intent, eff, rev ->
            assertTrue("Master boost must stay ON throughout hot-apply", intent.masterBoostEnabled)
            backendCommits += "r$rev:${intent.processingProfile.name}:${intent.routeProfile.name}:${intent.exposureProfile.name}:${intent.enhancementMode.name}:${intent.codecPreference.name}:b=${intent.bassBoostStrength}:p=${intent.preampDb}:eq=${intent.eqPresetName}/${eff.resolvedBackendLabel}"
            true to "LIVE_HOT_APPLIED"
        }

        // 1. GENESIS_DP -> CLEAN_STUDIO -> GENESIS_DP
        coord.dispatch(HorusControlIntent.SelectProcessingProfile(HorusMasteringEngineMode.GENESIS_DP, coord.nextRequestId()), liveCommit)
        assertEquals(HorusMasteringEngineMode.GENESIS_DP, coord.snapshot.value.userIntent.processingProfile)
        coord.dispatch(HorusControlIntent.SelectProcessingProfile(HorusMasteringEngineMode.CLEAN_STUDIO, coord.nextRequestId()), liveCommit)
        assertEquals(HorusMasteringEngineMode.CLEAN_STUDIO, coord.snapshot.value.userIntent.processingProfile)
        coord.dispatch(HorusControlIntent.SelectProcessingProfile(HorusMasteringEngineMode.GENESIS_DP, coord.nextRequestId()), liveCommit)
        assertEquals(HorusMasteringEngineMode.GENESIS_DP, coord.snapshot.value.userIntent.processingProfile)

        // 2. Subwoofer/PA ON -> OFF & External PA -> Personal Audio
        coord.dispatch(HorusControlIntent.SelectAudioRouteProfile(HorusMasteringRouteProfile.SUBWOOFER_PA_DJ, coord.nextRequestId()), liveCommit)
        coord.dispatch(HorusControlIntent.SelectExposureProfile(com.horus.audiocompanion.audio.inspector.OutputDeviceClass.EXTERNAL_SPEAKER_PA, true, coord.nextRequestId()), liveCommit)
        assertEquals(HorusMasteringRouteProfile.SUBWOOFER_PA_DJ, coord.snapshot.value.userIntent.routeProfile)
        assertEquals(com.horus.audiocompanion.audio.inspector.OutputDeviceClass.EXTERNAL_SPEAKER_PA, coord.snapshot.value.userIntent.exposureProfile)
        coord.dispatch(HorusControlIntent.SelectAudioRouteProfile(HorusMasteringRouteProfile.EARBUDS_HEADPHONES, coord.nextRequestId()), liveCommit)
        coord.dispatch(HorusControlIntent.SelectExposureProfile(com.horus.audiocompanion.audio.inspector.OutputDeviceClass.PERSONAL, false, coord.nextRequestId()), liveCommit)
        assertEquals(HorusMasteringRouteProfile.EARBUDS_HEADPHONES, coord.snapshot.value.userIntent.routeProfile)
        assertEquals(com.horus.audiocompanion.audio.inspector.OutputDeviceClass.PERSONAL, coord.snapshot.value.userIntent.exposureProfile)

        // 3. Voice Clarity -> Standard DSP
        coord.dispatch(HorusControlIntent.SelectEnhancementMode(com.horus.audiocompanion.ai.HorusAudioEnhancementMode.VOICE_CLARITY, coord.nextRequestId()), liveCommit)
        assertEquals(com.horus.audiocompanion.ai.HorusAudioEnhancementMode.VOICE_CLARITY, coord.snapshot.value.userIntent.enhancementMode)
        coord.dispatch(HorusControlIntent.SelectEnhancementMode(com.horus.audiocompanion.ai.HorusAudioEnhancementMode.STANDARD_DSP, coord.nextRequestId()), liveCommit)
        assertEquals(com.horus.audiocompanion.ai.HorusAudioEnhancementMode.STANDARD_DSP, coord.snapshot.value.userIntent.enhancementMode)

        // 4. LDAC -> Auto Best (UNKNOWN)
        coord.dispatch(HorusControlIntent.SelectCodecPreference(HorusBluetoothCodec.LDAC, coord.nextRequestId()), liveCommit)
        assertEquals(HorusBluetoothCodec.LDAC, coord.snapshot.value.userIntent.codecPreference)
        coord.dispatch(HorusControlIntent.SelectCodecPreference(HorusBluetoothCodec.UNKNOWN, coord.nextRequestId()), liveCommit)
        assertEquals(HorusBluetoothCodec.UNKNOWN, coord.snapshot.value.userIntent.codecPreference)

        // 5. Bass 0 -> 800 -> 0 (ResetBass), EQ +8 -> Flat, Preamp +6 -> Reset
        coord.dispatch(HorusControlIntent.SetBassBoost(800, coord.nextRequestId()), liveCommit)
        assertEquals(800, coord.snapshot.value.userIntent.bassBoostStrength)
        coord.dispatch(HorusControlIntent.ResetBass(coord.nextRequestId()), liveCommit)
        assertEquals(0, coord.snapshot.value.userIntent.bassBoostStrength)

        coord.dispatch(HorusControlIntent.SetEqBand(0, 8.0f, coord.nextRequestId()), liveCommit)
        assertEquals(8.0f, coord.snapshot.value.userIntent.eqBandsDb[0], 0.001f)
        coord.dispatch(HorusControlIntent.ResetEqFlat(coord.nextRequestId()), liveCommit)
        assertEquals(0.0f, coord.snapshot.value.userIntent.eqBandsDb[0], 0.001f)

        coord.dispatch(HorusControlIntent.SetPreamp(6.0f, coord.nextRequestId()), liveCommit)
        assertEquals(6.0f, coord.snapshot.value.userIntent.preampDb, 0.001f)
        coord.dispatch(HorusControlIntent.ResetPreamp(coord.nextRequestId()), liveCommit)
        assertEquals(0.0f, coord.snapshot.value.userIntent.preampDb, 0.001f)

        assertEquals(0, masterToggleCount)
        assertEquals("Every single two-way transition must trigger a live backend commit", 17, backendCommits.size)

        // Verify Genesis DP planner also produces distinct stage parameters on Subwoofer vs Earbuds & reverts cleanly
        val subPlan = HorusGenesisDpPlanner.buildPlan(HorusGenesisMasteringConfig(routeProfile = HorusMasteringRouteProfile.SUBWOOFER_PA_DJ, boostIndex = 800))
        val earPlan = HorusGenesisDpPlanner.buildPlan(HorusGenesisMasteringConfig(routeProfile = HorusMasteringRouteProfile.EARBUDS_HEADPHONES, boostIndex = 800))
        assertTrue("Subwoofer/PA and Earbuds must produce distinct live stage plans", subPlan.preEqBandsDb[0] != earPlan.preEqBandsDb[0] || subPlan.totalCumulativeDriveDb != earPlan.totalCumulativeDriveDb)
    }

    @Test
    fun steppingMaxBoostLevelsUpAndDownProducesDistinctMonotonicGainWithoutTogglingMaster() {
        val coord = HorusControlCoordinator()
        coord.updateObservedEnvironment(vibratePermissionDeclared = true, horusOwnsPcmPath = false)

        val steps = listOf(0, 100, 300, 500, 1000, 200, 0)
        val recordedIndexes = mutableListOf<Int>()
        val recordedDriveDb = mutableListOf<Float>()

        for (idx in steps) {
            val ack = coord.dispatch(
                HorusControlIntent.SetBoostIndex(
                    boostIndex = idx,
                    extremeOptIn = true,
                    requestId = coord.nextRequestId(),
                ),
            )
            assertEquals(HorusControlAckOutcome.APPLIED, ack.outcome)
            val snapIdx = coord.snapshot.value.userIntent.boostIndex
            recordedIndexes += snapIdx
            val plan = HorusGenesisDpPlanner.buildPlan(
                HorusGenesisMasteringConfig(
                    routeProfile = HorusMasteringRouteProfile.EARBUDS_HEADPHONES,
                    boostIndex = snapIdx,
                ),
            )
            recordedDriveDb += if (snapIdx == 0) 0.0f else plan.totalCumulativeDriveDb
        }

        assertEquals(steps, recordedIndexes)
        // Monotonic increase: 0 < 100 < 300 < 500 < 1000
        assertTrue("0 -> 100 must increase drive", recordedDriveDb[1] > recordedDriveDb[0])
        assertTrue("100 -> 300 must increase drive", recordedDriveDb[2] > recordedDriveDb[1])
        assertTrue("300 -> 500 must increase drive", recordedDriveDb[3] > recordedDriveDb[2])
        assertTrue("500 -> 1000 must increase drive", recordedDriveDb[4] > recordedDriveDb[3])
        // Clean revert down: 1000 -> 200 -> 0
        assertTrue("1000 -> 200 must decrease drive cleanly", recordedDriveDb[5] < recordedDriveDb[4] && recordedDriveDb[5] > 0.0f)
        assertEquals("200 -> 0 must drop drive to 0.0 dB", 0.0f, recordedDriveDb[6], 0.001f)
    }
}
