package com.horus.audiocompanion.ai

import com.horus.audiocompanion.audio.dsp.HorusSplAndExposureGuard
import com.horus.audiocompanion.audio.dsp.SplEstimate
import com.horus.audiocompanion.audio.inspector.AudioPathDiscoverySnapshot
import com.horus.audiocompanion.audio.inspector.AudioPathIssueCode
import com.horus.audiocompanion.audio.inspector.HorusAudioPathInspector
import com.horus.audiocompanion.audio.inspector.OutputDeviceClass
import com.horus.audiocompanion.audio.inspector.OutputRouteType
import com.horus.audiocompanion.audio.boost.AudioEffectBackend
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * HORUS OMNI Phase 3 — Real On-Device AI Runtime, Model Validation, SPSC Front-End,
 * Audio Path Inspector & SPL Exposure Guard Verification Suite.
 */
class HorusOmniPhase3AiRuntimeTest {

    // ---- Minimal valid ONNX IR v7 / opset 13 Relu([1,4] float -> [1,4] float) protobuf builder ----
    private fun encodeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
    }

    private fun writeTag(out: ByteArrayOutputStream, field: Int, wireType: Int) {
        encodeVarint(out, ((field shl 3) or wireType).toLong())
    }

    private fun writeVarintField(out: ByteArrayOutputStream, field: Int, value: Long) {
        writeTag(out, field, 0)
        encodeVarint(out, value)
    }

    private fun writeBytesField(out: ByteArrayOutputStream, field: Int, bytes: ByteArray) {
        writeTag(out, field, 2)
        encodeVarint(out, bytes.size.toLong())
        out.write(bytes)
    }

    private fun writeStringField(out: ByteArrayOutputStream, field: Int, s: String) {
        writeBytesField(out, field, s.toByteArray(Charsets.UTF_8))
    }

    private fun buildTensorValueInfo(name: String, dims: LongArray): ByteArray {
        val shapeOut = ByteArrayOutputStream()
        for (d in dims) {
            val dimOut = ByteArrayOutputStream()
            writeVarintField(dimOut, 1, d) // TensorShapeProto.Dimension.dim_value = 1
            writeBytesField(shapeOut, 1, dimOut.toByteArray()) // TensorShapeProto.dim = 1
        }
        val tensorTypeOut = ByteArrayOutputStream()
        writeVarintField(tensorTypeOut, 1, 1L) // TensorProto.DataType.FLOAT = 1
        writeBytesField(tensorTypeOut, 2, shapeOut.toByteArray()) // TypeProto.Tensor.shape = 2

        val typeProtoOut = ByteArrayOutputStream()
        writeBytesField(typeProtoOut, 1, tensorTypeOut.toByteArray()) // TypeProto.tensor_type = 1

        val viOut = ByteArrayOutputStream()
        writeStringField(viOut, 1, name) // ValueInfoProto.name = 1
        writeBytesField(viOut, 2, typeProtoOut.toByteArray()) // ValueInfoProto.type = 2
        return viOut.toByteArray()
    }

    private fun buildDeterministicReluOnnxBytes(): ByteArray {
        val nodeOut = ByteArrayOutputStream()
        writeStringField(nodeOut, 1, "input_x") // NodeProto.input
        writeStringField(nodeOut, 2, "output_y") // NodeProto.output
        writeStringField(nodeOut, 3, "relu_node") // NodeProto.name
        writeStringField(nodeOut, 4, "Relu") // NodeProto.op_type

        val graphOut = ByteArrayOutputStream()
        writeBytesField(graphOut, 1, nodeOut.toByteArray()) // GraphProto.node = 1
        writeStringField(graphOut, 2, "horus_phase3_test_relu") // GraphProto.name = 2
        writeBytesField(graphOut, 11, buildTensorValueInfo("input_x", longArrayOf(1L, 4L))) // input = 11
        writeBytesField(graphOut, 12, buildTensorValueInfo("output_y", longArrayOf(1L, 4L))) // output = 12

        val opsetOut = ByteArrayOutputStream()
        writeStringField(opsetOut, 1, "") // domain = ""
        writeVarintField(opsetOut, 2, 13L) // version = 13

        val modelOut = ByteArrayOutputStream()
        writeVarintField(modelOut, 1, 7L) // ir_version = 7
        writeBytesField(modelOut, 8, opsetOut.toByteArray()) // opset_import = 8
        writeStringField(modelOut, 2, "horus_phase3_test_fixture") // producer_name = 2
        writeBytesField(modelOut, 7, graphOut.toByteArray()) // graph = 7
        return modelOut.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun onnxRuntimeBackend_loadsRealDeterministicModel_andExecutesRealInference() {
        val tmpDir = Files.createTempDirectory("horus_phase3_onnx").toFile()
        try {
            val onnxBytes = buildDeterministicReluOnnxBytes()
            val modelFile = File(tmpDir, "relu_test_fixture.onnx").apply { writeBytes(onnxBytes) }
            val sha = sha256Hex(onnxBytes)

            val manifest = AiModelManifest(
                modelId = "horus_test_relu_v1",
                displayName = "HORUS Deterministic Relu Test Fixture",
                modelVersion = "1.0.0",
                fileName = modelFile.name,
                format = AiModelPackFormat.ONNX,
                backendType = HorusAiBackendType.SHERPA_ONNX,
                capability = HorusAiCapability.EXTENSIBLE_TASK_INFERENCE,
                sourceUrl = "local://horus-phase3-deterministic-test-fixture",
                sourceRevision = "test-fixture-v1",
                license = "MIT",
                expectedSha256Hex = sha,
                maxBytes = 1024 * 1024L,
                sampleRateHz = 16000,
                channelCount = 1,
                inputNames = listOf("input_x"),
                outputNames = listOf("output_y"),
                inputShape = listOf(1L, 4L),
                outputShape = listOf(1L, 4L),
                isTestOnlyFixture = true,
            )

            // 1. Validate through AiModelPackRegistry
            val registry = AiModelPackRegistry(tmpDir)
            val packSpec = AiModelPackSpec(
                id = manifest.modelId,
                fileName = manifest.fileName,
                format = AiModelPackFormat.ONNX,
                backendType = HorusAiBackendType.SHERPA_ONNX,
                supportedCapabilities = setOf(HorusAiCapability.EXTENSIBLE_TASK_INFERENCE),
                expectedSha256Hex = sha,
                maxBytes = manifest.maxBytes,
                tensorContract = AiTensorContract("input_x", "output_y", 16000, listOf(1, 4)),
            )
            val regRes = registry.validatePack(packSpec)
            assertTrue("Valid ONNX fixture must pass registry validation: $regRes", regRes is AiModelPackValidationResult.Valid)

            // 2. Load & run REAL ONNX Runtime inference
            val backend = OnnxRuntimeAiBackend()
            assertTrue("ONNX Runtime must initialize on JVM", backend.initialize())
            assertEquals(AiBackendLifecycleState.BACKEND_READY, backend.backendLifecycleState)

            val loadReport = backend.loadModel(modelFile, manifest)
            assertTrue("Real ONNX model must load: ${loadReport.errorReason}", loadReport.loaded)
            assertEquals(AiModelLifecycleState.MODEL_READY, loadReport.modelState)
            assertEquals(listOf("input_x"), loadReport.inputNames)
            assertEquals(listOf("output_y"), loadReport.outputNames)
            assertEquals(listOf(1L, 4L), loadReport.inputShape)
            assertEquals(AiInferenceLifecycleState.INFERENCE_IDLE, backend.inferenceLifecycleState)

            // Known input including NaN to verify sanitization + Relu(x) math
            val inf = backend.runFloatInference(
                inputName = "input_x",
                inputData = floatArrayOf(-2.5f, 0.0f, 3.25f, Float.NaN),
                inputShape = longArrayOf(1L, 4L),
            )
            assertTrue("Real ONNX inference must succeed: ${inf.errorReason}", inf.succeeded)
            assertEquals(AiInferenceLifecycleState.INFERENCE_SUCCEEDED, inf.inferenceState)
            assertEquals(1, inf.sanitizedInputSamples)
            assertEquals(4, inf.outputData.size)
            assertEquals(0.0f, inf.outputData[0], 0.0001f)
            assertEquals(0.0f, inf.outputData[1], 0.0001f)
            assertEquals(3.25f, inf.outputData[2], 0.0001f)
            assertEquals(0.0f, inf.outputData[3], 0.0001f)
            assertTrue("Real latency must be >= 0", inf.latencyMs >= 0.0f)

            // 3. Reject wrong tensor name & corrupt ONNX file
            val badManifest = manifest.copy(inputNames = listOf("wrong_name"))
            val mismatch = backend.loadModel(modelFile, badManifest)
            assertFalse("Tensor name mismatch must be rejected", mismatch.loaded)
            assertEquals(AiModelLifecycleState.MODEL_INVALID, mismatch.modelState)

            val corruptFile = File(tmpDir, "corrupt.onnx").apply { writeBytes(byteArrayOf(0x13, 0x37, 0x00, 0x42)) }
            val corruptLoad = backend.loadModel(corruptFile, manifest.copy(fileName = "corrupt.onnx"))
            assertFalse("Malformed ONNX must be rejected by real OrtSession", corruptLoad.loaded)
            assertEquals(AiModelLifecycleState.MODEL_INVALID, corruptLoad.modelState)

            // 4. Clean release prevents use-after-close
            backend.release()
            assertEquals(AiBackendLifecycleState.BACKEND_RELEASED, backend.backendLifecycleState)
            val afterRelease = backend.runFloatInference("input_x", floatArrayOf(1f, 2f, 3f, 4f), longArrayOf(1L, 4L))
            assertFalse("Inference after release must fail cleanly", afterRelease.succeeded)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun modelRegistry_rejectsTraversalOversizedShaMismatchAndBadTfliteMagic() {
        val tmpDir = Files.createTempDirectory("horus_phase3_reg").toFile()
        try {
            val registry = AiModelPackRegistry(tmpDir)
            val contract = AiTensorContract("in", "out", 16000, listOf(1, 4))

            // Path traversal
            val trav = registry.validatePack(
                AiModelPackSpec("p1", "../escape.onnx", AiModelPackFormat.ONNX, HorusAiBackendType.SHERPA_ONNX, setOf(HorusAiCapability.VOICE_ACTIVITY_DETECTION), "00", 1024, contract),
            )
            assertTrue(trav is AiModelPackValidationResult.Rejected)

            // Missing file
            val miss = registry.validatePack(
                AiModelPackSpec("p2", "missing.onnx", AiModelPackFormat.ONNX, HorusAiBackendType.SHERPA_ONNX, setOf(HorusAiCapability.VOICE_ACTIVITY_DETECTION), "00", 1024, contract),
            )
            assertTrue(miss is AiModelPackValidationResult.Rejected)

            // Oversized file
            val bigBytes = ByteArray(2048) { 1 }
            File(tmpDir, "big.onnx").writeBytes(bigBytes)
            val oversized = registry.validatePack(
                AiModelPackSpec("p3", "big.onnx", AiModelPackFormat.ONNX, HorusAiBackendType.SHERPA_ONNX, setOf(HorusAiCapability.VOICE_ACTIVITY_DETECTION), sha256Hex(bigBytes), 1024, contract),
            )
            assertTrue(oversized is AiModelPackValidationResult.Rejected)

            // SHA-256 mismatch
            val badSha = registry.validatePack(
                AiModelPackSpec("p4", "big.onnx", AiModelPackFormat.ONNX, HorusAiBackendType.SHERPA_ONNX, setOf(HorusAiCapability.VOICE_ACTIVITY_DETECTION), "deadbeef", 4096, contract),
            )
            assertTrue(badSha is AiModelPackValidationResult.Rejected)

            // Malformed TFLite (missing TFL3 magic)
            val badTf = "NOT_A_TFLITE_FLATBUFFER".toByteArray()
            File(tmpDir, "bad.tflite").writeBytes(badTf)
            val badMagic = registry.validatePack(
                AiModelPackSpec("p5", "bad.tflite", AiModelPackFormat.TFLITE, HorusAiBackendType.LITERT_TFLITE, setOf(HorusAiCapability.AMBIENT_NOISE_ANALYSIS), sha256Hex(badTf), 4096, contract),
            )
            assertTrue(badMagic is AiModelPackValidationResult.Rejected)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun liteRtBackend_andRuntimeHubLifecycle_defaultOffNoMicNoDesktopBridge() {
        val onnx = OnnxRuntimeAiBackend()
        val litert = LiteRtAiBackend()
        val hub = HorusAiRuntimeHub(
            initialAdapters = listOf(
                DspHybridNativeBackendAdapter(),
                onnx,
                litert,
                PendingExternalAiBackendAdapter(
                    HorusAiBackendType.DESKTOP_LAN_BRIDGE,
                    setOf(HorusAiCapability.EXTENSIBLE_TASK_INFERENCE),
                    disabledByDefault = true,
                ),
            ),
        )
        // Default OFF, zero mic, zero desktop bridge
        assertFalse(hub.telemetry.value.userRuntimeEnabled)
        assertFalse(hub.telemetry.value.microphonePipelineActive)
        assertFalse(hub.telemetry.value.desktopBridgeActive)
        assertEquals(AiPcmInputSourceState.INPUT_SOURCE_UNAVAILABLE, hub.telemetry.value.inputSourceState)

        // Enable runtime toggle -> ONNX initializes cleanly; LiteRT reports truthful status (READY or UNSUPPORTED_RUNTIME on host JVM)
        hub.setUserRuntimeEnabled(true)
        assertTrue(hub.telemetry.value.userRuntimeEnabled)
        assertFalse(hub.telemetry.value.microphonePipelineActive)
        assertFalse(hub.telemetry.value.desktopBridgeActive)
        val onnxDiag = hub.telemetry.value.backendDiagnostics[HorusAiBackendType.SHERPA_ONNX]
        val litertDiag = hub.telemetry.value.backendDiagnostics[HorusAiBackendType.LITERT_TFLITE]
        assertNotNull(onnxDiag)
        assertNotNull(litertDiag)
        assertEquals(AiBackendLifecycleState.BACKEND_READY, onnxDiag!!.backendState)
        assertEquals(AiModelLifecycleState.MODEL_NOT_FOUND, onnxDiag.modelState)
        assertTrue(
            "LiteRT must report BACKEND_READY or UNSUPPORTED_RUNTIME truthfully, got ${litertDiag!!.backendState}",
            litertDiag.backendState == AiBackendLifecycleState.BACKEND_READY ||
                litertDiag.backendState == AiBackendLifecycleState.UNSUPPORTED_RUNTIME,
        )

        // Disable & shutdown
        hub.setUserRuntimeEnabled(false)
        assertFalse(hub.telemetry.value.userRuntimeEnabled)
        hub.shutdown()
        assertTrue(hub.telemetry.value.isShutdown)
    }

    @Test
    fun spscRingBuffer_and48kTo16kResampler_wraparoundOverflowInvalidSanitizationAndAliasRejection() {
        val ring = HorusSpscAudioRingBuffer(capacityPowerOfTwo = 16)
        val input1 = FloatArray(12) { i -> if (i == 5) Float.NaN else i.toFloat() }
        assertEquals(12, ring.offer(input1))
        assertEquals(1L, ring.invalidSamples)

        // Overflow drop policy
        val input2 = FloatArray(10) { 99.0f }
        assertEquals(4, ring.offer(input2))
        assertEquals(1L, ring.overflowCount)
        assertEquals(6L, ring.droppedSamples)

        // Poll & wraparound
        val out = FloatArray(10)
        assertEquals(10, ring.poll(out))
        assertEquals(0.0f, out[5], 0.0001f) // NaN sanitized to 0
        assertEquals(6, ring.availableToRead())

        // Underflow tracking
        val out2 = FloatArray(12)
        assertEquals(6, ring.poll(out2))
        assertEquals(1L, ring.underflowCount)

        // Anti-aliased 48k -> 16k resampler: passband 1 kHz passes cleanly; stopband 14 kHz (> 8 kHz Nyquist) attenuated
        val resamplerPass = Horus48kTo16kResampler()
        val sr = 48_000
        val passIn = FloatArray(480) { i -> sin(2.0 * PI * 1000.0 * i / sr).toFloat() }
        val passOut = FloatArray(160)
        val nPass = resamplerPass.processBlock(passIn, passIn.size, passOut)
        assertEquals(160, nPass)
        val passRms = sqrt(passOut.drop(16).map { it * it }.average()).toFloat()

        val resamplerStop = Horus48kTo16kResampler()
        val stopIn = FloatArray(480) { i -> sin(2.0 * PI * 14000.0 * i / sr).toFloat() }
        val stopOut = FloatArray(160)
        resamplerStop.processBlock(stopIn, stopIn.size, stopOut)
        val stopRms = sqrt(stopOut.drop(16).map { it * it }.average()).toFloat()

        assertTrue("1 kHz passband RMS ($passRms) must be > 0.5", passRms > 0.5f)
        assertTrue("14 kHz stopband RMS ($stopRms) must be strongly attenuated (< 0.15)", stopRms < 0.15f)
    }

    @Test
    fun audioPathInspector_andSplGuard_detectClampingAndRouteRevertToPersonal() {
        val report = HorusAudioPathInspector.inspect(
            AudioPathDiscoverySnapshot(
                outputDeviceName = "Phone Speaker",
                outputRouteType = OutputRouteType.BUILT_IN_SPEAKER,
                audioSessionId = 0,
                activeEffectImplementation = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO.name,
                effectStatus = AudioEffectStatus.ENABLED,
                effectEnabled = true,
                effectHasControl = true,
                uiReportsBoostActive = true,
                requestedGainDb = 30.0f,
                appliedOrReadbackGainDb = 15.0f,
                processingBackend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
            ),
        )
        assertTrue(report.findings.any { it.code == AudioPathIssueCode.OEM_GAIN_CLAMPED })

        // SPL Guard reverts EXTERNAL_SPEAKER_PA -> PERSONAL on route change & never fabricates SPL
        val reverted = HorusSplAndExposureGuard.resolveOutputCeiling(
            requestedClass = OutputDeviceClass.EXTERNAL_SPEAKER_PA,
            requestedCeilingDb = 115.0f,
            routeType = OutputRouteType.BLUETOOTH_A2DP,
            explicitExternalPaConfirmed = true,
            extremeOptIn = com.horus.audiocompanion.audio.boost.ExtremeBoostOptIn(true),
            routeChanged = true,
        )
        assertEquals(OutputDeviceClass.PERSONAL, reverted.effectiveClass)
        assertTrue(reverted.effectiveCeilingDb <= 100.0f)

        val unknownWarn = HorusSplAndExposureGuard.evaluateWarning(
            splEstimate = SplEstimate.Unknown("No calibration"),
            effectiveClass = OutputDeviceClass.PERSONAL,
            boostIndex = 600,
            mediaVolumePercent = 85,
        )
        assertTrue(unknownWarn.isHeuristic)
        assertTrue(unknownWarn.messageEn.isNotBlank() && unknownWarn.messageAr.isNotBlank())
    }
}
