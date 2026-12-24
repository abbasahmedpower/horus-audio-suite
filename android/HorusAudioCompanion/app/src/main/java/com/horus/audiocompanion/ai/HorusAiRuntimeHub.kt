package com.horus.audiocompanion.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.sqrt

enum class HorusAiBackendType(val isNeuralBackend: Boolean, val displayLabel: String) {
    DSP_HYBRID_NATIVE(false, "DSP Hybrid Native (Heuristic)"),
    SHERPA_ONNX(true, "Sherpa-ONNX (Neural)"),
    LITERT_TFLITE(true, "LiteRT / TFLite (Neural)"),
    MEDIAPIPE_AUDIO(true, "MediaPipe Audio (Neural)"),
    DESKTOP_LAN_BRIDGE(true, "Desktop LAN Bridge (Remote, Disabled by Default)"),
}

enum class HorusAiCapability {
    VOICE_ACTIVITY_DETECTION,
    AMBIENT_NOISE_ANALYSIS,
    SPECTRAL_SCENE_CLASSIFICATION,
    NEURAL_SPEECH_DENOISE,
    SPEAK_TO_CHAT_CONTROL,
    ADAPTIVE_ACOUSTIC_MASKING,
    EXTENSIBLE_TASK_INFERENCE,
}

enum class AiBackendAvailability {
    ACTIVE,
    READY,
    PENDING_RUNTIME_OR_MODEL_PACK,
    DISABLED_BY_DEFAULT,
    MEMORY_PRESSURE_PAUSED,
    UNAVAILABLE,
    RELEASED,
}

enum class AiModelPackFormat(val expectedExtension: String) {
    ONNX(".onnx"),
    TFLITE(".tflite"),
}

data class AiTensorContract(
    val inputName: String,
    val outputName: String,
    val sampleRateHz: Int,
    val inputShape: List<Int>,
    val requiredOperators: Set<String> = emptySet(),
)

data class AiModelPackSpec(
    val id: String,
    val fileName: String,
    val format: AiModelPackFormat,
    val backendType: HorusAiBackendType,
    val supportedCapabilities: Set<HorusAiCapability>,
    val expectedSha256Hex: String,
    val maxBytes: Long,
    val tensorContract: AiTensorContract,
    val requiredAbi: String? = null,
    val trustedManifestId: String? = null,
)

sealed class AiModelPackValidationResult {
    data class Valid(
        val spec: AiModelPackSpec,
        val actualBytes: Long,
        val computedSha256Hex: String,
        val provenanceNote: String = "SHA-256 matches expected hash (integrity verified; independent publisher provenance requires signed manifest)",
    ) : AiModelPackValidationResult()

    data class Rejected(val reason: String) : AiModelPackValidationResult()
}

data class VadFrameEvaluation(
    val speechLikelihood: Float,
    val vocalEnergyRms: Float,
    val noiseFloorRms: Float,
    val zeroCrossingRate: Float,
    val backendUsed: HorusAiBackendType,
    val isNeuralInference: Boolean,
)

/**
 * Capability-specific backend adapter contract for [HorusAiRuntimeHub].
 * A backend only declares capabilities it can genuinely execute.
 */
interface HorusAiBackendAdapter {
    val backendType: HorusAiBackendType
    val supportedCapabilities: Set<HorusAiCapability>
    val availability: AiBackendAvailability

    fun initialize(): Boolean
    fun release()
    fun supports(capability: HorusAiCapability): Boolean = capability in supportedCapabilities
    fun evaluateVadFrame(samples: FloatArray, count: Int, sampleRateHz: Int): VadFrameEvaluation? = null
}

/**
 * Always-available deterministic Kotlin/DSP fallback backend.
 * Explicitly marked `isNeuralBackend = false` — NEVER masquerades as neural AI.
 */
class DspHybridNativeBackendAdapter : HorusAiBackendAdapter {
    override val backendType: HorusAiBackendType = HorusAiBackendType.DSP_HYBRID_NATIVE
    override val supportedCapabilities: Set<HorusAiCapability> = setOf(
        HorusAiCapability.VOICE_ACTIVITY_DETECTION,
        HorusAiCapability.AMBIENT_NOISE_ANALYSIS,
        HorusAiCapability.SPECTRAL_SCENE_CLASSIFICATION,
        HorusAiCapability.SPEAK_TO_CHAT_CONTROL,
        HorusAiCapability.ADAPTIVE_ACOUSTIC_MASKING,
    )

    @Volatile
    override var availability: AiBackendAvailability = AiBackendAvailability.READY
        private set

    private var adaptiveNoiseFloor: Float = 0.008f
    private var prevSample: Float = 0.0f
    private var hpState: Float = 0.0f

    override fun initialize(): Boolean {
        availability = AiBackendAvailability.ACTIVE
        return true
    }

    override fun release() {
        availability = AiBackendAvailability.RELEASED
        adaptiveNoiseFloor = 0.008f
        prevSample = 0.0f
        hpState = 0.0f
    }

    /**
     * Zero-allocation deterministic vocal-band heuristic VAD (300–3400 Hz energy + adaptive
     * noise floor + ZCR). Detects speech-like activity only — does NOT prove speaker identity.
     */
    override fun evaluateVadFrame(samples: FloatArray, count: Int, sampleRateHz: Int): VadFrameEvaluation? {
        if (availability != AiBackendAvailability.ACTIVE && availability != AiBackendAvailability.READY) return null
        val n = count.coerceIn(0, samples.size)
        if (n <= 1 || sampleRateHz <= 0) return null

        var sumSq = 0.0
        var crossings = 0
        var prev = prevSample
        var hp = hpState
        // Simple ~250 Hz 1-pole high-pass to reject sub-vocal rumble
        val rc = 1.0f / (2.0f * kotlin.math.PI.toFloat() * 250.0f)
        val dt = 1.0f / sampleRateHz.toFloat()
        val alpha = rc / (rc + dt)

        for (i in 0 until n) {
            val raw = samples[i]
            val s = if (raw.isFinite()) raw else 0.0f
            hp = alpha * (hp + s - prev)
            prev = s
            sumSq += (hp * hp).toDouble()
            if (i > 0) {
                val p = samples[i - 1]
                if ((p >= 0f && s < 0f) || (p < 0f && s >= 0f)) crossings++
            }
        }
        prevSample = prev
        hpState = hp

        val rms = sqrt(sumSq / n.toDouble()).toFloat()
        val zcr = crossings.toFloat() / (n - 1).toFloat()
        val estFreqHz = (zcr * sampleRateHz) / 2.0f

        // Track background noise floor slowly downward / gently upward when quiet
        adaptiveNoiseFloor = if (rms < adaptiveNoiseFloor) {
            adaptiveNoiseFloor * 0.90f + rms * 0.10f
        } else if (rms < adaptiveNoiseFloor * 2.2f) {
            adaptiveNoiseFloor * 0.985f + rms * 0.015f
        } else {
            adaptiveNoiseFloor
        }.coerceIn(0.002f, 0.25f)

        val snrRatio = rms / adaptiveNoiseFloor.coerceAtLeast(0.002f)
        val inVocalBand = estFreqHz in 260.0f..3600.0f
        val likelihood = when {
            rms < 0.015f -> 0.0f
            !inVocalBand -> (snrRatio / 12.0f).coerceIn(0.0f, 0.35f)
            snrRatio >= 3.2f -> ((snrRatio - 2.0f) / 4.0f).coerceIn(0.55f, 0.95f)
            snrRatio >= 2.0f -> ((snrRatio - 1.5f) / 3.0f).coerceIn(0.25f, 0.60f)
            else -> 0.1f
        }
        return VadFrameEvaluation(
            speechLikelihood = likelihood,
            vocalEnergyRms = rms,
            noiseFloorRms = adaptiveNoiseFloor,
            zeroCrossingRate = zcr,
            backendUsed = HorusAiBackendType.DSP_HYBRID_NATIVE,
            isNeuralInference = false,
        )
    }
}

/**
 * Honest pending adapter contract for external neural runtimes (`SHERPA_ONNX`, `LITERT_TFLITE`,
 * `MEDIAPIPE_AUDIO`, `DESKTOP_LAN_BRIDGE`). Never claims ACTIVE when the native runtime or
 * verified model pack is not loaded.
 */
class PendingExternalAiBackendAdapter(
    override val backendType: HorusAiBackendType,
    override val supportedCapabilities: Set<HorusAiCapability>,
    private val disabledByDefault: Boolean = backendType == HorusAiBackendType.DESKTOP_LAN_BRIDGE,
) : HorusAiBackendAdapter {
    @Volatile
    override var availability: AiBackendAvailability = if (disabledByDefault) {
        AiBackendAvailability.DISABLED_BY_DEFAULT
    } else {
        AiBackendAvailability.PENDING_RUNTIME_OR_MODEL_PACK
    }
        private set

    override fun initialize(): Boolean = false

    override fun release() {
        availability = AiBackendAvailability.RELEASED
    }
}

/**
 * Validates external `.onnx` / `.tflite` model packs stored under `filesDir/ai_models`.
 * Enforces max bytes, streaming SHA-256 integrity, format/magic-bytes, backend compatibility,
 * tensor contract, sample rate, operator list, and ABI compatibility.
 */
class AiModelPackRegistry(
    private val modelsDir: File,
    private val supportedDeviceAbis: Set<String> = setOf("arm64-v8a", "armeabi-v7a"),
    private val supportedOperators: Set<String> = setOf("CONV_2D", "DEPTHWISE_CONV_2D", "FULLY_CONNECTED", "LSTM", "GRU", "STFT"),
) {
    private val validatedPacks = linkedMapOf<String, AiModelPackValidationResult.Valid>()

    fun validatePack(spec: AiModelPackSpec): AiModelPackValidationResult {
        if (spec.id.isBlank() || spec.fileName.isBlank()) {
            return AiModelPackValidationResult.Rejected("EMPTY_SPEC_ID_OR_FILENAME")
        }
        if (spec.fileName.contains("..") || spec.fileName.contains('/') || spec.fileName.contains('\\')) {
            return AiModelPackValidationResult.Rejected("UNSAFE_MODEL_PATH")
        }
        if (!spec.fileName.endsWith(spec.format.expectedExtension, ignoreCase = true)) {
            return AiModelPackValidationResult.Rejected("FORMAT_EXTENSION_MISMATCH")
        }
        if (!isBackendFormatCompatible(spec.backendType, spec.format)) {
            return AiModelPackValidationResult.Rejected("BACKEND_FORMAT_INCOMPATIBLE:${spec.backendType.name}:${spec.format.name}")
        }
        if (spec.supportedCapabilities.isEmpty()) {
            return AiModelPackValidationResult.Rejected("NO_CAPABILITIES_DECLARED")
        }
        val contract = spec.tensorContract
        if (contract.inputName.isBlank() || contract.outputName.isBlank() ||
            contract.sampleRateHz !in 8_000..48_000 ||
            contract.inputShape.isEmpty() || contract.inputShape.any { it == 0 }
        ) {
            return AiModelPackValidationResult.Rejected("INVALID_TENSOR_CONTRACT")
        }
        val unsupportedOps = contract.requiredOperators.filter { it !in supportedOperators }
        if (unsupportedOps.isNotEmpty()) {
            return AiModelPackValidationResult.Rejected("UNSUPPORTED_OPERATORS:${unsupportedOps.joinToString(",")}")
        }
        if (spec.requiredAbi != null && spec.requiredAbi !in supportedDeviceAbis) {
            return AiModelPackValidationResult.Rejected("UNSUPPORTED_ABI:${spec.requiredAbi}")
        }

        val file = File(modelsDir, spec.fileName)
        if (!file.exists() || !file.isFile) {
            return AiModelPackValidationResult.Rejected("MODEL_FILE_MISSING")
        }
        val canonicalDir = runCatching { modelsDir.canonicalFile }.getOrNull()
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull()
        if (canonicalDir == null || canonicalFile == null ||
            !canonicalFile.path.startsWith(canonicalDir.path + File.separator)
        ) {
            return AiModelPackValidationResult.Rejected("SYMLINK_OR_PATH_ESCAPE")
        }
        val size = file.length()
        if (size <= 0L || size > spec.maxBytes) {
            return AiModelPackValidationResult.Rejected("MODEL_SIZE_OUT_OF_BOUNDS:$size/${spec.maxBytes}")
        }

        // Verify format header + streaming SHA-256 with fixed 8 KB buffer (low-RAM safe)
        val digest = MessageDigest.getInstance("SHA-256")
        val header = ByteArray(16)
        var headerRead = 0
        val buf = ByteArray(8192)
        FileInputStream(file).use { fis ->
            while (true) {
                val r = fis.read(buf)
                if (r <= 0) break
                if (headerRead < header.size) {
                    val toCopy = minOf(r, header.size - headerRead)
                    System.arraycopy(buf, 0, header, headerRead, toCopy)
                    headerRead += toCopy
                }
                digest.update(buf, 0, r)
            }
        }
        if (spec.format == AiModelPackFormat.TFLITE) {
            val magic = if (headerRead >= 8) String(header, 4, 4, Charsets.US_ASCII) else ""
            if (magic != "TFL3") {
                return AiModelPackValidationResult.Rejected("INVALID_TFLITE_MAGIC")
            }
        }

        val computedHex = digest.digest().joinToString("") { "%02x".format(it) }
        if (!computedHex.equals(spec.expectedSha256Hex.trim(), ignoreCase = true)) {
            return AiModelPackValidationResult.Rejected("SHA256_MISMATCH")
        }

        val valid = AiModelPackValidationResult.Valid(
            spec = spec,
            actualBytes = size,
            computedSha256Hex = computedHex,
        )
        validatedPacks[spec.id] = valid
        return valid
    }

    fun getValidatedPack(id: String): AiModelPackValidationResult.Valid? = validatedPacks[id]

    fun clear() = validatedPacks.clear()

    private fun isBackendFormatCompatible(backend: HorusAiBackendType, format: AiModelPackFormat): Boolean = when (backend) {
        HorusAiBackendType.SHERPA_ONNX -> format == AiModelPackFormat.ONNX
        HorusAiBackendType.LITERT_TFLITE, HorusAiBackendType.MEDIAPIPE_AUDIO -> format == AiModelPackFormat.TFLITE
        else -> false
    }
}

data class CapabilityRuntimeStatus(
    val capability: HorusAiCapability,
    val activeBackend: HorusAiBackendType?,
    val availability: AiBackendAvailability,
    val isNeuralActive: Boolean,
)

data class HorusAiTelemetryState(
    val userRuntimeEnabled: Boolean = false,
    val capabilityStatuses: Map<HorusAiCapability, CapabilityRuntimeStatus> = emptyMap(),
    val backendDiagnostics: Map<HorusAiBackendType, AiBackendDiagnosticRecord> = emptyMap(),
    val inputSourceState: AiPcmInputSourceState = AiPcmInputSourceState.INPUT_SOURCE_UNAVAILABLE,
    val modelsDirectoryPath: String = "",
    val subscriberIds: Set<String> = emptySet(),
    val memoryPressureActive: Boolean = false,
    val desktopBridgeActive: Boolean = false,
    val microphonePipelineActive: Boolean = false,
    val dspFrameComputeMs: Float = 0.0f,
    val modelInferenceMs: Float = 0.0f,
    val speechOnsetDetectionMs: Float = 0.0f,
    val endToEndResponseMs: Float = 0.0f,
    val isShutdown: Boolean = false,
)

/**
 * Central low-memory AI orchestration layer for HORUS Audio Suite (`R12-Fix4`).
 * - Selects only compatible active backends per capability with deterministic fallback.
 * - Never declares an unsupported capability ACTIVE.
 * - Coordinates multiple feature subscribers without creating duplicate microphone pipelines.
 * - Desktop LAN Bridge remains strictly disabled by default.
 */
class HorusAiRuntimeHub(
    initialAdapters: List<HorusAiBackendAdapter> = listOf(
        DspHybridNativeBackendAdapter(),
        PendingExternalAiBackendAdapter(
            backendType = HorusAiBackendType.SHERPA_ONNX,
            supportedCapabilities = setOf(
                HorusAiCapability.VOICE_ACTIVITY_DETECTION,
                HorusAiCapability.NEURAL_SPEECH_DENOISE,
            ),
        ),
        PendingExternalAiBackendAdapter(
            backendType = HorusAiBackendType.LITERT_TFLITE,
            supportedCapabilities = setOf(
                HorusAiCapability.SPECTRAL_SCENE_CLASSIFICATION,
                HorusAiCapability.EXTENSIBLE_TASK_INFERENCE,
            ),
        ),
        PendingExternalAiBackendAdapter(
            backendType = HorusAiBackendType.MEDIAPIPE_AUDIO,
            supportedCapabilities = setOf(
                HorusAiCapability.AMBIENT_NOISE_ANALYSIS,
                HorusAiCapability.SPECTRAL_SCENE_CLASSIFICATION,
            ),
        ),
        PendingExternalAiBackendAdapter(
            backendType = HorusAiBackendType.DESKTOP_LAN_BRIDGE,
            supportedCapabilities = setOf(
                HorusAiCapability.EXTENSIBLE_TASK_INFERENCE,
            ),
            disabledByDefault = true,
        ),
    ),
) {
    private val lock = Any()
    private val adapters = linkedMapOf<HorusAiBackendType, HorusAiBackendAdapter>()
    private val subscribers = linkedSetOf<String>()
    private var memoryPressure = false
    private var desktopBridgeSessionActive = false
    private var micActive = false
    private var isReleased = false
    private var userEnabled = false
    private var modelsDirectory: File? = null

    private val _telemetry = MutableStateFlow(HorusAiTelemetryState())
    val telemetry: StateFlow<HorusAiTelemetryState> = _telemetry.asStateFlow()

    fun setModelsDirectory(dir: File) = synchronized(lock) {
        modelsDirectory = dir
        publishTelemetryLocked()
    }

    /**
     * Phase 3 user-controlled runtime toggle (default OFF).
     * Never activates microphone capture or Desktop LAN Bridge.
     */
    fun setUserRuntimeEnabled(enabled: Boolean) = synchronized(lock) {
        if (isReleased) return@synchronized
        userEnabled = enabled
        if (enabled) {
            adapters.values.forEach { adapter ->
                if (adapter is HorusNeuralInferenceBackend) {
                    adapter.initialize()
                } else if (adapter.backendType == HorusAiBackendType.DSP_HYBRID_NATIVE) {
                    adapter.initialize()
                }
            }
        } else {
            adapters.values.forEach { adapter ->
                if (adapter is HorusNeuralInferenceBackend) {
                    adapter.cancelActiveInference()
                    adapter.unloadModel()
                }
            }
        }
        publishTelemetryLocked()
    }

    fun getNeuralBackend(type: HorusAiBackendType): HorusNeuralInferenceBackend? = synchronized(lock) {
        adapters[type] as? HorusNeuralInferenceBackend
    }

    fun refreshDiagnostics() = synchronized(lock) {
        publishTelemetryLocked()
    }

    init {
        initialAdapters.forEach { adapter ->
            adapters[adapter.backendType] = adapter
            if (adapter.backendType == HorusAiBackendType.DSP_HYBRID_NATIVE) {
                adapter.initialize()
            }
        }
        publishTelemetryLocked()
    }

    fun registerAdapter(adapter: HorusAiBackendAdapter) = synchronized(lock) {
        if (isReleased) return@synchronized
        adapters[adapter.backendType] = adapter
        publishTelemetryLocked()
    }

    fun subscribeFeature(subscriberId: String): Int = synchronized(lock) {
        if (isReleased || subscriberId.isBlank()) return@synchronized subscribers.size
        subscribers.add(subscriberId)
        publishTelemetryLocked()
        subscribers.size
    }

    fun unsubscribeFeature(subscriberId: String): Int = synchronized(lock) {
        subscribers.remove(subscriberId)
        if (subscribers.isEmpty()) {
            micActive = false
        }
        publishTelemetryLocked()
        subscribers.size
    }

    fun setMicrophonePipelineActive(active: Boolean) = synchronized(lock) {
        micActive = active && !isReleased && subscribers.isNotEmpty()
        publishTelemetryLocked()
    }

    fun onMemoryPressure(underPressure: Boolean) = synchronized(lock) {
        memoryPressure = underPressure
        publishTelemetryLocked()
    }

    /**
     * Selects the best currently ACTIVE compatible backend for [capability].
     * Prefers active local neural backend (when not under memory pressure), then `DSP_HYBRID_NATIVE`.
     * Never selects `DESKTOP_LAN_BRIDGE` unless explicitly enabled for an active remote session.
     */
    fun selectBackendFor(capability: HorusAiCapability): HorusAiBackendAdapter? = synchronized(lock) {
        if (isReleased) return@synchronized null
        val preferenceOrder = if (memoryPressure) {
            listOf(HorusAiBackendType.DSP_HYBRID_NATIVE)
        } else {
            buildList {
                add(HorusAiBackendType.SHERPA_ONNX)
                add(HorusAiBackendType.LITERT_TFLITE)
                add(HorusAiBackendType.MEDIAPIPE_AUDIO)
                add(HorusAiBackendType.DSP_HYBRID_NATIVE)
                if (desktopBridgeSessionActive) add(HorusAiBackendType.DESKTOP_LAN_BRIDGE)
            }
        }
        for (type in preferenceOrder) {
            val adapter = adapters[type] ?: continue
            if (adapter.supports(capability) && adapter.availability == AiBackendAvailability.ACTIVE) {
                return@synchronized adapter
            }
        }
        null
    }

    fun evaluateVadFrame(samples: FloatArray, count: Int, sampleRateHz: Int): VadFrameEvaluation? {
        val t0 = System.nanoTime()
        val adapter = selectBackendFor(HorusAiCapability.VOICE_ACTIVITY_DETECTION) ?: return null
        val result = adapter.evaluateVadFrame(samples, count, sampleRateHz)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0f
        synchronized(lock) {
            if (result != null) {
                _telemetry.value = if (result.isNeuralInference) {
                    _telemetry.value.copy(modelInferenceMs = elapsedMs)
                } else {
                    _telemetry.value.copy(dspFrameComputeMs = elapsedMs)
                }
            }
        }
        return result
    }

    fun shutdown() = synchronized(lock) {
        if (isReleased) return@synchronized
        isReleased = true
        micActive = false
        desktopBridgeSessionActive = false
        subscribers.clear()
        adapters.values.forEach { runCatching { it.release() } }
        publishTelemetryLocked()
    }

    private fun publishTelemetryLocked() {
        val statuses = HorusAiCapability.entries.associateWith { cap ->
            val selected = if (isReleased) null else selectBackendForLocked(cap)
            if (selected != null) {
                CapabilityRuntimeStatus(
                    capability = cap,
                    activeBackend = selected.backendType,
                    availability = AiBackendAvailability.ACTIVE,
                    isNeuralActive = selected.backendType.isNeuralBackend,
                )
            } else {
                val fallbackState = if (isReleased) {
                    AiBackendAvailability.RELEASED
                } else if (adapters.values.any { it.supports(cap) && it.availability == AiBackendAvailability.PENDING_RUNTIME_OR_MODEL_PACK }) {
                    AiBackendAvailability.PENDING_RUNTIME_OR_MODEL_PACK
                } else if (adapters.values.any { it.supports(cap) && it.availability == AiBackendAvailability.DISABLED_BY_DEFAULT }) {
                    AiBackendAvailability.DISABLED_BY_DEFAULT
                } else {
                    AiBackendAvailability.UNAVAILABLE
                }
                CapabilityRuntimeStatus(
                    capability = cap,
                    activeBackend = null,
                    availability = fallbackState,
                    isNeuralActive = false,
                )
            }
        }
        val diagMap = adapters.values
            .filterIsInstance<HorusNeuralInferenceBackend>()
            .associate { it.backendType to it.diagnosticSnapshot() }
        _telemetry.value = _telemetry.value.copy(
            userRuntimeEnabled = userEnabled,
            capabilityStatuses = statuses,
            backendDiagnostics = diagMap,
            modelsDirectoryPath = modelsDirectory?.absolutePath.orEmpty(),
            subscriberIds = subscribers.toSet(),
            memoryPressureActive = memoryPressure,
            desktopBridgeActive = desktopBridgeSessionActive,
            microphonePipelineActive = micActive,
            isShutdown = isReleased,
        )
    }

    private fun selectBackendForLocked(capability: HorusAiCapability): HorusAiBackendAdapter? {
        val order = if (memoryPressure) {
            listOf(HorusAiBackendType.DSP_HYBRID_NATIVE)
        } else {
            buildList {
                add(HorusAiBackendType.SHERPA_ONNX)
                add(HorusAiBackendType.LITERT_TFLITE)
                add(HorusAiBackendType.MEDIAPIPE_AUDIO)
                add(HorusAiBackendType.DSP_HYBRID_NATIVE)
                if (desktopBridgeSessionActive) add(HorusAiBackendType.DESKTOP_LAN_BRIDGE)
            }
        }
        for (type in order) {
            val adapter = adapters[type] ?: continue
            if (adapter.supports(capability) && adapter.availability == AiBackendAvailability.ACTIVE) {
                return adapter
            }
        }
        return null
    }
}
