package com.horus.audiocompanion.audio.anc

import com.horus.audiocompanion.audio.MaskingSoundKind
import com.horus.audiocompanion.bluetooth.TelemetrySource
import com.horus.audiocompanion.capability.CapabilityAccessMode
import com.horus.audiocompanion.capability.DefaultRedmiBuds4LiteRegistry
import com.horus.audiocompanion.capability.DeviceCapabilityRecord
import com.horus.audiocompanion.capability.DeviceCapabilityStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class HorusAcousticIntelligenceTest {

    @Test
    fun multiPulseLoopbackAggregator_computesMedianRttUsAndJitterAndPersistsCodec() {
        val estimates = listOf(
            ImpulseDelayEstimate(lagSamples = 480, roundTripMs = 10.0f, correlationPeak = 0.82f, valid = true),
            ImpulseDelayEstimate(lagSamples = 504, roundTripMs = 10.5f, correlationPeak = 0.85f, valid = true),
            ImpulseDelayEstimate(lagSamples = 528, roundTripMs = 11.0f, correlationPeak = 0.80f, valid = true),
        )
        val agg = CrossCorrelationDelayEstimator.aggregateMultiPulseTrials(estimates)
        assertEquals(3, agg.validTrials)
        assertEquals(10.5f, agg.medianRoundTripMs!!, 0.001f)
        assertEquals(10_500L, agg.medianRoundTripUs)
        assertTrue("Expected positive inter-pulse jitter", (agg.jitterMs ?: 0f) > 0.35f && (agg.jitterMs ?: 0f) < 0.45f)

        val rec = LatencyLabRecord(
            deviceManufacturer = "Xiaomi",
            deviceModel = "23117RA68G",
            androidSdk = 36,
            routeKind = AudioRouteKind.USB_C_HEADSET,
            routeDisplayName = "USB DAC (USB-C Headset)",
            measuredRoundTripMs = agg.medianRoundTripMs,
            measuredInputBufferMs = 4.0f,
            measuredOutputBufferMs = 4.0f,
            measuredDspBlockMs = 0.5f,
            jitterMs = agg.jitterMs,
            correlationPeak = agg.medianCorrelationPeak,
            hfpDroppedA2dp = false,
            sampleRateHz = 48_000,
            measuredAtEpochMs = 1_700_000_000_000L,
            verdict = AncFeasibilityVerdict.NARROWBAND_PERIODIC_ONLY_CANDIDATE,
            honestySummary = "Verified multi-pulse loopback",
            roundTripUs = agg.medianRoundTripUs,
            xrunCount = 2,
            grantedSampleRateHz = 48_000,
            grantedLowLatency = true,
            actualRoutedDeviceName = "USB DAC",
            trialCount = 3,
        )
        val json = LatencyLabStoreCodec.encodeMap(mapOf(rec.storageKey to rec))
        val decoded = LatencyLabStoreCodec.decodeMap(json)[rec.storageKey]
        assertNotNull(decoded)
        assertEquals(10_500L, decoded!!.roundTripUs)
        assertEquals(2, decoded.xrunCount)
        assertEquals(48_000, decoded.grantedSampleRateHz)
        assertTrue(decoded.grantedLowLatency)
        assertEquals("USB DAC", decoded.actualRoutedDeviceName)
        assertEquals(3, decoded.trialCount)
    }

    @Test
    fun hardwareAncRouter_fallsBackHonestlyOnRedmiBuds4Lite_andRoutesVerifiedWritableAncFirst() {
        val redmiDecision = HardwareAncRouter.resolveAncRouting(
            deviceModel = DefaultRedmiBuds4LiteRegistry.TARGET_MODEL,
            capabilities = DefaultRedmiBuds4LiteRegistry.initialRecords(),
            isWiredOrUsbLowLatency = false,
        )
        assertTrue(redmiDecision is HardwareAncRouteDecision.HostFallbackRequired)
        val fallback = redmiDecision as HardwareAncRouteDecision.HostFallbackRequired
        assertTrue(fallback.refusalReason.contains("M2231E1"))
        assertTrue(fallback.availableHostModes.contains(HorusHostAcousticMode.AI_ENVIRONMENTAL_FILTER))
        assertTrue(fallback.availableHostModes.contains(HorusHostAcousticMode.ADAPTIVE_MASKING))
        assertTrue(fallback.availableHostModes.contains(HorusHostAcousticMode.TRANSPARENCY_MODE))
        assertFalse(fallback.availableHostModes.contains(HorusHostAcousticMode.EXPERIMENTAL_PREDICTIVE_TONAL_LAB))

        val writableAncCap = DeviceCapabilityRecord(
            capabilityId = "hardware_anc",
            deviceModel = "Verified ANC Pro",
            firmwareVersion = "1.0",
            evidenceSource = "Verified GATT ANC characteristic",
            verificationMethod = "TEST",
            status = DeviceCapabilityStatus.VERIFIED_SUPPORTED,
            lastVerifiedTimestamp = "2026-12-15",
            accessMode = CapabilityAccessMode.WRITABLE,
            telemetrySource = TelemetrySource.GATT_STANDARD_BAS,
        )
        val hwDecision = HardwareAncRouter.resolveAncRouting(
            deviceModel = "Verified ANC Pro",
            capabilities = listOf(writableAncCap),
        )
        assertTrue(hwDecision is HardwareAncRouteDecision.UseHardwareAnc)
        assertEquals("hardware_anc", (hwDecision as HardwareAncRouteDecision.UseHardwareAnc).capabilityId)
    }

    @Test
    fun aiEnvironmentalFilter_attenuatesLowWindRumble_preservesSpeech_andRespectsMinusOneDbtp() {
        val sr = 48_000
        val filter = AiEnvironmentalFilter(sampleRateHz = sr, speechClarityDb = 3.0f)

        // 40 Hz wind rumble should be heavily attenuated by 120 Hz HPF
        val wind = FloatArray(4096) { i -> 0.5f * sin(2.0 * PI * 40.0 * i / sr).toFloat() }
        val inWindRms = rms(wind)
        filter.processBlockInPlace(wind)
        val outWindRms = rms(wind.copyOfRange(1024, wind.size))
        assertTrue("Expected 40 Hz wind attenuation, in=$inWindRms out=$outWindRms", outWindRms < inWindRms * 0.55f)

        // Loud 2.2 kHz speech must never exceed -1.0 dBTP (0.89125)
        val loudSpeech = FloatArray(1024) { i -> 0.95f * sin(2.0 * PI * 2200.0 * i / sr).toFloat() }
        val limited = filter.processBlockInPlace(loudSpeech)
        assertTrue("Expected limiter to engage on loud speech", limited > 0)
        for (s in loudSpeech) {
            assertTrue("Sample $s exceeded -1.0 dBTP ceiling", abs(s) <= AiEnvironmentalFilter.LIMITER_CEILING_LINEAR + 1e-5f)
        }
    }

    @Test
    fun adaptiveMaskingEngine_enforcesHearingGuardLevelCap() {
        val engine = AdaptiveMaskingEngine()
        val buf = FloatArray(2048)
        engine.fillBlockInPlace(buf, MaskingSoundKind.PINK, requestedLevel = 1.0f)
        for (s in buf) {
            assertTrue(s.isFinite())
            assertTrue("Masking sample $s exceeded hearing-safe ceiling 0.35", abs(s) <= AdaptiveMaskingEngine.MAX_HEARING_SAFE_LEVEL + 1e-4f)
        }
    }

    @Test
    fun acousticSafetyController_enforcesPhaseGate_andTripsDivergenceUnder5Ms() {
        val sr = 48_000
        val safety = AcousticSafetyController(sampleRateHz = sr)
        assertTrue(safety.windowMs() < 5.0f)

        // Must stay bypassed until calibration passes |phi| < 25 deg
        assertTrue(safety.bypassed)
        assertFalse(safety.applyCalibrationGate(phaseErrorDeg = 28.0f, secondaryPathCalibrated = true))
        assertTrue(safety.bypassed)
        assertEquals(0.0f, safety.guardOutputSample(0.1f, 0.05f, 0.5f), 0.0f)

        // Valid calibration (< 25 deg) unlocks controller
        assertTrue(safety.applyCalibrationGate(phaseErrorDeg = 12.0f, secondaryPathCalibrated = true))
        assertFalse(safety.bypassed)

        // Inject diverging residual energy -> trips within < 5 ms (< 240 samples @ 48 kHz)
        var trippedAt = -1
        for (n in 0 until 240) {
            val out = safety.guardOutputSample(baselineSample = 0.15f, residualSample = 0.35f, antiNoiseOut = 0.2f)
            if (safety.bypassed) {
                assertEquals(0.0f, out, 0.0f)
                trippedAt = n + 1
                break
            }
        }
        assertTrue("Expected divergence guard to trip within < 5 ms", trippedAt in 1..239)
        assertEquals(AncSafetyBypassReason.FILTER_DIVERGED, safety.bypassReason)
    }

    private fun rms(buf: FloatArray): Float {
        var sum = 0.0
        for (v in buf) sum += v * v
        return sqrt(sum / buf.size.coerceAtLeast(1)).toFloat()
    }
}
