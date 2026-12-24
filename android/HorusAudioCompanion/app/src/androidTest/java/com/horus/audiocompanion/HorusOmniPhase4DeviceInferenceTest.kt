package com.horus.audiocompanion

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.os.Build
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.horus.audiocompanion.ai.AiBackendLifecycleState
import com.horus.audiocompanion.ai.AiModelLifecycleState
import com.horus.audiocompanion.ai.DspHybridNativeBackendAdapter
import com.horus.audiocompanion.ai.HorusAiAudioEnhancementController
import com.horus.audiocompanion.ai.HorusAiEnhancementRuntimeState
import com.horus.audiocompanion.ai.HorusAiRuntimeHub
import com.horus.audiocompanion.ai.HorusAudioEnhancementMode
import com.horus.audiocompanion.ai.LiteRtAiBackend
import com.horus.audiocompanion.ai.OnnxRuntimeAiBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.TensorFlowLite
import java.io.File
import java.io.FileInputStream
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.sin

/**
 * HORUS OMNI Phase 4 — Real Android ARM64 Device-Side Production Model Inference Verification.
 *
 * Verifies provisioned upstream breizhn/DTLN (MIT, commit 1de1f15a8b5b7e1c44905618ff2ef70ca8277fbc)
 * models inside app-private `filesDir/ai_models` using REAL Android ONNX Runtime (1.19.2)
 * AND REAL Android LiteRT (1.4.2) JNI libraries on hardware.
 */
class HorusOmniPhase4DeviceInferenceTest {
    private val tag = "HORUS_P4_DEVICE_AI"

    private val expectedHashes = mapOf(
        "dtln_model_1.onnx" to "22b91cae3855e5a0620e66a917ca6c82c58db0e842c770f58d86751c5e8d4ae3",
        "dtln_model_2.onnx" to "e20c92f9233fccf29cddf86970d0d0161a03aebccc26d6f4d5639c4d5ec2e639",
        "dtln_model_1.tflite" to "91281a38e80fe9fd330e28eda7e16fe4e483ee5199a3e687a099939013c25de0",
        "dtln_model_2.tflite" to "7ae37ec802862d8a65b5cdabfbcbbe22caaf7cd39e79adf574d15837d1520830",
    )

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(8192)
        FileInputStream(file).use { fis ->
            while (true) {
                val r = fis.read(buf)
                if (r <= 0) break
                md.update(buf, 0, r)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun phase4_verifyProvisionedDtlnModels_realOnnxAndLiteRtInferenceOnAndroidArm64() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val modelsDir = File(ctx.filesDir, "ai_models")
        Log.i(tag, "DEVICE=${Build.MODEL} SDK=${Build.VERSION.SDK_INT} ABIS=${Build.SUPPORTED_ABIS.joinToString()} MODELS_DIR=${modelsDir.absolutePath}")
        assertTrue("modelsDir must exist at ${modelsDir.absolutePath}", modelsDir.exists() && modelsDir.isDirectory)

        // 1. Verify every provisioned DTLN file exists & passes exact SHA-256 on device
        for ((name, expectedSha) in expectedHashes) {
            val f = File(modelsDir, name)
            assertTrue("Missing provisioned model file: ${f.absolutePath}", f.exists() && f.isFile)
            val actualSha = sha256(f)
            assertEquals("SHA-256 mismatch on device for $name", expectedSha, actualSha)
            Log.i(tag, "FILE_VERIFIED name=$name bytes=${f.length()} sha256=$actualSha")
        }

        // 2. REAL Android ONNX Runtime 1.19.2 — full 2-stage DTLN execution (model_1 -> model_2)
        val ortInitStart = System.nanoTime()
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(1)
            setInterOpNumThreads(1)
        }
        val s1 = env.createSession(File(modelsDir, "dtln_model_1.onnx").absolutePath, opts)
        val s2 = env.createSession(File(modelsDir, "dtln_model_2.onnx").absolutePath, opts)
        val ortColdInitMs = (System.nanoTime() - ortInitStart) / 1_000_000.0
        Log.i(tag, "ONNX_INIT coldInitMs=${"%.2f".format(ortColdInitMs)} s1In=${s1.inputNames} s1Out=${s1.outputNames} s2In=${s2.inputNames} s2Out=${s2.outputNames}")

        try {
            val s1Inputs = s1.inputNames.toList()
            val s2Inputs = s2.inputNames.toList()
            val magInfo = s1.inputInfo[s1Inputs[0]]!!.info as TensorInfo
            val st1Info = s1.inputInfo[s1Inputs[1]]!!.info as TensorInfo
            val wavInfo = s2.inputInfo[s2Inputs[0]]!!.info as TensorInfo
            val st2Info = s2.inputInfo[s2Inputs[1]]!!.info as TensorInfo
            Log.i(tag, "ONNX_SHAPES s1=(${magInfo.shape.toList()}, ${st1Info.shape.toList()}) s2=(${wavInfo.shape.toList()}, ${st2Info.shape.toList()})")

            val magShape = magInfo.shape.map { if (it <= 0L) 1L else it }.toLongArray()
            val st1Shape = st1Info.shape.map { if (it <= 0L) 1L else it }.toLongArray()
            val wavShape = wavInfo.shape.map { if (it <= 0L) 1L else it }.toLongArray()
            val st2Shape = st2Info.shape.map { if (it <= 0L) 1L else it }.toLongArray()

            val magElems = magShape.fold(1L) { a, b -> a * b }.toInt()
            val st1Elems = st1Shape.fold(1L) { a, b -> a * b }.toInt()
            val wavElems = wavShape.fold(1L) { a, b -> a * b }.toInt()
            val st2Elems = st2Shape.fold(1L) { a, b -> a * b }.toInt()

            val magInput = FloatArray(magElems) { i -> (0.15 * sin(2.0 * PI * i / magElems)).toFloat().let { kotlin.math.abs(it) } }
            var st1Data = FloatArray(st1Elems)
            var st2Data = FloatArray(st2Elems)
            val wavInput = FloatArray(wavElems) { i -> (0.25 * sin(2.0 * PI * 440.0 * i / 16000.0)).toFloat() }

            val ortLatenciesMs = DoubleArray(50)
            for (iter in 0 until 60) {
                val t0 = System.nanoTime()
                OnnxTensor.createTensor(env, FloatBuffer.wrap(magInput), magShape).use { tMag ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(st1Data), st1Shape).use { tSt1 ->
                        s1.run(mapOf(s1Inputs[0] to tMag, s1Inputs[1] to tSt1)).use { r1 ->
                            val maskOut = (r1[0] as OnnxTensor).floatBuffer
                            val maskArr = FloatArray(maskOut.remaining()).also { maskOut.get(it) }
                            val nextSt1 = (r1[1] as OnnxTensor).floatBuffer
                            st1Data = FloatArray(nextSt1.remaining()).also { nextSt1.get(it) }
                            assertTrue("DTLN stage-1 mask must be finite", maskArr.all { it.isFinite() })

                            // Feed stage-2 time-domain frame with stage-1 scaling + recurrent state
                            val stage2In = FloatArray(wavElems) { idx -> wavInput[idx] * maskArr[idx % maskArr.size] }
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(stage2In), wavShape).use { tWav ->
                                OnnxTensor.createTensor(env, FloatBuffer.wrap(st2Data), st2Shape).use { tSt2 ->
                                    s2.run(mapOf(s2Inputs[0] to tWav, s2Inputs[1] to tSt2)).use { r2 ->
                                        val enhOut = (r2[0] as OnnxTensor).floatBuffer
                                        val enhArr = FloatArray(enhOut.remaining()).also { enhOut.get(it) }
                                        val nextSt2 = (r2[1] as OnnxTensor).floatBuffer
                                        st2Data = FloatArray(nextSt2.remaining()).also { nextSt2.get(it) }
                                        assertEquals(wavElems, enhArr.size)
                                        assertTrue("DTLN stage-2 enhanced PCM must be finite", enhArr.all { it.isFinite() })
                                    }
                                }
                            }
                        }
                    }
                }
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
                if (iter >= 10) ortLatenciesMs[iter - 10] = elapsedMs
            }
            val sortedOrt = ortLatenciesMs.sorted()
            val p50Ort = sortedOrt[sortedOrt.size / 2]
            val p95Ort = sortedOrt[(sortedOrt.size * 95) / 100]
            val rtHeapMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024.0 * 1024.0)
            Log.i(tag, "ONNX_DTLN_2STAGE_PASS p50Ms=${"%.3f".format(p50Ort)} p95Ms=${"%.3f".format(p95Ort)} blockShiftMs=8.0 heapMb=${"%.2f".format(rtHeapMb)}")
        } finally {
            runCatching { s1.close() }
            runCatching { s2.close() }
            runCatching { opts.close() }
        }

        // 3. REAL Android LiteRT 1.4.2 — verify TensorFlowLite runtime + both DTLN TFLite stages
        val lrtInitStart = System.nanoTime()
        val lrtVersion = TensorFlowLite.runtimeVersion()
        val iOpts = Interpreter.Options().apply { setNumThreads(1) }
        val i1 = Interpreter(File(modelsDir, "dtln_model_1.tflite"), iOpts)
        val i2 = Interpreter(File(modelsDir, "dtln_model_2.tflite"), iOpts)
        val lrtColdInitMs = (System.nanoTime() - lrtInitStart) / 1_000_000.0
        Log.i(tag, "LITERT_INIT version=$lrtVersion coldInitMs=${"%.2f".format(lrtColdInitMs)} i1In=${i1.inputTensorCount} i2In=${i2.inputTensorCount}")

        try {
            val t1In0 = i1.getInputTensor(0).shape()
            val t1In1 = i1.getInputTensor(1).shape()
            val t1Out0 = i1.getOutputTensor(0).shape()
            val t1Out1 = i1.getOutputTensor(1).shape()
            val t2In0 = i2.getInputTensor(0).shape()
            val t2In1 = i2.getInputTensor(1).shape()
            val t2Out0 = i2.getOutputTensor(0).shape()
            val t2Out1 = i2.getOutputTensor(1).shape()
            Log.i(tag, "LITERT_SHAPES i1=(${t1In0.toList()}, ${t1In1.toList()})->(${t1Out0.toList()}, ${t1Out1.toList()}) i2=(${t2In0.toList()}, ${t2In1.toList()})->(${t2Out0.toList()}, ${t2Out1.toList()})")

            fun elems(shape: IntArray): Int = shape.fold(1) { a, b -> a * b }
            val in1Mag = FloatBuffer.wrap(FloatArray(elems(t1In0)) { 0.1f })
            val in1State = FloatBuffer.wrap(FloatArray(elems(t1In1)))
            val out1Mask = FloatBuffer.allocate(elems(t1Out0))
            val out1State = FloatBuffer.allocate(elems(t1Out1))
            val in2Wav = FloatBuffer.wrap(FloatArray(elems(t2In0)) { i -> (0.2 * sin(2.0 * PI * 440.0 * i / 16000.0)).toFloat() })
            val in2State = FloatBuffer.wrap(FloatArray(elems(t2In1)))
            val out2Enh = FloatBuffer.allocate(elems(t2Out0))
            val out2State = FloatBuffer.allocate(elems(t2Out1))

            val lrtLatenciesMs = DoubleArray(50)
            for (iter in 0 until 60) {
                in1Mag.rewind(); in1State.rewind(); out1Mask.rewind(); out1State.rewind()
                in2Wav.rewind(); in2State.rewind(); out2Enh.rewind(); out2State.rewind()
                val t0 = System.nanoTime()
                i1.runForMultipleInputsOutputs(arrayOf<Any>(in1Mag, in1State), mapOf(0 to out1Mask, 1 to out1State))
                i2.runForMultipleInputsOutputs(arrayOf<Any>(in2Wav, in2State), mapOf(0 to out2Enh, 1 to out2State))
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
                out2Enh.rewind()
                val checkArr = FloatArray(out2Enh.remaining()).also { out2Enh.get(it) }
                assertTrue("LiteRT DTLN stage-2 output must be finite", checkArr.all { it.isFinite() })
                if (iter >= 10) lrtLatenciesMs[iter - 10] = elapsedMs
            }
            val sortedLrt = lrtLatenciesMs.sorted()
            val p50Lrt = sortedLrt[sortedLrt.size / 2]
            val p95Lrt = sortedLrt[(sortedLrt.size * 95) / 100]
            Log.i(tag, "LITERT_DTLN_2STAGE_PASS p50Ms=${"%.3f".format(p50Lrt)} p95Ms=${"%.3f".format(p95Lrt)} blockShiftMs=8.0")
        } finally {
            runCatching { i1.close() }
            runCatching { i2.close() }
        }

        // 4. Verify HORUS runtime hub lifecycle (DISABLED_BY_USER, MODEL_NOT_FOUND, cleanup)
        val hub = HorusAiRuntimeHub(
            initialAdapters = listOf(DspHybridNativeBackendAdapter(), OnnxRuntimeAiBackend(), LiteRtAiBackend()),
        )
        val ctrl = HorusAiAudioEnhancementController(hub)
        ctrl.selectMode(HorusAudioEnhancementMode.AI_ENHANCED)
        assertEquals(HorusAiEnhancementRuntimeState.DISABLED_BY_USER, ctrl.state.value.runtimeState)
        hub.setUserRuntimeEnabled(true)
        assertEquals(AiBackendLifecycleState.BACKEND_READY, hub.telemetry.value.backendDiagnostics.values.first().backendState)
        assertEquals(AiModelLifecycleState.MODEL_NOT_FOUND, hub.telemetry.value.backendDiagnostics.values.first().modelState)
        ctrl.refreshFromRuntimeHub()
        assertEquals(HorusAiEnhancementRuntimeState.DSP_FALLBACK, ctrl.state.value.runtimeState)
        hub.shutdown()
        assertFalse(hub.telemetry.value.microphonePipelineActive)
        Log.i(tag, "PHASE4_DEVICE_INFERENCE_ALL_PASS")
    }
}
