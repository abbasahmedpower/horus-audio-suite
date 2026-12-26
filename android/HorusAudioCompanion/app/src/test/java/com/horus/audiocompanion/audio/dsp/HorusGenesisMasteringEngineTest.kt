package com.horus.audiocompanion.audio.dsp

import com.horus.audiocompanion.audio.inspector.OutputDeviceClass
import com.horus.audiocompanion.bluetooth.ActiveBluetoothCodecSnapshot
import com.horus.audiocompanion.bluetooth.BluetoothCodecStabilityMode
import com.horus.audiocompanion.bluetooth.CodecHardwareSupportStatus
import com.horus.audiocompanion.bluetooth.CodecSwitchOutcome
import com.horus.audiocompanion.bluetooth.HorusBluetoothCodec
import com.horus.audiocompanion.bluetooth.HorusBluetoothCodecHub
import com.horus.audiocompanion.bluetooth.StandardNonRootCodecSwitchBridge
import com.horus.audiocompanion.bluetooth.TelemetrySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class HorusGenesisMasteringEngineTest {

    @Test
    fun genesisDpPlannerDeliversHighPerceivedGainAt50And100Percent() {
        val cfg50 = HorusGenesisMasteringConfig(
            routeProfile = HorusMasteringRouteProfile.DEAD_EARBUD_RESCUE,
            engineMode = HorusMasteringEngineMode.GENESIS_DP,
            boostIndex = 500,
            djPunch = 0.7f,
            loudnessDensity = 0.8f,
            dolbyAtmosDetected = false,
        )
        val plan50 = HorusGenesisDpPlanner.buildPlan(cfg50, vocalProb = 0.8f)
        assertEquals(20.0f, plan50.inputGainDb, 0.05f)
        assertEquals(5, plan50.preEqBandsDb.size)
        assertEquals(5, plan50.mbcBands.size)
        assertEquals(5, plan50.postEqBandsDb.size)
        assertEquals(0.0f, plan50.limiter.postGainDb, 0.0001f)
        assertTrue("MBC postGain should be positive for loudness density", plan50.mbcBands[2].postGainDb > 4.0f)
        assertTrue("50% pre-limiter cumulative chain drive should deliver strong punch (>40 dB, got ${plan50.totalCumulativeDriveDb})", plan50.totalCumulativeDriveDb > 40.0f)

        val plan100 = HorusGenesisDpPlanner.buildPlan(cfg50.copy(boostIndex = 1000, loudnessDensity = 1.0f), vocalProb = 0.8f)
        assertEquals(30.0f, plan100.inputGainDb, 0.05f)
        assertTrue("No single stage may exceed Android 16 30 dB HAL limit", plan100.inputGainDb <= 30.0f)
        assertTrue("PreEQ bands must stay <= 15 dB", plan100.preEqBandsDb.all { it <= 15.0f })
        assertTrue("PostEQ bands must stay <= 15 dB", plan100.postEqBandsDb.all { it <= 15.0f })
        assertEquals(0.0f, plan100.limiter.postGainDb, 0.0001f)
        assertEquals(-70.0f, plan100.mbcBands[0].noiseGateThresholdDb, 0.01f)
        assertTrue("100% pre-limiter cumulative chain drive must reach >= 77 dB without post-limiter clipping (got ${plan100.totalCumulativeDriveDb})", plan100.totalCumulativeDriveDb >= 77.0f)
    }

    @Test
    fun dolbyAtmosCoexistenceAppliesTrimWithoutDisablingBoost() {
        val base = HorusGenesisMasteringConfig(
            routeProfile = HorusMasteringRouteProfile.EARBUDS_HEADPHONES,
            boostIndex = 600,
            dolbyAtmosDetected = false,
        )
        val planNoDolby = HorusGenesisDpPlanner.buildPlan(base)
        val planWithDolby = HorusGenesisDpPlanner.buildPlan(base.copy(dolbyAtmosDetected = true))

        assertFalse(planNoDolby.dolbyTrimApplied)
        assertTrue(planWithDolby.dolbyTrimApplied)
        assertEquals(planNoDolby.inputGainDb, planWithDolby.inputGainDb, 0.01f)
        assertTrue("Dolby coexistence should trim 450Hz/6kHz PreEQ slightly", planWithDolby.preEqBandsDb[1] < planNoDolby.preEqBandsDb[1])
        assertTrue(planWithDolby.preEqBandsDb[3] < planNoDolby.preEqBandsDb[3])
    }

    @Test
    fun sbcOnlyHeadsetNeverFakesLdacAndEnablesSbcHiResRescue() {
        val sbcSnap = ActiveBluetoothCodecSnapshot(
            activeCodecName = "SBC",
            sampleRateHz = 44100,
            bitsPerSample = 16,
            channelMode = "Stereo",
            selectableCodecs = listOf("SBC"),
            source = TelemetrySource.UNKNOWN,
            activeAudioRouteName = "Redmi Buds 4 Lite",
            limitationNote = null,
        )
        val hub = HorusBluetoothCodecHub.evaluateSnapshot(
            snapshot = sbcSnap,
            bluetoothConnected = true,
            preferredCodec = HorusBluetoothCodec.LDAC,
            stabilityMode = BluetoothCodecStabilityMode.MAX_QUALITY,
        )
        assertEquals(HorusBluetoothCodec.SBC, hub.activeCodec)
        assertEquals(CodecHardwareSupportStatus.UNSUPPORTED_BY_HEADSET_HARDWARE, hub.hardwareStatus)
        assertTrue(hub.sbcHiResRescueActive)
        assertEquals(-0.5f, hub.encoderSafeTruePeakDbtp, 0.001f)

        val bridge = StandardNonRootCodecSwitchBridge()
        val outcome = bridge.requestCodecSwitch(HorusBluetoothCodec.LDAC, BluetoothCodecStabilityMode.MAX_QUALITY, hub)
        assertTrue("SBC-only hardware must report HeadsetHardwareUnsupported for LDAC", outcome is CodecSwitchOutcome.HeadsetHardwareUnsupported)

        val plan = HorusGenesisDpPlanner.buildPlan(
            HorusGenesisMasteringConfig(boostIndex = 500, sbcHiResRescueEnabled = hub.sbcHiResRescueActive),
        )
        assertEquals(-0.5f, plan.limiter.thresholdDbfs, 0.001f)
        assertTrue("SBC Air Exciter must lift 16 kHz PostEQ band", plan.postEqBandsDb[4] >= 3.0f)
    }

    @Test
    fun capableLdacHeadsetReportsTruthfulCodecAndPrivilegeBoundary() {
        val ldacSnap = ActiveBluetoothCodecSnapshot(
            activeCodecName = "AAC",
            sampleRateHz = 48000,
            bitsPerSample = 16,
            channelMode = "Stereo",
            selectableCodecs = listOf("SBC", "AAC", "LDAC", "aptX Lossless"),
            source = TelemetrySource.UNKNOWN,
            activeAudioRouteName = "WH-1000XM5",
            limitationNote = null,
        )
        val hub = HorusBluetoothCodecHub.evaluateSnapshot(
            snapshot = ldacSnap,
            bluetoothConnected = true,
            preferredCodec = HorusBluetoothCodec.LDAC,
            stabilityMode = BluetoothCodecStabilityMode.MAX_QUALITY,
        )
        assertEquals(HorusBluetoothCodec.AAC, hub.activeCodec)
        assertFalse(hub.sbcHiResRescueActive)
        assertEquals(-0.3f, hub.encoderSafeTruePeakDbtp, 0.001f)
        assertEquals(CodecHardwareSupportStatus.RESTRICTED_BY_ANDROID_PRIVILEGE, hub.hardwareStatus)

        val bridge = StandardNonRootCodecSwitchBridge()
        val outcome = bridge.requestCodecSwitch(HorusBluetoothCodec.LDAC, BluetoothCodecStabilityMode.MAX_QUALITY, hub)
        assertTrue(outcome is CodecSwitchOutcome.PrivilegedPermissionRequired)
    }

    @Test
    fun routeProfileManagerAutoSwitchesAndPreservesOverrides() {
        val mgr = HorusRouteProfileManager()
        assertEquals(HorusMasteringRouteProfile.DEAD_EARBUD_RESCUE, mgr.resolveProfileForRoute("Bluetooth A2DP"))
        assertEquals(HorusMasteringRouteProfile.SUBWOOFER_PA_DJ, mgr.resolveProfileForRoute("HDMI Line Out"))
        assertEquals(HorusMasteringRouteProfile.EARBUDS_HEADPHONES, mgr.resolveProfileForRoute("Wired Headset"))
        assertEquals(HorusMasteringRouteProfile.PHONE_SPEAKER, mgr.resolveProfileForRoute("Phone Speaker"))

        mgr.setUserOverride("Bluetooth A2DP", HorusMasteringRouteProfile.SUBWOOFER_PA_DJ)
        assertEquals(HorusMasteringRouteProfile.SUBWOOFER_PA_DJ, mgr.resolveProfileForRoute("Bluetooth A2DP"))
    }

    @Test
    fun nanoDspProcessorIsFiniteAndCeilingCompliantAcross44k48k96k() {
        val sampleRates = intArrayOf(44_100, 48_000, 96_000)
        val cfg = HorusGenesisMasteringConfig(
            routeProfile = HorusMasteringRouteProfile.SUBWOOFER_PA_DJ,
            boostIndex = 1000,
            djPunch = 0.85f,
            loudnessDensity = 0.9f,
            bassManagementEnabled = true,
            dynamicEqEnabled = true,
            aiVocalPresenceEnabled = true,
            sbcHiResRescueEnabled = true,
        )
        for (sr in sampleRates) {
            val dsp = HorusGenesisNanoDspProcessor(sampleRateHz = sr)
            dsp.setVocalActivityProbability(0.9f)
            val frames = 1024
            val pcm = FloatArray(frames * 2) { i ->
                val f = i / 2
                (0.5 * sin(2.0 * PI * 440.0 * f / sr)).toFloat()
            }
            dsp.processStereoInterleavedInPlace(pcm, pcm.size, cfg)
            val meters = dsp.meterSnapshot(
                isLivePcm = true,
                vocalPathLabel = "AI_CONTROL_ACTIVE",
                activeBackendLabel = "GENESIS_DP",
            )
            assertTrue("All samples must be finite at $sr Hz", pcm.all { it.isFinite() })
            val maxSample = pcm.maxOf { abs(it) }
            assertTrue("Output peak $maxSample must stay <= 1.0 at $sr Hz", maxSample <= 1.001f)
            assertTrue("TruePeak meter must be finite", meters.truePeakDbtp.isFinite())
            assertTrue("Gain reduction meter must be in [-24..0] dB", meters.gainReductionDb in -24.0f..0.01f)
            assertEquals("AI_CONTROL_ACTIVE", meters.vocalPathLabel)
        }
    }

    @Test
    fun unleashedOverrideNeverForcesAutoVolumeLowering() {
        val warning = HorusSplAndExposureGuard.evaluateWarning(
            splEstimate = SplEstimate.Unknown("No acoustic calibration"),
            effectiveClass = OutputDeviceClass.PERSONAL,
            boostIndex = 1000,
            mediaVolumePercent = 100,
            unleashedOverride = true,
        )
        assertEquals(
            "Unleashed override must stay advisory-only and never trigger blocking volume reduction",
            ExposureWarningLevel.PASSIVE_INDICATOR_AND_DOSE_TRACKING,
            warning.level,
        )
    }

    @Test
    fun pinnedChineseBluetoothSubwooferStaysExternalPaAcrossReconnect() {
        val routeType = com.horus.audiocompanion.audio.inspector.HorusAudioPathInspector.classifyRouteType("Bluetooth A2DP")
        val resolved = com.horus.audiocompanion.audio.inspector.HorusAudioPathInspector.resolveSafeOutputClass(
            requestedClass = OutputDeviceClass.EXTERNAL_SPEAKER_PA,
            routeType = routeType,
            explicitUserConfirmedExternalPa = true,
            routeChangedOrDisconnected = true,
            pinnedExternalPaDevice = true,
        )
        assertEquals(
            "Pinned Chinese BT subwoofer (e.g., DESKTOP-HNQ4HU5) must stay EXTERNAL_SPEAKER_PA on A2DP reconnect",
            OutputDeviceClass.EXTERNAL_SPEAKER_PA,
            resolved,
        )
    }

    @Test
    fun sessionZeroPreampAndBassBoostPropagateAndPreampResetIsIndependent() {
        val base = HorusGenesisMasteringConfig(
            routeProfile = HorusMasteringRouteProfile.SUBWOOFER_PA_DJ,
            boostIndex = 300,
            preampDb = 8.0f,
            bassBoostStrength = 800,
        )
        val planBoosted = HorusGenesisDpPlanner.buildPlan(base)
        val planResetPreamp = HorusGenesisDpPlanner.buildPlan(base.copy(preampDb = 0.0f))

        assertTrue("Preamp must lift Stage 1 InputGain on Session 0", planBoosted.inputGainDb > planResetPreamp.inputGainDb + 5.0f)
        assertEquals(
            "Resetting Preamp to 0 dB must preserve Bass Boost Band-0 contour independently",
            planBoosted.preEqBandsDb[0],
            planResetPreamp.preEqBandsDb[0],
            0.01f,
        )
    }
}
