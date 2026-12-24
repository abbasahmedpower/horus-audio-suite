package com.horus.audiocompanion.ai

import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.BoostZone
import com.horus.audiocompanion.audio.boost.ExtremeBoostOptIn
import com.horus.audiocompanion.audio.boost.HorusDigitalLoudnessMeter
import com.horus.audiocompanion.audio.boost.HorusExtremeBoostCurve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.sin

/**
 * R12-Fix4 Verification Suite:
 * - Section 11.1: 0..1000% -> 0..+30.0 dB boost curve, monotonicity, Extreme opt-in sole unlock gate.
 * - Section 11.2 & 11.3: Stage profile bounds + deterministic audio fixture digital loudness measurements.
 * - Section 11.4: OEM LoudnessEnhancer 0..3000 mB fallback & vendor clamping read-back.
 * - Section 11.5: HorusAiRuntimeHub backend selection, model-pack SHA-256/tensor/ABI validation, shutdown.
 * - Section 11.6: HorusSpeakToChatController state machine, impulse rejection, exact volume restore, mic release.
 * - Section 11.7: Pro Transparency 120 Hz HPF, output bounds, hysteresis, and Hardware ANC truthfulness.
 */
class R12AiAudioAndAncEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- 11.1 Boost Curve & Extreme Opt-In Tests ---

    @Test
    fun boostCurve_exactMandatoryAnchorsMonotonicityAndExtremeOptInGate() {
        val unlocked = ExtremeBoostOptIn(enabled = true)
        val locked = ExtremeBoostOptIn(enabled = false)

        // Exact mandatory anchors when Extreme opt-in is enabled
        assertEquals(0.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(0, unlocked).db, 0.0001f)
        val at100 = HorusExtremeBoostCurve.indexToRequestedGainDb(100, unlocked).db
        assertTrue("100% must be calibrated between 0 and +12 dB, got $at100", at100 in 0.1f..11.9f)
        assertEquals(12.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(200, unlocked).db, 0.0001f)
        assertEquals(20.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(500, unlocked).db, 0.0001f)
        assertEquals(30.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(1000, unlocked).db, 0.0001f)

        // Strict monotonicity across 0..1000 with no NaN/Inf
        var prevDb = -1.0f
        for (idx in 0..1000 step 5) {
            val db = HorusExtremeBoostCurve.indexToRequestedGainDb(idx, unlocked).db
            assertTrue("Gain must be finite at $idx", db.isFinite())
            assertTrue("Curve must be monotonic: $db < $prevDb at $idx", db >= prevDb)
            prevDb = db
        }

        // Invalid inputs handled deterministically
        assertEquals(0.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(-50, unlocked).db, 0.0001f)
        assertEquals(30.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(9999, unlocked).db, 0.0001f)
        assertEquals(0, HorusExtremeBoostCurve.requestedGainDbToIndex(Float.NaN).value)
        assertEquals(0, HorusExtremeBoostCurve.requestedGainDbToIndex(Float.NEGATIVE_INFINITY).value)

        // Extreme remains locked at 500% (+20 dB) until explicit opt-in, then unlocks to 1000% (+30 dB) alone
        assertEquals(500, HorusExtremeBoostCurve.maxAllowedIndex(locked))
        assertEquals(20.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(1000, locked).db, 0.0001f)
        assertEquals(1000, HorusExtremeBoostCurve.maxAllowedIndex(unlocked))
        assertEquals(30.0f, HorusExtremeBoostCurve.indexToRequestedGainDb(1000, unlocked).db, 0.0001f)
        assertEquals(BoostZone.CLEAN, HorusExtremeBoostCurve.zoneForIndex(200))
        assertEquals(BoostZone.PRO_TURBO, HorusExtremeBoostCurve.zoneForIndex(500))
        assertEquals(BoostZone.EXTREME, HorusExtremeBoostCurve.zoneForIndex(1000))
    }

    // --- 11.2 & 11.3 Processing Profile & Digital Loudness Measurements ---

    @Test
    fun dynamicsStageProfile_andDigitalLoudnessMeasurements_verifyGainIncreaseAndSignalIntegrity() {
        val extremeProfile = HorusExtremeBoostCurve.resolveDynamicsStageProfile(30.0f)
        assertEquals(BoostZone.EXTREME, extremeProfile.zone)
        assertTrue(extremeProfile.limiterEnabled)
        assertEquals(-0.2f, extremeProfile.limiterThresholdDbfs, 0.0001f)
        assertEquals(50.0f, extremeProfile.limiterRatio, 0.0001f)
        assertEquals(0.5f, extremeProfile.limiterAttackMs, 0.0001f)
        assertEquals(55.0f, extremeProfile.limiterReleaseMs, 0.0001f)
        assertEquals(0.0f, extremeProfile.limiterPostGainDb, 0.0001f)
        assertTrue("Pre-limiter MBC make-up gain must stay bounded", extremeProfile.mbcPostGainDb in 0.0f..6.0f)

        // Quiet source fixture (-30 dBFS 1 kHz sine, 4096 samples @ 48 kHz)
        val sr = 48_000
        val quietAmp = HorusDigitalLoudnessMeter.dbToLinear(-30.0f)
        val quietIn = FloatArray(4096) { i -> (quietAmp * sin(2.0 * PI * 1000.0 * i / sr)).toFloat() }
        val outBuf = FloatArray(4096)

        val m0 = HorusDigitalLoudnessMeter.processAndMeasure(quietIn, outBuf, 0.0f, sr)
        val m12 = HorusDigitalLoudnessMeter.processAndMeasure(quietIn, outBuf, 12.0f, sr)
        val m20 = HorusDigitalLoudnessMeter.processAndMeasure(quietIn, outBuf, 20.0f, sr)
        val m30 = HorusDigitalLoudnessMeter.processAndMeasure(quietIn, outBuf, 30.0f, sr)

        assertFalse(m30.hasNonFiniteSamples)
        assertTrue("Quiet fixture RMS must increase from 0 to +12 dB", m12.outputRmsDbfs > m0.outputRmsDbfs + 8.0f)
        assertTrue("Quiet fixture RMS must increase from +12 to +20 dB", m20.outputRmsDbfs > m12.outputRmsDbfs + 2.0f)
        assertTrue("Quiet fixture RMS must increase from +20 to +30 dB", m30.outputRmsDbfs > m20.outputRmsDbfs + 1.0f)
        assertTrue("LUFS must increase across boost levels", m30.approxLufs > m0.approxLufs + 10.0f)
        assertTrue("Sample peak must remain <= 0.0 dBFS", m30.samplePeakDbfs <= 0.01f)

        // Loud source fixture (-6 dBFS) triggers compression/limiting cleanly without NaN
        val loudAmp = HorusDigitalLoudnessMeter.dbToLinear(-6.0f)
        val loudIn = FloatArray(4096) { i -> (loudAmp * sin(2.0 * PI * 440.0 * i / sr)).toFloat() }
        val loud30 = HorusDigitalLoudnessMeter.processAndMeasure(loudIn, outBuf, 30.0f, sr)
        assertFalse(loud30.hasNonFiniteSamples)
        assertTrue("Loud fixture at +30 dB must engage limiter gain reduction", loud30.gainReductionDb > 0.5f)
        assertTrue("Loud fixture peak must remain bounded <= 0 dBFS", loud30.samplePeakDbfs <= 0.01f)

        // Non-finite input detection & sanitization
        val badIn = floatArrayOf(0.1f, Float.NaN, Float.POSITIVE_INFINITY, -0.1f)
        val badOut = FloatArray(4)
        val badSnap = HorusDigitalLoudnessMeter.processAndMeasure(badIn, badOut, 12.0f, sr)
        assertTrue(badSnap.hasNonFiniteSamples)
        assertTrue(badOut.all { it.isFinite() })
    }

    // --- 11.4 OEM LoudnessEnhancer Fallback Tests ---

    @Test
    fun oemLoudnessFallback_maps0To3000MbAndReportsVendorClampingTruthfully() {
        val unlocked = ExtremeBoostOptIn(enabled = true)
        assertEquals(0, HorusExtremeBoostCurve.indexToMillibels(0, unlocked))
        assertEquals(1200, HorusExtremeBoostCurve.indexToMillibels(200, unlocked))
        assertEquals(2000, HorusExtremeBoostCurve.indexToMillibels(500, unlocked))
        assertEquals(3000, HorusExtremeBoostCurve.indexToMillibels(1000, unlocked))

        val clamped = HorusExtremeBoostCurve.evaluateOemReadback(
            requestedMb = 3000,
            appliedMb = 3000,
            readBackMb = 1500,
            applySucceeded = true,
        )
        assertTrue("Vendor clamping to 1500 mB must be reported", clamped.clampedByVendor)
        assertFalse("LoudnessEnhancer must NEVER claim MBC support", clamped.supportsMbc)
        assertEquals(AudioEffectStatus.UPDATED, clamped.status)

        val failed = HorusExtremeBoostCurve.evaluateOemReadback(
            requestedMb = 3000,
            appliedMb = 0,
            readBackMb = null,
            applySucceeded = false,
        )
        assertEquals(AudioEffectStatus.UPDATE_FAILED, failed.status)
    }

    // --- 11.5 AI Runtime Hub & Model Pack Registry Tests ---

    @Test
    fun aiRuntimeHub_selectsCompatibleBackends_rejectsInvalidPacks_andReleasesCleanly() {
        val hub = HorusAiRuntimeHub()

        // DSP_HYBRID_NATIVE is active for VAD, NOT neural
        val vadAdapter = hub.selectBackendFor(HorusAiCapability.VOICE_ACTIVITY_DETECTION)
        assertNotNull(vadAdapter)
        assertEquals(HorusAiBackendType.DSP_HYBRID_NATIVE, vadAdapter?.backendType)
        assertFalse(vadAdapter?.backendType?.isNeuralBackend ?: true)

        // Unsupported neural denoise must NEVER be declared ACTIVE
        assertNull(hub.selectBackendFor(HorusAiCapability.NEURAL_SPEECH_DENOISE))
        val denoiseStatus = hub.telemetry.value.capabilityStatuses[HorusAiCapability.NEURAL_SPEECH_DENOISE]
        assertEquals(AiBackendAvailability.PENDING_RUNTIME_OR_MODEL_PACK, denoiseStatus?.availability)
        assertFalse(hub.telemetry.value.desktopBridgeActive)

        // Multiple subscribers share hub without duplicate pipelines
        assertEquals(1, hub.subscribeFeature("speak_to_chat"))
        assertEquals(2, hub.subscribeFeature("pro_transparency"))
        hub.onMemoryPressure(true)
        assertTrue(hub.telemetry.value.memoryPressureActive)

        // Model pack SHA-256, magic bytes, tensor contract, ABI, and corruption validation
        val modelsDir = tempFolder.newFolder("ai_models")
        val validBytes = byteArrayOf(0x18, 0x00, 0x00, 0x00, 'T'.code.toByte(), 'F'.code.toByte(), 'L'.code.toByte(), '3'.code.toByte(), 0x01, 0x02)
        val validFile = File(modelsDir, "scene_v1.tflite").apply { writeBytes(validBytes) }
        val sha256 = MessageDigest.getInstance("SHA-256").digest(validBytes).joinToString("") { "%02x".format(it) }

        val registry = AiModelPackRegistry(modelsDir = modelsDir)
        val validSpec = AiModelPackSpec(
            id = "scene-v1",
            fileName = validFile.name,
            format = AiModelPackFormat.TFLITE,
            backendType = HorusAiBackendType.LITERT_TFLITE,
            supportedCapabilities = setOf(HorusAiCapability.SPECTRAL_SCENE_CLASSIFICATION),
            expectedSha256Hex = sha256,
            maxBytes = 1024L,
            tensorContract = AiTensorContract("audio_in", "logits_out", 16_000, listOf(1, 16_000), setOf("CONV_2D")),
            requiredAbi = "arm64-v8a",
        )
        assertTrue(registry.validatePack(validSpec) is AiModelPackValidationResult.Valid)

        // Corrupted SHA-256 rejected
        val badHash = registry.validatePack(validSpec.copy(expectedSha256Hex = "0".repeat(64)))
        assertTrue(badHash is AiModelPackValidationResult.Rejected)

        // Invalid tensor contract rejected
        val badTensor = registry.validatePack(validSpec.copy(tensorContract = AiTensorContract("", "out", 0, emptyList())))
        assertTrue(badTensor is AiModelPackValidationResult.Rejected)

        // Unsupported ABI rejected
        val badAbi = registry.validatePack(validSpec.copy(requiredAbi = "mips64"))
        assertTrue(badAbi is AiModelPackValidationResult.Rejected)

        // Backend/format mismatch rejected
        val badCombo = registry.validatePack(validSpec.copy(backendType = HorusAiBackendType.SHERPA_ONNX))
        assertTrue(badCombo is AiModelPackValidationResult.Rejected)

        // Shutdown releases all adapters
        hub.shutdown()
        assertTrue(hub.telemetry.value.isShutdown)
        assertNull(hub.selectBackendFor(HorusAiCapability.VOICE_ACTIVITY_DETECTION))
    }

    // --- 11.6 Speak-to-Chat State Machine & Privacy Tests ---

    @Test
    fun speakToChat_rejectsShortImpulse_ducksOnSustainedSpeech_restoresExactVolume_andHandlesMicRelease() {
        val hub = HorusAiRuntimeHub()
        val appliedLevels = mutableListOf<Int>()
        var micReleasedCount = 0
        val controller = HorusSpeakToChatController(
            runtimeHub = hub,
            onApplyHorusMediaLevel = { appliedLevels += it },
            onReleaseMicrophoneHardware = { micReleasedCount++ },
        )

        val sr = 16_000
        val speechFrame = FloatArray(1600) { i -> (0.25f * sin(2.0 * PI * 700.0 * i / sr)).toFloat() }
        val silenceFrame = FloatArray(1600) { 0.0f }

        // Permission denied does not crash and keeps mic inactive
        controller.setConfig(SpeakToChatConfig(enabled = true), hasMicPermission = false)
        assertFalse(controller.snapshot.value.microphoneActive)
        assertEquals("RECORD_AUDIO_PERMISSION_DENIED", controller.snapshot.value.lastError)

        // Enable with permission and set user media level = 73%
        controller.updateHorusMediaLevel(73)
        controller.setConfig(
            SpeakToChatConfig(enabled = true, onsetConfirmationMs = 200L, silenceHoldMs = 1_500L, duckTargetPercent = 15),
            hasMicPermission = true,
        )
        assertTrue(controller.snapshot.value.microphoneActive)

        // 1. Short 100 ms impulse -> SPEECH_CANDIDATE -> back to IDLE without ducking
        assertEquals(SpeakToChatState.SPEECH_CANDIDATE, controller.processAudioFrame(speechFrame, speechFrame.size, 100L, sr))
        assertEquals(SpeakToChatState.IDLE, controller.processAudioFrame(silenceFrame, silenceFrame.size, 100L, sr))
        assertEquals(1, controller.snapshot.value.falsePositiveRejections)
        assertTrue("Short impulse must NOT duck media", appliedLevels.isEmpty())

        // 2. Sustained 200 ms speech -> SPEAKING_DUCKED (ducks to 15%)
        assertEquals(SpeakToChatState.SPEECH_CANDIDATE, controller.processAudioFrame(speechFrame, speechFrame.size, 100L, sr))
        assertEquals(SpeakToChatState.SPEAKING_DUCKED, controller.processAudioFrame(speechFrame, speechFrame.size, 100L, sr))
        assertEquals(15, appliedLevels.last())

        // 3. Silence hold (1500 ms) -> restores exact previous 73% level
        assertEquals(SpeakToChatState.SILENCE_HOLD, controller.processAudioFrame(silenceFrame, silenceFrame.size, 500L, sr))
        assertEquals(SpeakToChatState.SILENCE_HOLD, controller.processAudioFrame(silenceFrame, silenceFrame.size, 500L, sr))
        assertEquals(SpeakToChatState.IDLE, controller.processAudioFrame(silenceFrame, silenceFrame.size, 500L, sr))
        assertEquals(73, appliedLevels.last())

        // 4. Disabling immediately releases microphone
        val prevReleases = micReleasedCount
        controller.disableAndRelease()
        assertFalse(controller.snapshot.value.microphoneActive)
        assertTrue(micReleasedCount > prevReleases)
    }

    // --- 11.7 Pro Transparency, Hysteresis & Hardware ANC Truthfulness Tests ---

    @Test
    fun proTransparency_enforcesHpfOutputBoundsHysteresisAndHardwareAncTruthfulness() {
        val sr = 48_000
        val proc = HorusProTransparencyAndNoiseProcessor(sampleRateHz = sr)

        // Permission denial refuses start cleanly
        assertFalse(proc.start(hasMicPermission = false))
        assertFalse(proc.isActive)

        assertTrue(proc.start(hasMicPermission = true))

        // 1. High-pass attenuates 40 Hz rumble compared to 1 kHz vocal tone
        val lowRumble = FloatArray(1024) { i -> (0.5f * sin(2.0 * PI * 40.0 * i / sr)).toFloat() }
        val vocalTone = FloatArray(1024) { i -> (0.5f * sin(2.0 * PI * 1000.0 * i / sr)).toFloat() }
        val out = FloatArray(1024)

        val rumbleMetrics = proc.processHearThroughFrame(lowRumble, out)
        val vocalMetrics = proc.processHearThroughFrame(vocalTone, out)
        assertTrue("120 Hz HPF must attenuate 40 Hz rumble vs 1 kHz tone", rumbleMetrics.outputRms < vocalMetrics.outputRms)

        // 2. Output strictly bounded within [-0.90, +0.90] even on extreme full-scale input
        val extremeIn = FloatArray(1024) { if (it % 2 == 0) 2.5f else -2.5f }
        val extremeMetrics = proc.processHearThroughFrame(extremeIn, out)
        assertTrue(
            "Output peak ${extremeMetrics.peakAbsOutput} exceeded digital guard 0.90",
            extremeMetrics.peakAbsOutput <= HorusProTransparencyAndNoiseProcessor.OUTPUT_DIGITAL_GUARD_BOUND + 0.0001f,
        )

        // 3. Hysteresis prevents single-frame scene flapping
        proc.stopAndRelease()
        assertTrue(proc.start(hasMicPermission = true))
        val singleNoiseFrame = proc.processHearThroughFrame(lowRumble, out)
        assertEquals(AmbientNoiseScene.QUIET, singleNoiseFrame.detectedScene)

        // 4. Hardware ANC truthfulness: M2231E1 is UNSUPPORTED; unknown device is UNKNOWN
        assertEquals(
            HardwareAncEvidenceState.UNSUPPORTED_OPEN_FIT_HARDWARE,
            proc.resolveHardwareAncStatus("M2231E1", hasVerifiedHardwareAncEvidence = false),
        )
        assertEquals(
            HardwareAncEvidenceState.UNKNOWN_NO_EVIDENCE,
            proc.resolveHardwareAncStatus("Generic-TWS-99", hasVerifiedHardwareAncEvidence = false),
        )

        // 5. Lifecycle cleanup resets active state
        proc.stopAndRelease()
        assertFalse(proc.isActive)
    }
}
