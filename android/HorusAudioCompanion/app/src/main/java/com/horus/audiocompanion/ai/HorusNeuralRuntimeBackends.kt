package com.horus.audiocompanion.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.FloatBuffer

/**
 * HORUS OMNI Phase 3 — Distinct AI Runtime Lifecycles (Section 5.1).
 * Never collapses model readiness, backend availability, capability policy, and active inference
 * into a single misleading "AI ACTIVE" flag.
 */
enum class AiModelLifecycleState {
    MODEL_NOT_FOUND,
    MODEL_VALIDATING,
    MODEL_LOADING,
    MODEL_READY,
    MODEL_RELEASED,
    MODEL_INVALID,
    MODEL_UNSUPPORTED,
}

enum class AiBackendLifecycleState {
    BACKEND_AVAILABLE,
    BACKEND_INITIALIZING,
    BACKEND_READY,
    UNSUPPORTED_RUNTIME,
    BACKEND_FAILED,
    BACKEND_RELEASED,
}

enum class AiCapabilityDecisionState {
    CAPABILITY_AVAILABLE,
    UNSUPPORTED_TASK,
    DISABLED_BY_USER,
    DSP_FALLBACK,
}

enum class AiInferenceLifecycleState {
    INFERENCE_IDLE,
    INFERENCE_QUEUED,
    INFERENCE_ACTIVE,
    INFERENCE_SUCCEEDED,
    INFERENCE_FAILED,
    INFERENCE_CANCELLED,
}

enum class AiPcmInputSourceState {
    HORUS_OWNED_PCM_READY,
    DETERMINISTIC_TEST_FIXTURE,
    INPUT_SOURCE_UNAVAILABLE,
}

data class AiModelManifest(
    val manifestVersion: Int = 1,
    val modelId: String,
    val displayName: String,
    val modelVersion: String,
    val fileName: String,
    val format: AiModelPackFormat,
    val backendType: HorusAiBackendType,
    val capability: HorusAiCapability,
    val sourceUrl: String,
    val sourceRevision: String,
    val license: String,
    val expectedSha256Hex: String,
    val maxBytes: Long,
    val sampleRateHz: Int,
    val channelCount: Int = 1,
    val inputNames: List<String>,
    val outputNames: List<String>,
    val inputShape: List<Long>,
    val outputShape: List<Long>,
    val allowDynamicBatch: Boolean = false,
    val preprocessingNote: String = "Float32 PCM normalized [-1.0, 1.0]",
    val postprocessingNote: String = "Direct float32 tensor output",
    val minRuntimeVersion: String = "1.0.0",
    val limitations: String = "",
    val isTestOnlyFixture: Boolean = false,
)

data class AiModelLoadReport(
    val loaded: Boolean,
    val modelState: AiModelLifecycleState,
    val backendState: AiBackendLifecycleState,
    val inputNames: List<String> = emptyList(),
    val outputNames: List<String> = emptyList(),
    val inputShape: List<Long> = emptyList(),
    val outputShape: List<Long> = emptyList(),
    val executionProvider: String = "CPU",
    val errorReason: String? = null,
)

data class AiInferenceResult(
    val succeeded: Boolean,
    val inferenceState: AiInferenceLifecycleState,
    val outputData: FloatArray = FloatArray(0),
    val outputShape: LongArray = LongArray(0),
    val latencyMs: Float = 0.0f,
    val sanitizedInputSamples: Int = 0,
    val backendType: HorusAiBackendType,
    val executionProvider: String = "CPU",
    val errorReason: String? = null,
)

data class AiBackendDiagnosticRecord(
    val backendType: HorusAiBackendType,
    val backendState: AiBackendLifecycleState,
    val modelState: AiModelLifecycleState,
    val inferenceState: AiInferenceLifecycleState,
    val loadedModelId: String? = null,
    val loadedModelFormat: AiModelPackFormat? = null,
    val executionProvider: String = "CPU",
    val lastLatencyMs: Float? = null,
    val lastSuccessEpochMs: Long? = null,
    val lastError: String? = null,
    val memoryBudgetBytes: Long = 0L,
)

/**
 * Unified internal contract for real neural inference backends (ONNX Runtime & LiteRT).
 * Extends [HorusAiBackendAdapter] so [HorusAiRuntimeHub] manages a single adapter registry.
 */
interface HorusNeuralInferenceBackend : HorusAiBackendAdapter {
    val backendLifecycleState: AiBackendLifecycleState
    val modelLifecycleState: AiModelLifecycleState
    val inferenceLifecycleState: AiInferenceLifecycleState

    fun loadModel(
        modelFile: File,
        manifest: AiModelManifest,
        maxAllowedMemoryBytes: Long = DEFAULT_MODEL_MEMORY_BUDGET_BYTES,
    ): AiModelLoadReport

    fun runFloatInference(
        inputName: String,
        inputData: FloatArray,
        inputShape: LongArray,
    ): AiInferenceResult

    fun cancelActiveInference()
    fun unloadModel()
    fun diagnosticSnapshot(): AiBackendDiagnosticRecord

    companion object {
        const val DEFAULT_MODEL_MEMORY_BUDGET_BYTES: Long = 64L * 1024L * 1024L
    }
}

/**
 * Real ONNX Runtime Android/JVM backend (`com.microsoft.onnxruntime:onnxruntime-android:1.32.0`).
 * - Single OrtEnvironment + single OrtSession ownership under lock.
 * - CPU execution provider default; validates actual OrtSession input/output metadata.
 * - Sanitizes NaN/Inf inputs before tensor creation; closes OnnxTensor & Result deterministically.
 */
class OnnxRuntimeAiBackend(
    override val supportedCapabilities: Set<HorusAiCapability> = setOf(
        HorusAiCapability.VOICE_ACTIVITY_DETECTION,
        HorusAiCapability.EXTENSIBLE_TASK_INFERENCE,
    ),
) : HorusNeuralInferenceBackend {
    override val backendType: HorusAiBackendType = HorusAiBackendType.SHERPA_ONNX

    private val lock = Any()
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var sessionOptions: OrtSession.SessionOptions? = null
    private var loadedManifest: AiModelManifest? = null
    @Volatile private var cancelRequested = false

    @Volatile override var backendLifecycleState: AiBackendLifecycleState = AiBackendLifecycleState.BACKEND_AVAILABLE
        private set
    @Volatile override var modelLifecycleState: AiModelLifecycleState = AiModelLifecycleState.MODEL_NOT_FOUND
        private set
    @Volatile override var inferenceLifecycleState: AiInferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_IDLE
        private set
    @Volatile private var lastLatencyMs: Float? = null
    @Volatile private var lastSuccessEpochMs: Long? = null
    @Volatile private var lastError: String? = null
    @Volatile private var lastMemoryBudgetBytes: Long = HorusNeuralInferenceBackend.DEFAULT_MODEL_MEMORY_BUDGET_BYTES

    override val availability: AiBackendAvailability
        get() = when {
            backendLifecycleState == AiBackendLifecycleState.BACKEND_RELEASED -> AiBackendAvailability.RELEASED
            backendLifecycleState == AiBackendLifecycleState.UNSUPPORTED_RUNTIME ||
                backendLifecycleState == AiBackendLifecycleState.BACKEND_FAILED -> AiBackendAvailability.UNAVAILABLE
            backendLifecycleState == AiBackendLifecycleState.BACKEND_READY &&
                modelLifecycleState == AiModelLifecycleState.MODEL_READY -> AiBackendAvailability.ACTIVE
            else -> AiBackendAvailability.PENDING_RUNTIME_OR_MODEL_PACK
        }

    override fun initialize(): Boolean = synchronized(lock) {
        if (backendLifecycleState == AiBackendLifecycleState.BACKEND_READY && env != null) {
            return@synchronized true
        }
        backendLifecycleState = AiBackendLifecycleState.BACKEND_INITIALIZING
        lastError = null
        try {
            env = OrtEnvironment.getEnvironment()
            backendLifecycleState = AiBackendLifecycleState.BACKEND_READY
            true
        } catch (err: UnsatisfiedLinkError) {
            backendLifecycleState = AiBackendLifecycleState.UNSUPPORTED_RUNTIME
            lastError = "ONNX native library unavailable: ${err.message}"
            false
        } catch (err: NoClassDefFoundError) {
            backendLifecycleState = AiBackendLifecycleState.UNSUPPORTED_RUNTIME
            lastError = "ONNX runtime class unavailable: ${err.message}"
            false
        } catch (oom: OutOfMemoryError) {
            runCatching { unloadModelLocked() }
            backendLifecycleState = AiBackendLifecycleState.BACKEND_FAILED
            lastError = "ONNX init OOM: ${oom.message}"
            false
        } catch (t: Throwable) {
            backendLifecycleState = AiBackendLifecycleState.BACKEND_FAILED
            lastError = "ONNX init failed: ${t.javaClass.simpleName}: ${t.message}"
            false
        }
    }

    override fun loadModel(
        modelFile: File,
        manifest: AiModelManifest,
        maxAllowedMemoryBytes: Long,
    ): AiModelLoadReport = synchronized(lock) {
        lastMemoryBudgetBytes = maxAllowedMemoryBytes
        if (manifest.format != AiModelPackFormat.ONNX) {
            modelLifecycleState = AiModelLifecycleState.MODEL_UNSUPPORTED
            lastError = "ONNX backend requires ONNX format, got ${manifest.format}"
            return@synchronized AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
        }
        if (!modelFile.exists() || !modelFile.isFile) {
            modelLifecycleState = AiModelLifecycleState.MODEL_NOT_FOUND
            lastError = "Model file missing: ${modelFile.name}"
            return@synchronized AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
        }
        if (modelFile.length() <= 0L || modelFile.length() > maxAllowedMemoryBytes) {
            modelLifecycleState = AiModelLifecycleState.MODEL_UNSUPPORTED
            lastError = "Model size ${modelFile.length()} exceeds budget $maxAllowedMemoryBytes"
            return@synchronized AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
        }
        if (backendLifecycleState != AiBackendLifecycleState.BACKEND_READY) {
            if (!initialize()) {
                return@synchronized AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
            }
        }
        val activeEnv = env ?: return@synchronized AiModelLoadReport(
            false,
            AiModelLifecycleState.MODEL_UNSUPPORTED,
            AiBackendLifecycleState.UNSUPPORTED_RUNTIME,
            errorReason = "OrtEnvironment not initialized",
        )

        unloadModelLocked()
        modelLifecycleState = AiModelLifecycleState.MODEL_LOADING
        lastError = null

        var newOpts: OrtSession.SessionOptions? = null
        var newSession: OrtSession? = null
        try {
            newOpts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(1)
                setInterOpNumThreads(1)
            }
            newSession = activeEnv.createSession(modelFile.absolutePath, newOpts)
            val actualInputs = newSession.inputNames.toList()
            val actualOutputs = newSession.outputNames.toList()
            val firstInputInfo = actualInputs.firstOrNull()?.let { newSession.inputInfo[it]?.info as? TensorInfo }
            val firstOutputInfo = actualOutputs.firstOrNull()?.let { newSession.outputInfo[it]?.info as? TensorInfo }
            val actualInShape = firstInputInfo?.shape?.toList().orEmpty()
            val actualOutShape = firstOutputInfo?.shape?.toList().orEmpty()

            if (manifest.inputNames.isNotEmpty() && !manifest.inputNames.all { it in actualInputs }) {
                throw IllegalArgumentException("Input tensor name mismatch: expected=${manifest.inputNames}, actual=$actualInputs")
            }
            if (manifest.outputNames.isNotEmpty() && !manifest.outputNames.all { it in actualOutputs }) {
                throw IllegalArgumentException("Output tensor name mismatch: expected=${manifest.outputNames}, actual=$actualOutputs")
            }
            if (manifest.inputShape.isNotEmpty() && actualInShape.isNotEmpty()) {
                if (actualInShape.size != manifest.inputShape.size) {
                    throw IllegalArgumentException("Input rank mismatch: expected=${manifest.inputShape}, actual=$actualInShape")
                }
                for (i in actualInShape.indices) {
                    val expectedDim = manifest.inputShape[i]
                    val actualDim = actualInShape[i]
                    val dynamicOk = manifest.allowDynamicBatch && i == 0 && (actualDim <= 0L || expectedDim <= 0L)
                    if (!dynamicOk && expectedDim > 0L && actualDim > 0L && actualDim != expectedDim) {
                        throw IllegalArgumentException("Input shape mismatch at dim $i: expected=$expectedDim, actual=$actualDim")
                    }
                }
            }

            sessionOptions = newOpts
            session = newSession
            loadedManifest = manifest
            modelLifecycleState = AiModelLifecycleState.MODEL_READY
            inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_IDLE
            AiModelLoadReport(
                loaded = true,
                modelState = modelLifecycleState,
                backendState = backendLifecycleState,
                inputNames = actualInputs,
                outputNames = actualOutputs,
                inputShape = actualInShape,
                outputShape = actualOutShape,
                executionProvider = "CPU",
            )
        } catch (oom: OutOfMemoryError) {
            runCatching { newSession?.close() }
            runCatching { newOpts?.close() }
            modelLifecycleState = AiModelLifecycleState.MODEL_INVALID
            backendLifecycleState = AiBackendLifecycleState.BACKEND_FAILED
            lastError = "ONNX model load OOM: ${oom.message}"
            AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
        } catch (t: Throwable) {
            runCatching { newSession?.close() }
            runCatching { newOpts?.close() }
            modelLifecycleState = AiModelLifecycleState.MODEL_INVALID
            lastError = "ONNX load failed: ${t.javaClass.simpleName}: ${t.message}"
            AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
        }
    }

    override fun runFloatInference(
        inputName: String,
        inputData: FloatArray,
        inputShape: LongArray,
    ): AiInferenceResult = synchronized(lock) {
        if (cancelRequested) {
            cancelRequested = false
            inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_CANCELLED
            return@synchronized AiInferenceResult(
                succeeded = false,
                inferenceState = inferenceLifecycleState,
                backendType = backendType,
                errorReason = "Inference cancelled before execution",
            )
        }
        val activeEnv = env
        val activeSession = session
        if (backendLifecycleState != AiBackendLifecycleState.BACKEND_READY ||
            modelLifecycleState != AiModelLifecycleState.MODEL_READY ||
            activeEnv == null || activeSession == null
        ) {
            inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_FAILED
            return@synchronized AiInferenceResult(
                succeeded = false,
                inferenceState = inferenceLifecycleState,
                backendType = backendType,
                errorReason = "ONNX session not ready (backend=$backendLifecycleState, model=$modelLifecycleState)",
            )
        }
        val expectedElems = inputShape.fold(1L) { acc, d -> acc * d.coerceAtLeast(1L) }
        if (inputShape.isEmpty() || inputShape.any { it <= 0L } || expectedElems != inputData.size.toLong()) {
            inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_FAILED
            return@synchronized AiInferenceResult(
                succeeded = false,
                inferenceState = inferenceLifecycleState,
                backendType = backendType,
                errorReason = "Input tensor size ${inputData.size} does not match shape ${inputShape.toList()}",
            )
        }

        var sanitizedCount = 0
        val cleanInput = FloatArray(inputData.size) { i ->
            val v = inputData[i]
            if (v.isFinite()) v else {
                sanitizedCount++
                0.0f
            }
        }

        inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_ACTIVE
        val t0 = System.nanoTime()
        return@synchronized try {
            OnnxTensor.createTensor(activeEnv, FloatBuffer.wrap(cleanInput), inputShape).use { tensor ->
                activeSession.run(mapOf(inputName to tensor)).use { result ->
                    val firstOut = result[0] as? OnnxTensor
                        ?: throw IllegalStateException("Expected OnnxTensor output")
                    val outBuf = firstOut.floatBuffer
                    val outArr = FloatArray(outBuf.remaining())
                    outBuf.get(outArr)
                    val outShape = (firstOut.info as? TensorInfo)?.shape ?: longArrayOf(outArr.size.toLong())
                    val latencyMs = (System.nanoTime() - t0) / 1_000_000.0f
                    lastLatencyMs = latencyMs
                    lastSuccessEpochMs = System.currentTimeMillis()
                    lastError = null
                    inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_SUCCEEDED
                    AiInferenceResult(
                        succeeded = true,
                        inferenceState = inferenceLifecycleState,
                        outputData = outArr,
                        outputShape = outShape,
                        latencyMs = latencyMs,
                        sanitizedInputSamples = sanitizedCount,
                        backendType = backendType,
                        executionProvider = "CPU",
                    )
                }
            }
        } catch (t: Throwable) {
            lastError = "ONNX inference failed: ${t.javaClass.simpleName}: ${t.message}"
            inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_FAILED
            AiInferenceResult(
                succeeded = false,
                inferenceState = inferenceLifecycleState,
                sanitizedInputSamples = sanitizedCount,
                backendType = backendType,
                errorReason = lastError,
            )
        }
    }

    override fun cancelActiveInference() {
        cancelRequested = true
    }

    override fun unloadModel() = synchronized(lock) {
        unloadModelLocked()
    }

    private fun unloadModelLocked() {
        runCatching { session?.close() }
        runCatching { sessionOptions?.close() }
        session = null
        sessionOptions = null
        loadedManifest = null
        if (modelLifecycleState == AiModelLifecycleState.MODEL_READY) {
            modelLifecycleState = AiModelLifecycleState.MODEL_RELEASED
        }
        inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_IDLE
    }

    override fun release() = synchronized(lock) {
        if (backendLifecycleState == AiBackendLifecycleState.BACKEND_RELEASED) return@synchronized
        cancelRequested = true
        unloadModelLocked()
        env = null
        modelLifecycleState = AiModelLifecycleState.MODEL_RELEASED
        backendLifecycleState = AiBackendLifecycleState.BACKEND_RELEASED
    }

    override fun diagnosticSnapshot(): AiBackendDiagnosticRecord = synchronized(lock) {
        AiBackendDiagnosticRecord(
            backendType = backendType,
            backendState = backendLifecycleState,
            modelState = modelLifecycleState,
            inferenceState = inferenceLifecycleState,
            loadedModelId = loadedManifest?.modelId,
            loadedModelFormat = loadedManifest?.format,
            executionProvider = "CPU",
            lastLatencyMs = lastLatencyMs,
            lastSuccessEpochMs = lastSuccessEpochMs,
            lastError = lastError,
            memoryBudgetBytes = lastMemoryBudgetBytes,
        )
    }
}

/**
 * Real LiteRT Android backend (`com.google.ai.edge.litert:litert:1.4.2`).
 * - Single Interpreter ownership under lock with CPU default (1 thread).
 * - Inspects actual FlatBuffer Tensor metadata (name, shape, dataType) on load.
 * - Reports UNSUPPORTED_RUNTIME honestly on host JVMs where Android native `.so` is absent.
 */
class LiteRtAiBackend(
    override val supportedCapabilities: Set<HorusAiCapability> = setOf(
        HorusAiCapability.AMBIENT_NOISE_ANALYSIS,
        HorusAiCapability.SPECTRAL_SCENE_CLASSIFICATION,
        HorusAiCapability.EXTENSIBLE_TASK_INFERENCE,
    ),
) : HorusNeuralInferenceBackend {
    override val backendType: HorusAiBackendType = HorusAiBackendType.LITERT_TFLITE

    private val lock = Any()
    private var interpreter: Interpreter? = null
    private var loadedManifest: AiModelManifest? = null
    @Volatile private var cancelRequested = false

    @Volatile override var backendLifecycleState: AiBackendLifecycleState = AiBackendLifecycleState.BACKEND_AVAILABLE
        private set
    @Volatile override var modelLifecycleState: AiModelLifecycleState = AiModelLifecycleState.MODEL_NOT_FOUND
        private set
    @Volatile override var inferenceLifecycleState: AiInferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_IDLE
        private set
    @Volatile private var lastLatencyMs: Float? = null
    @Volatile private var lastSuccessEpochMs: Long? = null
    @Volatile private var lastError: String? = null
    @Volatile private var lastMemoryBudgetBytes: Long = HorusNeuralInferenceBackend.DEFAULT_MODEL_MEMORY_BUDGET_BYTES

    override val availability: AiBackendAvailability
        get() = when {
            backendLifecycleState == AiBackendLifecycleState.BACKEND_RELEASED -> AiBackendAvailability.RELEASED
            backendLifecycleState == AiBackendLifecycleState.UNSUPPORTED_RUNTIME ||
                backendLifecycleState == AiBackendLifecycleState.BACKEND_FAILED -> AiBackendAvailability.UNAVAILABLE
            backendLifecycleState == AiBackendLifecycleState.BACKEND_READY &&
                modelLifecycleState == AiModelLifecycleState.MODEL_READY -> AiBackendAvailability.ACTIVE
            else -> AiBackendAvailability.PENDING_RUNTIME_OR_MODEL_PACK
        }

    override fun initialize(): Boolean = synchronized(lock) {
        if (backendLifecycleState == AiBackendLifecycleState.BACKEND_READY) {
            return@synchronized true
        }
        backendLifecycleState = AiBackendLifecycleState.BACKEND_INITIALIZING
        lastError = null
        try {
            // Verify LiteRT Java API class & native runtime version probe
            val version = org.tensorflow.lite.TensorFlowLite.runtimeVersion()
            if (version.isNullOrBlank()) {
                backendLifecycleState = AiBackendLifecycleState.UNSUPPORTED_RUNTIME
                lastError = "LiteRT runtimeVersion returned blank"
                return@synchronized false
            }
            backendLifecycleState = AiBackendLifecycleState.BACKEND_READY
            true
        } catch (err: UnsatisfiedLinkError) {
            backendLifecycleState = AiBackendLifecycleState.UNSUPPORTED_RUNTIME
            lastError = "LiteRT native library unavailable on this host: ${err.message}"
            false
        } catch (err: NoClassDefFoundError) {
            backendLifecycleState = AiBackendLifecycleState.UNSUPPORTED_RUNTIME
            lastError = "LiteRT runtime class unavailable: ${err.message}"
            false
        } catch (oom: OutOfMemoryError) {
            runCatching { unloadModelLocked() }
            backendLifecycleState = AiBackendLifecycleState.BACKEND_FAILED
            lastError = "LiteRT init OOM: ${oom.message}"
            false
        } catch (t: Throwable) {
            backendLifecycleState = AiBackendLifecycleState.UNSUPPORTED_RUNTIME
            lastError = "LiteRT init failed: ${t.javaClass.simpleName}: ${t.message}"
            false
        }
    }

    override fun loadModel(
        modelFile: File,
        manifest: AiModelManifest,
        maxAllowedMemoryBytes: Long,
    ): AiModelLoadReport = synchronized(lock) {
        lastMemoryBudgetBytes = maxAllowedMemoryBytes
        if (manifest.format != AiModelPackFormat.TFLITE) {
            modelLifecycleState = AiModelLifecycleState.MODEL_UNSUPPORTED
            lastError = "LiteRT backend requires TFLITE format, got ${manifest.format}"
            return@synchronized AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
        }
        if (!modelFile.exists() || !modelFile.isFile) {
            modelLifecycleState = AiModelLifecycleState.MODEL_NOT_FOUND
            lastError = "Model file missing: ${modelFile.name}"
            return@synchronized AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
        }
        if (modelFile.length() <= 0L || modelFile.length() > maxAllowedMemoryBytes) {
            modelLifecycleState = AiModelLifecycleState.MODEL_UNSUPPORTED
            lastError = "Model size ${modelFile.length()} exceeds budget $maxAllowedMemoryBytes"
            return@synchronized AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
        }
        if (backendLifecycleState != AiBackendLifecycleState.BACKEND_READY) {
            if (!initialize()) {
                return@synchronized AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
            }
        }

        unloadModelLocked()
        modelLifecycleState = AiModelLifecycleState.MODEL_LOADING
        lastError = null

        var newInterpreter: Interpreter? = null
        try {
            val opts = Interpreter.Options().apply {
                setNumThreads(1)
            }
            newInterpreter = Interpreter(modelFile, opts)
            val inTensor = newInterpreter.getInputTensor(0)
            val outTensor = newInterpreter.getOutputTensor(0)
            val actualInShape = inTensor.shape().map { it.toLong() }
            val actualOutShape = outTensor.shape().map { it.toLong() }
            val actualInNames = listOf(inTensor.name())
            val actualOutNames = listOf(outTensor.name())

            if (manifest.inputShape.isNotEmpty() && actualInShape.size != manifest.inputShape.size) {
                throw IllegalArgumentException("LiteRT input rank mismatch: expected=${manifest.inputShape}, actual=$actualInShape")
            }

            interpreter = newInterpreter
            loadedManifest = manifest
            modelLifecycleState = AiModelLifecycleState.MODEL_READY
            inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_IDLE
            AiModelLoadReport(
                loaded = true,
                modelState = modelLifecycleState,
                backendState = backendLifecycleState,
                inputNames = actualInNames,
                outputNames = actualOutNames,
                inputShape = actualInShape,
                outputShape = actualOutShape,
                executionProvider = "CPU",
            )
        } catch (oom: OutOfMemoryError) {
            runCatching { newInterpreter?.close() }
            modelLifecycleState = AiModelLifecycleState.MODEL_INVALID
            backendLifecycleState = AiBackendLifecycleState.BACKEND_FAILED
            lastError = "LiteRT model load OOM: ${oom.message}"
            AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
        } catch (t: Throwable) {
            runCatching { newInterpreter?.close() }
            modelLifecycleState = AiModelLifecycleState.MODEL_INVALID
            lastError = "LiteRT load failed: ${t.javaClass.simpleName}: ${t.message}"
            AiModelLoadReport(false, modelLifecycleState, backendLifecycleState, errorReason = lastError)
        }
    }

    override fun runFloatInference(
        inputName: String,
        inputData: FloatArray,
        inputShape: LongArray,
    ): AiInferenceResult = synchronized(lock) {
        if (cancelRequested) {
            cancelRequested = false
            inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_CANCELLED
            return@synchronized AiInferenceResult(
                succeeded = false,
                inferenceState = inferenceLifecycleState,
                backendType = backendType,
                errorReason = "Inference cancelled before execution",
            )
        }
        val activeInterp = interpreter
        if (backendLifecycleState != AiBackendLifecycleState.BACKEND_READY ||
            modelLifecycleState != AiModelLifecycleState.MODEL_READY ||
            activeInterp == null
        ) {
            inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_FAILED
            return@synchronized AiInferenceResult(
                succeeded = false,
                inferenceState = inferenceLifecycleState,
                backendType = backendType,
                errorReason = "LiteRT interpreter not ready (backend=$backendLifecycleState, model=$modelLifecycleState)",
            )
        }

        var sanitizedCount = 0
        val cleanInput = FloatArray(inputData.size) { i ->
            val v = inputData[i]
            if (v.isFinite()) v else {
                sanitizedCount++
                0.0f
            }
        }

        inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_ACTIVE
        val t0 = System.nanoTime()
        return@synchronized try {
            val outTensor = activeInterp.getOutputTensor(0)
            val outShapeInt = outTensor.shape()
            val outTotal = outShapeInt.fold(1) { acc, d -> acc * d.coerceAtLeast(1) }
            val inBuf = FloatBuffer.wrap(cleanInput)
            val outBuf = FloatBuffer.allocate(outTotal)
            activeInterp.run(inBuf, outBuf)
            outBuf.rewind()
            val outArr = FloatArray(outTotal)
            outBuf.get(outArr)
            val latencyMs = (System.nanoTime() - t0) / 1_000_000.0f
            lastLatencyMs = latencyMs
            lastSuccessEpochMs = System.currentTimeMillis()
            lastError = null
            inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_SUCCEEDED
            AiInferenceResult(
                succeeded = true,
                inferenceState = inferenceLifecycleState,
                outputData = outArr,
                outputShape = outShapeInt.map { it.toLong() }.toLongArray(),
                latencyMs = latencyMs,
                sanitizedInputSamples = sanitizedCount,
                backendType = backendType,
                executionProvider = "CPU",
            )
        } catch (t: Throwable) {
            lastError = "LiteRT inference failed: ${t.javaClass.simpleName}: ${t.message}"
            inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_FAILED
            AiInferenceResult(
                succeeded = false,
                inferenceState = inferenceLifecycleState,
                sanitizedInputSamples = sanitizedCount,
                backendType = backendType,
                errorReason = lastError,
            )
        }
    }

    override fun cancelActiveInference() {
        cancelRequested = true
    }

    override fun unloadModel() = synchronized(lock) {
        unloadModelLocked()
    }

    private fun unloadModelLocked() {
        runCatching { interpreter?.close() }
        interpreter = null
        loadedManifest = null
        if (modelLifecycleState == AiModelLifecycleState.MODEL_READY) {
            modelLifecycleState = AiModelLifecycleState.MODEL_RELEASED
        }
        inferenceLifecycleState = AiInferenceLifecycleState.INFERENCE_IDLE
    }

    override fun release() = synchronized(lock) {
        if (backendLifecycleState == AiBackendLifecycleState.BACKEND_RELEASED) return@synchronized
        cancelRequested = true
        unloadModelLocked()
        modelLifecycleState = AiModelLifecycleState.MODEL_RELEASED
        backendLifecycleState = AiBackendLifecycleState.BACKEND_RELEASED
    }

    override fun diagnosticSnapshot(): AiBackendDiagnosticRecord = synchronized(lock) {
        AiBackendDiagnosticRecord(
            backendType = backendType,
            backendState = backendLifecycleState,
            modelState = modelLifecycleState,
            inferenceState = inferenceLifecycleState,
            loadedModelId = loadedManifest?.modelId,
            loadedModelFormat = loadedManifest?.format,
            executionProvider = "CPU",
            lastLatencyMs = lastLatencyMs,
            lastSuccessEpochMs = lastSuccessEpochMs,
            lastError = lastError,
            memoryBudgetBytes = lastMemoryBudgetBytes,
        )
    }
}
