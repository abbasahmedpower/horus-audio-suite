package com.horus.audiocompanion.audio.dsp

import com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory
import com.horus.audiocompanion.audio.boost.AudioEffectBackend
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.AudioSessionId
import com.horus.audiocompanion.audio.boost.DeviceRouteKey
import com.horus.audiocompanion.audio.boost.ExtremeBoostOptIn
import com.horus.audiocompanion.audio.boost.HorusAudioEffectFactory
import com.horus.audiocompanion.audio.boost.HorusDigitalLoudnessMeter
import com.horus.audiocompanion.audio.boost.HorusEffectHandle
import com.horus.audiocompanion.audio.boost.HorusExternalDspParams
import com.horus.audiocompanion.audio.boost.HorusExtremeBoostCurve
import com.horus.audiocompanion.audio.boost.HorusMultiStageDspMapper
import com.horus.audiocompanion.audio.boost.HorusVolumeBoostEngine
import com.horus.audiocompanion.audio.inspector.OutputDeviceClass
import com.horus.audiocompanion.audio.inspector.OutputRouteType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * HORUS OMNI Phase 2 — Mandatory Section 23.1 Unit-Test Checkpoints:
 * - Boost checkpoints: 0, 100, 200, 350, 500, 750, 1000, -1, 1001 (official C1 +30 dB curve).
 * - SPL formula: DSP gain counted exactly once (wired/USB + Bluetooth).
 * - Ceiling gating: PERSONAL never exceeds 100 dB(A); EXTERNAL > 100 requires confirmation + Extreme.
 * - Route change reverts EXTERNAL_SPEAKER_PA to PERSONAL.
 * - Warning boundaries: 84.9, 85.0, 99.9, 100.0.
 * - WHO-ITU H.870 dose: 80 dB(A) for 40 h = 100%; +3 dB halves allowed time.
 * - SPL UNKNOWN triggers heuristic warning when Boost Index > 500 or media volume >= 80%.
 * - NaN input followed by clean input recovers to finite output.
 * - API 34+ AUTO backend prefers single LoudnessEnhancer (0..3000 mB, zero stacking).
 */
class HorusOmniPhase2DspAndSplTest {

    @Test
    fun boostCheckpoints_exactOfficial30DbCurveAndMonotonicity() {
        val unlocked = ExtremeBoostOptIn(enabled = true)
        assertEquals(0.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(-1, unlocked).db, 0.0001f)
        assertEquals(0.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(0, unlocked).db, 0.0001f)
        assertEquals(6.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(100, unlocked).db, 0.0001f)
        assertEquals(12.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(200, unlocked).db, 0.0001f)
        assertEquals(16.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(350, unlocked).db, 0.0001f)
        assertEquals(20.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(500, unlocked).db, 0.0001f)
        assertEquals(25.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(750, unlocked).db, 0.0001f)
        assertEquals(30.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(1000, unlocked).db, 0.0001f)
        assertEquals(30.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(1001, unlocked).db, 0.0001f)
    }

    @Test
    fun splFormulas_countDspGainOnce_andReturnUnknownWhenTermsMissing() {
        // Wired/USB: 1.0 Vrms @ 0 dBFS, 100 dB SPL/1Vrms, postDspDbfs = -6.0 dBFS, full volume (1.0) -> 94.0 dB SPL
        val wired = HorusSplAndExposureGuard.estimateWiredUsbSpl(
            postDspDbfs = -6.0f,
            volumeLinear = 1.0f,
            vRmsAt0Dbfs = 1.0f,
            sensitivityDbSplAt1Vrms = 100.0f,
            isCalibrated = true,
        )
        assertTrue(wired is SplEstimate.Calibrated)
        assertEquals(94.0f, (wired as SplEstimate.Calibrated).dbSpl, 0.05f)

        // Bluetooth: 105 dB SPL max + (-10 dBFS post-DSP) + (-5 dB volume) = 90 dB SPL
        val bt = HorusSplAndExposureGuard.estimateBluetoothSpl(
            postDspDbfs = -10.0f,
            volumeDb = -5.0f,
            profileSplAt0DbfsMaxVolume = 105.0f,
            isCalibrated = false,
        )
        assertTrue(bt is SplEstimate.Estimated)
        assertEquals(90.0f, (bt as SplEstimate.Estimated).dbSpl, 0.05f)

        // Missing terms -> UNKNOWN
        assertTrue(
            HorusSplAndExposureGuard.estimateWiredUsbSpl(-6.0f, 1.0f, null, 100.0f) is SplEstimate.Unknown,
        )
        assertTrue(
            HorusSplAndExposureGuard.estimateBluetoothSpl(-6.0f, 0.0f, null) is SplEstimate.Unknown,
        )
    }

    @Test
    fun ceilingGating_personalNeverExceeds100_andRouteChangeRevertsExternalPaToPersonal() {
        val unlocked = ExtremeBoostOptIn(enabled = true)
        val locked = ExtremeBoostOptIn(enabled = false)

        // PERSONAL can never exceed 100 dB(A) even with Extreme unlocked
        val personalHigh = HorusSplAndExposureGuard.resolveOutputCeiling(
            requestedClass = OutputDeviceClass.PERSONAL,
            requestedCeilingDb = 120.0f,
            routeType = OutputRouteType.BLUETOOTH_A2DP,
            explicitExternalPaConfirmed = true,
            extremeOptIn = unlocked,
            routeChanged = false,
        )
        assertEquals(OutputDeviceClass.PERSONAL, personalHigh.effectiveClass)
        assertEquals(100.0f, personalHigh.effectiveCeilingDb, 0.001f)
        assertTrue(personalHigh.outputLimiterAlwaysActive)

        // EXTERNAL_SPEAKER_PA > 100 requires Extreme opt-in
        val paWithoutExtreme = HorusSplAndExposureGuard.resolveOutputCeiling(
            requestedClass = OutputDeviceClass.EXTERNAL_SPEAKER_PA,
            requestedCeilingDb = 115.0f,
            routeType = OutputRouteType.USB_AUDIO,
            explicitExternalPaConfirmed = true,
            extremeOptIn = locked,
            routeChanged = false,
        )
        assertEquals(OutputDeviceClass.EXTERNAL_SPEAKER_PA, paWithoutExtreme.effectiveClass)
        assertEquals(100.0f, paWithoutExtreme.effectiveCeilingDb, 0.001f)

        val paWithExtreme = HorusSplAndExposureGuard.resolveOutputCeiling(
            requestedClass = OutputDeviceClass.EXTERNAL_SPEAKER_PA,
            requestedCeilingDb = 115.0f,
            routeType = OutputRouteType.USB_AUDIO,
            explicitExternalPaConfirmed = true,
            extremeOptIn = unlocked,
            routeChanged = false,
        )
        assertEquals(OutputDeviceClass.EXTERNAL_SPEAKER_PA, paWithExtreme.effectiveClass)
        assertEquals(115.0f, paWithExtreme.effectiveCeilingDb, 0.001f)

        // Route change immediately reverts EXTERNAL_SPEAKER_PA -> PERSONAL (<= 100 dB(A))
        val afterRouteChange = HorusSplAndExposureGuard.resolveOutputCeiling(
            requestedClass = OutputDeviceClass.EXTERNAL_SPEAKER_PA,
            requestedCeilingDb = 115.0f,
            routeType = OutputRouteType.USB_AUDIO,
            explicitExternalPaConfirmed = true,
            extremeOptIn = unlocked,
            routeChanged = true,
        )
        assertEquals(OutputDeviceClass.PERSONAL, afterRouteChange.effectiveClass)
        assertTrue(afterRouteChange.revertedToPersonal)
        assertTrue(afterRouteChange.effectiveCeilingDb <= 100.0f)
    }

    @Test
    fun warningBoundaries_andHeuristicWarningOnUnknownSpl() {
        val w849 = HorusSplAndExposureGuard.evaluateWarning(SplEstimate.Calibrated(84.9f, true), OutputDeviceClass.PERSONAL, 100, 50)
        val w850 = HorusSplAndExposureGuard.evaluateWarning(SplEstimate.Calibrated(85.0f, true), OutputDeviceClass.PERSONAL, 100, 50)
        val w999 = HorusSplAndExposureGuard.evaluateWarning(SplEstimate.Calibrated(99.9f, true), OutputDeviceClass.PERSONAL, 100, 50)
        val w100 = HorusSplAndExposureGuard.evaluateWarning(SplEstimate.Calibrated(100.0f, true), OutputDeviceClass.PERSONAL, 100, 50)

        assertEquals(ExposureWarningLevel.NONE, w849.level)
        assertEquals(ExposureWarningLevel.PASSIVE_INDICATOR_AND_DOSE_TRACKING, w850.level)
        assertEquals(ExposureWarningLevel.PASSIVE_INDICATOR_AND_DOSE_TRACKING, w999.level)
        assertEquals(ExposureWarningLevel.BLOCKING_ACKNOWLEDGMENT_REQUIRED, w100.level)

        // SPL UNKNOWN on PERSONAL triggers heuristic warning at Boost Index > 500 or mediaVolume >= 80%
        val heurBoost = HorusSplAndExposureGuard.evaluateWarning(SplEstimate.Unknown("no cal"), OutputDeviceClass.PERSONAL, 600, 50)
        assertEquals(ExposureWarningLevel.HEURISTIC_BLOCKING_WARNING, heurBoost.level)
        assertTrue(heurBoost.isHeuristic)

        val heurVol = HorusSplAndExposureGuard.evaluateWarning(SplEstimate.Unknown("no cal"), OutputDeviceClass.PERSONAL, 200, 80)
        assertEquals(ExposureWarningLevel.HEURISTIC_BLOCKING_WARNING, heurVol.level)
        assertTrue(heurVol.isHeuristic)
    }

    @Test
    fun whoItuH870Dose_80DbAFor40hEquals100Percent_andPlus3DbHalvesAllowedTime() {
        assertEquals(40.0, HorusSplAndExposureGuard.allowedHoursPerWeek(80.0f), 0.001)
        assertEquals(20.0, HorusSplAndExposureGuard.allowedHoursPerWeek(83.0f), 0.001)
        assertEquals(10.0, HorusSplAndExposureGuard.allowedHoursPerWeek(86.0f), 0.001)

        val fullDose = HorusSplAndExposureGuard.accumulateDose(
            priorCumulativeDosePercent = 0.0,
            exposureHours = 40.0,
            levelDbA = 80.0f,
            effectiveClass = OutputDeviceClass.PERSONAL,
        )
        assertEquals(100.0, fullDose.cumulativeDosePercent, 0.01)
        assertTrue(fullDose.shouldAttenuatePersonalOutput)
    }

    @Test
    fun nanRecovery_andApi34PlusSingleLoudnessEnhancerPolicy() {
        val sr = 48_000
        val input = FloatArray(1024) { i ->
            if (i < 16) Float.NaN else (0.2f * sin(2.0 * PI * 1000.0 * i / sr)).toFloat()
        }
        val output = FloatArray(1024)
        val snap = HorusDigitalLoudnessMeter.processAndMeasure(input, output, 20.0f, sr)
        assertTrue(snap.hasNonFiniteSamples)
        assertTrue("Clean samples after NaN must recover to finite output", output.all { it.isFinite() })
        assertTrue("Clean tail must contain non-zero recovered signal", output.drop(100).any { kotlin.math.abs(it) > 0.05f })

        // API 34+ prefers single LoudnessEnhancer (0..3000 mB, zero stacking); API 33 keeps DynamicsProcessing
        assertTrue(AndroidLoudnessEnhancerFactory.shouldPreferLoudnessEnhancerInAuto(34))
        assertTrue(AndroidLoudnessEnhancerFactory.shouldPreferLoudnessEnhancerInAuto(36))
        assertFalse(AndroidLoudnessEnhancerFactory.shouldPreferLoudnessEnhancerInAuto(33))

        val le30 = HorusMultiStageDspMapper.computeStageGains(
            params = HorusExternalDspParams(boostEnabled = true, targetGainDb = 30.0f),
            hasDp = false,
            hasLe = true,
            hasEq = false,
            hasBass = false,
            allowFull30DbLeFallback = true,
        )
        assertEquals(3000, le30.loudnessEnhancerMb)
        assertTrue(le30.leEnabled)
        assertFalse(le30.dpEnabled)
        assertFalse(le30.eqEnabled)
    }

    @Test
    fun phase2Hotfix_setBoostIndexDrivesSessionZeroLoudnessEnhancerTo1200_2000_3000Mb() {
        var lastMb = -1
        var lastEnabled = false
        var simulatedVendorCapMb = 3000

        val fakeHandle = object : HorusEffectHandle {
            override val backendType: AudioEffectBackend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO
            override fun setTargetGainMillibels(mb: Int): AudioEffectStatus {
                lastMb = mb
                return AudioEffectStatus.UPDATED
            }

            override fun setEnabled(enabled: Boolean): AudioEffectStatus {
                lastEnabled = enabled
                return if (enabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
            }

            override fun applyDspParams(params: HorusExternalDspParams): AudioEffectStatus {
                val stages = HorusMultiStageDspMapper.computeStageGains(
                    params = params,
                    hasDp = false,
                    hasLe = true,
                    hasEq = false,
                    hasBass = false,
                    allowFull30DbLeFallback = true,
                )
                lastMb = stages.loudnessEnhancerMb
                lastEnabled = stages.leEnabled
                return if (stages.leEnabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
            }

            override fun hasControl(): Boolean = true
            override fun readBackTargetGainMillibels(): Int = lastMb.coerceAtMost(simulatedVendorCapMb)
            override fun isVendorClamped(): Boolean = readBackTargetGainMillibels() + 50 < lastMb
            override fun release(): AudioEffectStatus = AudioEffectStatus.RELEASED
        }

        val factory = object : HorusAudioEffectFactory {
            override fun createForSession(
                sessionId: AudioSessionId,
                onControlLost: (AudioSessionId) -> Unit,
            ): Result<HorusEffectHandle> = Result.success(fakeHandle)

            override fun createVerifiedGlobalSessionZero(
                onControlLost: (AudioSessionId) -> Unit,
            ): Result<HorusEffectHandle> = Result.success(fakeHandle)
        }

        val engine = HorusVolumeBoostEngine(effectFactory = factory)
        val route = DeviceRouteKey("xiaomi", "23117RA68G", 36, "Phone Speaker")
        engine.setUserGlobalStackEnabled(true, route, "hotfix-test")

        fun awaitState(expectedIndex: Int, expectedMb: Int) {
            val deadline = System.currentTimeMillis() + 2000L
            while (System.currentTimeMillis() < deadline) {
                val s = engine.state.value
                if (s.boostIndex == expectedIndex && s.targetGainMb.millibels == expectedMb && lastMb == expectedMb && lastEnabled) {
                    return
                }
                Thread.sleep(10L)
            }
        }

        engine.setBoostIndex(enabled = true, boostIndex = 200, extremeOptIn = ExtremeBoostOptIn(true))
        awaitState(200, 1200)
        assertEquals(1200, lastMb)
        assertTrue(lastEnabled)
        assertEquals(1200, engine.state.value.readBackGainMb)
        assertFalse(engine.state.value.vendorClamped)

        engine.setBoostIndex(enabled = true, boostIndex = 500, extremeOptIn = ExtremeBoostOptIn(true))
        awaitState(500, 2000)
        assertEquals(2000, lastMb)
        assertTrue(lastEnabled)
        assertEquals(2000, engine.state.value.readBackGainMb)
        assertFalse(engine.state.value.vendorClamped)

        engine.setBoostIndex(enabled = true, boostIndex = 1000, extremeOptIn = ExtremeBoostOptIn(true))
        awaitState(1000, 3000)
        assertEquals(3000, lastMb)
        assertTrue(lastEnabled)
        assertEquals(3000, engine.state.value.readBackGainMb)
        assertFalse(engine.state.value.vendorClamped)

        // Verify vendor clamping detection when readBack < requested
        simulatedVendorCapMb = 1500
        engine.setBoostIndex(enabled = true, boostIndex = 900, extremeOptIn = ExtremeBoostOptIn(true))
        awaitState(900, 2800)
        assertEquals(1500, engine.state.value.readBackGainMb)
        assertTrue(engine.state.value.vendorClamped)

        engine.releaseAll()
    }
}
