package com.horus.audiocompanion.audio.anc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin

/**
 * Deliverables 1–7 Verification Suite:
 * - Zero hardcoded latencies (UNMEASURED keeps anti-noise strictly disabled)
 * - DualStreamClockAnalyzer: missing frames, clock drift PPM, duplicate stream rejection
 * - LatencyLab: cross-correlation impulse delay estimator + JSON persistence per device+route
 * - Honest feasibility verdicts (A2DP infeasible, HFP drop infeasible, wired narrowband vs causal)
 * - Engine separation: UI labels NEVER call host noise reduction / call ENC / passthrough "ANC"
 * - Narrowband periodic hum cancellation with secondary-path calibration, -1.0 dBTP limiter,
 *   instant bypass on route change / mic loss / deadline miss / clipping / divergence, zero volume boost
 * - Acceptance report: labels uncalibrated runs "digital-only, acoustic NOT measured"
 */
class HorusVirtualAncLatencyLabTest {

    @Test
    fun unmeasuredLatency_neverUsesHardcodedDefaultsAndDisablesAntiNoise() {
        val unmeasured = DualMicrophoneAcquisitionEvaluator.evaluate(
            builtInMicLabel = "Built-in Mic",
            headsetMicLabel = "USB-C Mic",
            activeOutputRoute = "USB-C Headset",
            outputIsBluetoothClassicA2dp = false,
            outputIsWiredOrUsb = true,
            hasRecordAudioPermission = true,
            measuredLatency = AudioRouteLatencyBreakdown.UNMEASURED,
        )
        assertEquals(DualMicAcquisitionStatus.UNMEASURED, unmeasured.status)
        assertEquals(AncFeasibilityVerdict.UNMEASURED, unmeasured.feasibilityVerdict)
        assertNull(unmeasured.latencyBreakdown.totalLoopLatencyMs)
        assertFalse(unmeasured.antiNoiseGenerationAllowed)
        assertFalse(unmeasured.narrowbandPeriodicExperimentAllowed)
    }

    @Test
    fun dualStreamClockAnalyzer_detectsDuplicateStreamsMissingFramesAndDriftPpm() {
        val sigA = FloatArray(64) { i -> 0.25f * sin(2.0 * PI * 440.0 * i / 48_000.0).toFloat() }
        val sigB = FloatArray(64) { i -> 0.12f * sin(2.0 * PI * 660.0 * i / 48_000.0).toFloat() }

        assertTrue(DualStreamClockAnalyzer.isDuplicateNonSilentStream(sigA, sigA.copyOf(), 64))
        assertFalse(DualStreamClockAnalyzer.isDuplicateNonSilentStream(sigA, sigB, 64))

        // Duplicate stream MUST bypass anti-noise
        val dupReport = DualMicrophoneAcquisitionEvaluator.evaluate(
            builtInMicLabel = "Built-in Mic",
            headsetMicLabel = "USB Mic",
            activeOutputRoute = "USB-C",
            outputIsBluetoothClassicA2dp = false,
            outputIsWiredOrUsb = true,
            hasRecordAudioPermission = true,
            measuredLatency = AudioRouteLatencyBreakdown(
                measuredRoundTripLoopMs = 1.1f,
                provenance = LatencyMeasurementProvenance.LOOPBACK_IMPULSE_MEASURED,
            ),
            duplicateStreamDetected = true,
        )
        assertEquals(DualMicAcquisitionStatus.BYPASSED_DUPLICATE_STREAM, dupReport.status)
        assertFalse(dupReport.antiNoiseGenerationAllowed)

        // Missing frames & clock drift PPM
        assertEquals(48L, DualStreamClockAnalyzer.detectMissingFrames(1000L, 1304L, 256L))
        val drift = DualStreamClockAnalyzer.estimateDriftPpm(
            refFramesDelta = 48_000L,
            refElapsedNs = 1_000_000_000L,
            errFramesDelta = 48_012L, // +250 ppm faster
            errElapsedNs = 1_000_000_000L,
            nominalSampleRateHz = 48_000,
        )
        assertNotNull(drift)
        assertEquals(250.0, drift!!, 1.0)
    }

    @Test
    fun latencyLab_crossCorrelationEstimatorAndJsonStoreRoundTrip() {
        val sr = 48_000
        val pulse = CrossCorrelationDelayEstimator.generateProbePulse(sr, 256, 0.125f)
        val emitOffset = 4_800
        val trueLagSamples = 7_680 // Exactly 160.0 ms (typical Bluetooth A2DP round-trip)
        val recorded = FloatArray(sr)
        for (i in pulse.indices) {
            recorded[emitOffset + trueLagSamples + i] = pulse[i] * 0.6f
        }

        val est = CrossCorrelationDelayEstimator.estimateLag(pulse, recorded, emitOffset, sr)
        assertTrue(est.valid)
        assertEquals(trueLagSamples, est.lagSamples)
        assertEquals(160.0f, est.roundTripMs!!, 0.1f)
        assertTrue(est.correlationPeak > 0.95f)

        // Persist and reload per device+route JSON
        val record = LatencyLabRecord(
            deviceManufacturer = "Xiaomi",
            deviceModel = "23117RA68G",
            androidSdk = 36,
            routeKind = AudioRouteKind.BLUETOOTH_A2DP,
            routeDisplayName = "Redmi Buds 4 Lite (Bluetooth A2DP)",
            measuredRoundTripMs = est.roundTripMs,
            measuredInputBufferMs = 10.67f,
            measuredOutputBufferMs = 21.33f,
            measuredDspBlockMs = 0.40f,
            jitterMs = 4.2f,
            correlationPeak = est.correlationPeak,
            hfpDroppedA2dp = false,
            sampleRateHz = sr,
            measuredAtEpochMs = 1_796_940_000_000L,
            verdict = AncFeasibilityVerdict.INFEASIBLE_BLUETOOTH_A2DP_CAUSALITY,
            honestySummary = "Bluetooth A2DP 160 ms exceeds 1.5 ms broadband ANC budget.",
        )
        val json = LatencyLabStoreCodec.encodeMap(mapOf(record.storageKey to record))
        val restored = LatencyLabStoreCodec.decodeMap(json)[record.storageKey]
        assertNotNull(restored)
        assertEquals(160.0f, restored!!.measuredRoundTripMs!!, 0.1f)
        assertEquals(AncFeasibilityVerdict.INFEASIBLE_BLUETOOTH_A2DP_CAUSALITY, restored.verdict)

        // Silent recording MUST return valid=false (UNMEASURED), never a guessed latency
        val silent = CrossCorrelationDelayEstimator.estimateLag(pulse, FloatArray(sr), emitOffset, sr)
        assertFalse(silent.valid)
        assertNull(silent.roundTripMs)
    }

    @Test
    fun engineSeparation_hostNoiseReductionAndPassthroughNeverClaimAnc() {
        assertFalse(AncFeatureClass.ADAPTIVE_NOISE_REDUCTION.isAncClaimPermitted)
        assertFalse(AncFeatureClass.CALL_NOISE_SUPPRESSION.isAncClaimPermitted)
        assertFalse(AncFeatureClass.AMBIENT_PASSTHROUGH.isAncClaimPermitted)
        assertTrue(AncFeatureClass.ADAPTIVE_NOISE_REDUCTION.honestUiLabel.contains("NOT ANC"))
        assertTrue(AncFeatureClass.CALL_NOISE_SUPPRESSION.honestUiLabel.contains("NOT In-Ear ANC"))
        assertTrue(AncFeatureClass.AMBIENT_PASSTHROUGH.honestUiLabel.contains("NOT ANC"))
    }

    @Test
    fun narrowbandPeriodicNotch_secondaryPathCalibrationSafetyBypassAndAcceptanceReport() {
        // 1) Secondary-path estimation S(z) = [0.0, 0.75, -0.20]
        val trueSec = floatArrayOf(0.0f, 0.75f, -0.20f)
        val est = AndroidSecondaryPathEstimator(taps = 6, mu = 0.25f)
        val hist = FloatArray(3)
        var lcg = 0x1357_2468
        repeat(600) {
            lcg = lcg * 1664525 + 1013904223
            val exc = (((lcg ushr 16) and 0xFFFF) / 32768.0f - 1.0f) * 0.25f
            hist[2] = hist[1]; hist[1] = hist[0]; hist[0] = exc
            val resp = trueSec[0] * hist[0] + trueSec[1] * hist[1] + trueSec[2] * hist[2]
            est.updateSample(exc, resp)
        }
        assertTrue(est.isCalibrated())

        // 2) Enable Narrowband Periodic Notch on measured wired 8.0 ms route (broadband infeasible, narrowband allowed)
        val wired8ms = DualMicrophoneAcquisitionEvaluator.evaluate(
            builtInMicLabel = "Phone Mic",
            headsetMicLabel = "USB-C Mic",
            activeOutputRoute = "USB-C Headset",
            outputIsBluetoothClassicA2dp = false,
            outputIsWiredOrUsb = true,
            hasRecordAudioPermission = true,
            measuredLatency = AudioRouteLatencyBreakdown(
                measuredRoundTripLoopMs = 8.0f,
                provenance = LatencyMeasurementProvenance.LOOPBACK_IMPULSE_MEASURED,
            ),
        )
        assertEquals(AncFeasibilityVerdict.NARROWBAND_PERIODIC_ONLY_CANDIDATE, wired8ms.feasibilityVerdict)
        assertFalse(wired8ms.antiNoiseGenerationAllowed)
        assertTrue(wired8ms.narrowbandPeriodicExperimentAllowed)

        val sr = 16_000.0f
        val humHz = 120.0f
        val notch = HorusNarrowbandAncController(freqHz = humHz, sampleRateHz = sr, mu = 0.05f)
        notch.calibrateSecondaryPath(est.impulseResponseCopy())
        notch.updateRouteFeasibility(wired8ms)
        assertFalse(notch.snapshot().bypassed)
        assertEquals(0.0f, notch.snapshot().volumeCompensationBoostDb, 0.0f) // Never raises volume!

        val yHist = FloatArray(3)
        var earlySq = 0.0
        var lateSq = 0.0
        for (n in 0 until 4000) {
            val hum = (0.30 * sin(2.0 * PI * humHz * n / sr + 0.5)).toFloat()
            val y = notch.predictAntiNoise()
            assertTrue(abs(y) <= HorusNarrowbandAncController.OUTPUT_LIMIT_LINEAR + 1e-5f)
            yHist[2] = yHist[1]; yHist[1] = yHist[0]; yHist[0] = y
            val secOut = trueSec[0] * yHist[0] + trueSec[1] * yHist[1] + trueSec[2] * yHist[2]
            val err = hum + secOut
            notch.adaptWithError(err)
            if (n in 20 until 220) earlySq += err * err
            if (n in 3500 until 3900) lateSq += err * err
        }
        val digitalReductionDb = (10.0 * log10((earlySq / 200.0) / (lateSq / 400.0).coerceAtLeast(1e-12))).toFloat()
        assertTrue("Expected > 15 dB digital narrowband hum reduction, got $digitalReductionDb dB", digitalReductionDb > 15.0f)

        // 3) Safety bypass checks: deadline miss, mic loss, route change
        notch.onDeadlineMissed()
        assertEquals(AncSafetyBypassReason.DEADLINE_MISSED, notch.snapshot().reason)
        assertEquals(0.0f, notch.predictAntiNoise(), 0.0f)

        notch.updateRouteFeasibility(wired8ms)
        notch.onMicLost()
        assertEquals(AncSafetyBypassReason.MIC_LOST, notch.snapshot().reason)

        notch.updateRouteFeasibility(wired8ms)
        notch.onRouteChanged()
        assertEquals(AncSafetyBypassReason.ROUTE_CHANGED, notch.snapshot().reason)

        // 4) Deliverable 7 Acceptance Report MUST label uncalibrated run "digital-only, acoustic NOT measured"
        val digitalOnlyReport = HorusAncAcceptanceReportGenerator.generate(
            deviceLabel = "Xiaomi Redmi Note 13 Pro",
            acquisitionReport = wired8ms,
            digitalResidualReductionDb = digitalReductionDb,
            calibratedCouplerUsed = false,
        )
        assertFalse(digitalOnlyReport.acousticAncVerified)
        assertNull(digitalOnlyReport.acousticResidualReductionDb)
        assertEquals(HorusAncAcceptanceReportGenerator.DIGITAL_ONLY_LABEL, digitalOnlyReport.measurementClassification)

        // Only with calibrated coupler + items 1-3 does acousticAncVerified become true
        val calibratedReport = HorusAncAcceptanceReportGenerator.generate(
            deviceLabel = "Lab Test Rig",
            acquisitionReport = wired8ms,
            digitalResidualReductionDb = digitalReductionDb,
            calibratedCouplerUsed = true,
            calibratedCouplerId = "IEC-60318-4-SIM",
            measuredAcousticReductionDb = 11.4f,
        )
        assertTrue(calibratedReport.acousticAncVerified)
        assertEquals(11.4f, calibratedReport.acousticResidualReductionDb!!, 0.01f)
    }
}
