package com.horus.audiocompanion.audio

import com.horus.audiocompanion.audio.anc.AncFeatureClass
import com.horus.audiocompanion.audio.anc.AudioRouteLatencyBreakdown
import com.horus.audiocompanion.audio.anc.DualMicAcquisitionStatus
import com.horus.audiocompanion.audio.anc.DualMicrophoneAcquisitionEvaluator
import com.horus.audiocompanion.audio.anc.LatencyMeasurementProvenance
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.BroadcastRateLimiter
import com.horus.audiocompanion.audio.boost.HorusBoostProbeSuite
import com.horus.audiocompanion.audio.boost.HorusVolumeBoostEngine
import com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory
import com.horus.audiocompanion.bluetooth.EarbudsCatalogParser
import com.horus.audiocompanion.bluetooth.EarbudsIdentityResolver
import com.horus.audiocompanion.bluetooth.FastPairDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class HorusM1RecoveryAndAncTest {

    @Test
    fun ownedPcmProbe_997HzAtMinus30Dbfs_measuresExact0_3_6dBDelta() {
        val results = HorusBoostProbeSuite.runOwnedPcmProbe(
            gainsDb = listOf(0.0f, 3.0f, 6.0f),
            sampleRate = 48000,
            signalFreqHz = 997.0,
            baselineDbfs = -30.0f,
        )
        assertEquals(3, results.size)
        results.forEach { p ->
            assertTrue("Probe point failed: $p", p.passed)
            assertFalse("Unexpected clipping at +${p.requestedGainDb} dB", p.clippingDetected)
            assertTrue(
                "Expected measured delta within 0.35 dB of ${p.requestedGainDb}, got ${p.measuredDigitalDeltaDb}",
                abs(p.deltaErrorDb) <= 0.35f,
            )
            assertTrue("True peak must stay <= -0.95 dBTP, got ${p.truePeakDbfs}", p.truePeakDbfs <= -0.95f)
        }
    }

    @Test
    fun truePeakLimiter_suppressesIntersampleOvershootOnFsOver4Sine() {
        val isp = HorusBoostProbeSuite.runTruePeakIntersampleProbe(sampleRate = 48000)
        assertTrue("True-peak ISP probe failed: $isp", isp.passed)
        assertFalse(isp.clippingDetected)
        assertTrue("True peak must stay <= -0.90 dBTP, got ${isp.truePeakDbfs}", isp.truePeakDbfs <= -0.90f)
        assertTrue("Expected active limiter gain reduction > 0.5 dB, got ${isp.limiterGainReductionDb}", isp.limiterGainReductionDb > 0.5f)
    }

    @Test
    fun sessionZeroGlobalMix_isNeverFalselyEnabled() {
        val engine = HorusVolumeBoostEngine(
            effectFactory = AndroidLoudnessEnhancerFactory(),
            enableGlobalMixByDefault = false,
        )
        engine.setGlobalMixEnabled(true)
        assertTrue(engine.awaitIdleForTest(1000L))
        assertEquals(AudioEffectStatus.UNSUPPORTED, engine.state.value.activeStatus)
        engine.shutdown()
    }

    @Test
    fun broadcastRateLimiter_blocksFloodBurstsAndAllowsAfterWindow() {
        val limiter = BroadcastRateLimiter(maxEventsPerWindow = 3, windowMs = 1_000L)
        assertTrue(limiter.allow(nowMs = 100L))
        assertTrue(limiter.allow(nowMs = 200L))
        assertTrue(limiter.allow(nowMs = 300L))
        assertFalse("4th event within 1s window must be rate-limited", limiter.allow(nowMs = 400L))
        assertTrue("Event after window expiry must be allowed", limiter.allow(nowMs = 1_250L))
    }

    @Test
    fun dualMicVirtualAnc_detectsRedmiClassicBluetoothConflictAndEnforcesSafetyBypass() {
        val measuredBtLatency = AudioRouteLatencyBreakdown(
            builtInMicCaptureMs = 10.0f,
            dspProcessingMs = 0.25f,
            outputBufferMs = 21.3f,
            bluetoothTransportMs = 140.0f,
            measuredRoundTripLoopMs = 171.55f,
            sampleRateHz = 48_000,
            provenance = LatencyMeasurementProvenance.LOOPBACK_IMPULSE_MEASURED,
        )
        val btReport = DualMicrophoneAcquisitionEvaluator.evaluate(
            builtInMicLabel = "Redmi Note 13 Pro Mic",
            headsetMicLabel = "Redmi Buds 4 Lite (bt_sco_hs)",
            activeOutputRoute = "Redmi Buds 4 Lite (Bluetooth A2DP)",
            outputIsBluetoothClassicA2dp = true,
            outputIsWiredOrUsb = false,
            hasRecordAudioPermission = true,
            measuredLatency = measuredBtLatency,
        )
        assertEquals(DualMicAcquisitionStatus.ROUTE_CONFLICT_HFP_DROPS_A2DP, btReport.status)
        assertTrue(btReport.selectingHeadsetMicForcesHfp)
        assertFalse(btReport.antiNoiseGenerationAllowed)
        assertFalse(btReport.latencyBreakdown.satisfiesBroadbandCausality)

        val singleMicReport = DualMicrophoneAcquisitionEvaluator.evaluate(
            builtInMicLabel = "Phone Mic",
            headsetMicLabel = null,
            activeOutputRoute = "Wired Headphones",
            outputIsBluetoothClassicA2dp = false,
            outputIsWiredOrUsb = true,
            hasRecordAudioPermission = true,
            measuredLatency = AudioRouteLatencyBreakdown.UNMEASURED,
        )
        assertEquals(DualMicAcquisitionStatus.DEGRADED_SINGLE_MIC_ONLY, singleMicReport.status)
        assertFalse(singleMicReport.simultaneousCaptureSupported)
        assertFalse(singleMicReport.antiNoiseGenerationAllowed)

        val measuredWired475Ms = AudioRouteLatencyBreakdown(
            builtInMicCaptureMs = 4.0f,
            dspProcessingMs = 0.25f,
            outputBufferMs = 0.5f,
            bluetoothTransportMs = 0.0f,
            measuredRoundTripLoopMs = 4.75f,
            sampleRateHz = 48_000,
            provenance = LatencyMeasurementProvenance.LOOPBACK_IMPULSE_MEASURED,
        )
        val wiredCausalReport = DualMicrophoneAcquisitionEvaluator.evaluate(
            builtInMicLabel = "Phone External Ref Mic",
            headsetMicLabel = "USB-C Probe Error Mic",
            activeOutputRoute = "USB-C Low-Latency Headset",
            outputIsBluetoothClassicA2dp = false,
            outputIsWiredOrUsb = true,
            hasRecordAudioPermission = true,
            measuredLatency = measuredWired475Ms,
        )
        assertEquals(DualMicAcquisitionStatus.BYPASSED_CAUSALITY_EXCEEDED, wiredCausalReport.status)
        assertEquals(AncFeatureClass.EXPERIMENTAL_VIRTUAL_ANC, wiredCausalReport.featureClass)
        assertFalse(wiredCausalReport.antiNoiseGenerationAllowed)
        assertTrue(wiredCausalReport.narrowbandPeriodicExperimentAllowed)
    }

    @Test
    fun redmiBuds4Lite_verifiedFastPairModelId08C750_resolvesFromCatalog() {
        val candidates = listOf(
            File("src/main/assets/earbuds_catalog.json"),
            File("app/src/main/assets/earbuds_catalog.json"),
        )
        val raw = candidates.first { it.exists() }.readText(Charsets.UTF_8)
        val entries = EarbudsCatalogParser.parse(raw).entries
        val resolver = EarbudsIdentityResolver(entries)

        val fp = FastPairDecoder.decode(byteArrayOf(0x08, 0xC7.toByte(), 0x50))
        val resolved = resolver.resolve(bluetoothName = null, fastPairModelIdHex = fp.modelIdHex)
        assertTrue(resolved.isCatalogMatch)
        assertEquals("M2231E1", resolved.modelId)
        assertEquals("Xiaomi Redmi Buds 4 Lite", resolved.displayName)
    }
}
