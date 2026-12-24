package com.horus.audiocompanion.audio.inspector

import com.horus.audiocompanion.audio.boost.AudioEffectBackend
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.BoostMeasurementSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HORUS OMNI Phase 1 — Deterministic unit test suite for [HorusAudioPathInspector].
 * Verifies all 10 required diagnostic reasoning cases, honest UNAVAILABLE telemetry on
 * non-PCM paths, and PERSONAL safety revert on route changes.
 */
class HorusAudioPathInspectorTest {

    @Test
    fun allTenRequiredDiagnosticCases_areDetectedDeterministically() {
        // 1. Requested gain changes but applied gain does not
        val ignored = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                outputDeviceName = "Phone Speaker",
                outputRouteType = OutputRouteType.BUILT_IN_SPEAKER,
                effectStatus = AudioEffectStatus.ENABLED,
                effectEnabled = true,
                effectHasControl = true,
                requestedGainDb = 20.0f,
                appliedOrReadbackGainDb = 0.0f,
            ),
        )
        assertTrue(ignored.findings.any { it.code == AudioPathIssueCode.REQUESTED_GAIN_IGNORED })
        assertFalse(ignored.signalModificationProven)

        // 2. AudioEffect creation fails
        val createFail = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                effectStatus = AudioEffectStatus.CREATION_FAILED,
                requestedGainDb = 12.0f,
            ),
        )
        assertTrue(createFail.findings.any { it.code == AudioPathIssueCode.EFFECT_CREATION_FAILED })
        assertFalse(createFail.signalModificationProven)

        // 3. Effect has no control (e.g., competing booster or Dolby DAP)
        val noCtrl = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                effectStatus = AudioEffectStatus.CONTROL_NOT_GRANTED,
                effectEnabled = true,
                effectHasControl = false,
                requestedGainDb = 20.0f,
            ),
        )
        assertTrue(noCtrl.findings.any { it.code == AudioPathIssueCode.EFFECT_NO_CONTROL })
        assertFalse(noCtrl.signalModificationProven)

        // 4. Selected session does not match player session
        val mismatch = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                audioSessionId = 1001,
                activePlayerSessionId = 2002,
                effectStatus = AudioEffectStatus.ENABLED,
                effectEnabled = true,
                effectHasControl = true,
                requestedGainDb = 12.0f,
                appliedOrReadbackGainDb = 12.0f,
            ),
        )
        assertTrue(mismatch.findings.any { it.code == AudioPathIssueCode.SESSION_MISMATCH })
        assertFalse(mismatch.signalModificationProven)

        // 5. Platform effect unsupported
        val unsupported = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                effectStatus = AudioEffectStatus.UNSUPPORTED,
                requestedGainDb = 12.0f,
            ),
        )
        assertTrue(unsupported.findings.any { it.code == AudioPathIssueCode.PLATFORM_EFFECT_UNSUPPORTED })
        assertFalse(unsupported.signalModificationProven)

        // 6. OEM clamps requested gain
        val clamped = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                effectStatus = AudioEffectStatus.ENABLED,
                effectEnabled = true,
                effectHasControl = true,
                requestedGainDb = 30.0f,
                appliedOrReadbackGainDb = 15.0f,
            ),
        )
        assertTrue(clamped.findings.any { it.code == AudioPathIssueCode.OEM_GAIN_CLAMPED })

        // 7. Output route changes while processing -> reverts EXTERNAL_SPEAKER_PA to PERSONAL
        val routeChanged = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                outputDeviceName = "USB DAC",
                outputRouteType = OutputRouteType.USB_AUDIO,
                outputDeviceClass = OutputDeviceClass.EXTERNAL_SPEAKER_PA,
                routeChangedDuringProcessing = true,
            ),
            explicitUserConfirmedExternalPa = true,
        )
        assertTrue(routeChanged.findings.any { it.code == AudioPathIssueCode.ROUTE_CHANGED_MID_PROCESSING })
        assertEquals(OutputDeviceClass.PERSONAL, routeChanged.effectiveOutputClass)

        // 8. Bluetooth disconnects
        val btDisc = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                outputDeviceName = "Redmi Buds 4 Lite",
                outputRouteType = OutputRouteType.BLUETOOTH_A2DP,
                bluetoothDisconnected = true,
            ),
        )
        assertTrue(btDisc.findings.any { it.code == AudioPathIssueCode.BLUETOOTH_DISCONNECTED })

        // 9. Player releases its session
        val releasedSession = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                audioSessionId = 14337,
                playerSessionReleased = true,
            ),
        )
        assertTrue(releasedSession.findings.any { it.code == AudioPathIssueCode.PLAYER_SESSION_RELEASED })

        // 10. UI remains active after effect has been released
        val staleUi = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                effectStatus = AudioEffectStatus.RELEASED,
                effectReleased = true,
                uiReportsBoostActive = true,
            ),
        )
        assertTrue(staleUi.findings.any { it.code == AudioPathIssueCode.UI_STALE_AFTER_EFFECT_RELEASE })
        assertFalse(staleUi.signalModificationProven)
    }

    @Test
    fun telemetryHonesty_reportsUnavailableOnPlatformPath_andMeasuredOnOwnedPcmPath() {
        val externalTelemetry = HorusAudioPathInspector.buildPcmTelemetry(horusOwnsPcmPath = false)
        assertTrue(externalTelemetry.postDspRmsDbfs is MetricValue.Unavailable)
        assertTrue(externalTelemetry.truePeakDbtp is MetricValue.Unavailable)
        assertTrue(externalTelemetry.gainReductionDb is MetricValue.Unavailable)

        val snap = BoostMeasurementSnapshot(
            requestedGainDb = 20.0f,
            inputRmsDbfs = -24.0f,
            outputRmsDbfs = -10.5f,
            samplePeakDbfs = -1.2f,
            truePeakDbtp = -0.9f,
            approxLufs = -11.2f,
            crestFactorDb = 9.3f,
            gainReductionDb = 6.5f,
            distortionProxyPercent = 0.2f,
            noiseFloorDbfs = -60.0f,
            transientOvershootDb = 0.0f,
            hasNonFiniteSamples = false,
        )
        val pcmTelemetry = HorusAudioPathInspector.buildPcmTelemetry(
            horusOwnsPcmPath = true,
            measuredSnapshot = snap,
            inputPeakDbfs = -18.0f,
            clippingEvents = 0,
            droppedFrames = 0,
            processingTimeMs = 0.42f,
        )
        assertEquals(MetricValue.Measured(-10.5f), pcmTelemetry.postDspRmsDbfs)
        assertEquals(MetricValue.Measured(-0.9f), pcmTelemetry.truePeakDbtp)
        assertEquals(MetricValue.Measured(6.5f), pcmTelemetry.gainReductionDb)
        assertEquals(MetricValue.Measured(false), pcmTelemetry.nonFiniteSamples)

        val report = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                outputDeviceName = "Built-in Speaker",
                outputRouteType = OutputRouteType.BUILT_IN_SPEAKER,
                horusOwnsPcmPath = true,
                processingBackend = AudioEffectBackend.HORUS_PCM_DSP,
                requestedGainDb = 20.0f,
                appliedOrReadbackGainDb = 20.0f,
            ),
            telemetry = pcmTelemetry,
        )
        assertTrue(report.signalModificationProven)
        assertTrue(report.findings.isEmpty())
    }
}
