package com.horus.audiocompanion.ai

import com.horus.audiocompanion.audio.AudioSceneClass
import com.horus.audiocompanion.audio.DeterministicRuleAudioIntelligence
import com.horus.audiocompanion.audio.HorusAudioIntelligence
import com.horus.audiocompanion.audio.dsp.TruePeakLimiter
import com.horus.audiocompanion.audio.inspector.OutputDeviceClass
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * HORUS OMNI Phase 4 — Canonical 9-State User-Visible AI Enhancement Runtime Contract.
 * Exact 9 values (Section 1.2.3). Do NOT add INFERENCE_ACTIVE as an alias.
 */
enum class HorusAiEnhancementRuntimeState {
    MODEL_NOT_FOUND,
    MODEL_LOADED,
    DEVICE_INFERENCE_VERIFIED,
    INFERENCE_RUNNING,
    AI_CONTROL_ACTIVE,
    AI_AUDIO_PROCESSING_ACTIVE,
    DSP_FALLBACK,
    STANDARD_DSP_ACTIVE,
    DISABLED_BY_USER,
}

/**
 * HORUS OMNI Phase 4 — Seven Capability-Aware Audio Enhancement Modes (Section 1.4.1).
 */
enum class HorusAudioEnhancementMode {
    STANDARD_DSP,
    AI_ENHANCED,
    VOICE_CLARITY,
    MUSIC_DETAIL,
    BASS_CONTROL,
    DYNAMIC_LOUDNESS,
    ADAPTIVE_SOUND,
}

/**
 * Explicit contract declared for every mode in [HorusAudioEnhancementMode] (Section 1.4.2).
 */
data class AudioEnhancementModeSpec(
    val mode: HorusAudioEnhancementMode,
    val inputRequirements: String,
    val outputBehavior: String,
    val requiredBackendOrDsp: String,
    val latencyBudgetMs: Float,
    val memoryBudgetMb: Int,
    val routeRestrictions: String,
    val failureFallback: HorusAiEnhancementRuntimeState,
    val userVisibleState: HorusAiEnhancementRuntimeState,
    val requiresNeuralWaveformModel: Boolean,
    val supportsAiDspControl: Boolean,
    val sampleRatesHz: Set<Int> = setOf(16000, 44100, 48000),
)

data class AiEnhancementUiState(
    val selectedMode: HorusAudioEnhancementMode = HorusAudioEnhancementMode.STANDARD_DSP,
    val runtimeState: HorusAiEnhancementRuntimeState = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE,
    val activeBackendLabel: String = "STANDARD_DSP",
    val modelAvailable: Boolean = false,
    val modelVerifiedOnDevice: Boolean = false,
    val fallbackActive: Boolean = false,
    val aiControlsDsp: Boolean = false,
    val aiProcessesPcm: Boolean = false,
    val activeRouteLabel: String = "Phone Speaker",
    val outputDeviceClass: OutputDeviceClass = OutputDeviceClass.PERSONAL,
    val statusDetail: String = "Deterministic baseline DSP active",
    val activeSpec: AudioEnhancementModeSpec = HorusAiAudioEnhancementController.specFor(HorusAudioEnhancementMode.STANDARD_DSP),
)

data class OfflineDspBenchmarkMetrics(
    val mode: HorusAudioEnhancementMode,
    val fixtureName: String,
    val sampleRateHz: Int,
    val rmsDbfs: Float,
    val samplePeakDbfs: Float,
    val truePeak4xDbtp: Float,
    val crestFactorDb: Float,
    val lowBandDeltaDb: Float,
    val vocalMidBandDeltaDb: Float,
    val highBandDeltaDb: Float,
    val maxGainReductionDb: Float,
    val allSamplesFinite: Boolean,
    val clippingCount: Int,
)

/**
 * HORUS OMNI Phase 4 — Capability-Aware AI Audio Enhancement Orchestrator.
 * - Orchestrates over existing [HorusAiRuntimeHub], [HorusAudioIntelligence], and [TruePeakLimiter].
 * - Never creates a duplicate audio engine or second Session-0 AudioEffect.
 * - Never claims neural PCM processing when only deterministic DSP or AI-assisted DSP control is active.
 */
class HorusAiAudioEnhancementController(
    private val aiRuntimeHub: HorusAiRuntimeHub,
    private val audioIntelligence: HorusAudioIntelligence = DeterministicRuleAudioIntelligence(),
) {
    private val _state = MutableStateFlow(AiEnhancementUiState())
    val state: StateFlow<AiEnhancementUiState> = _state.asStateFlow()

    @Volatile private var productionModelLoaded: Boolean = false
    @Volatile private var productionModelDeviceVerified: Boolean = false
    @Volatile private var productionModelIsWaveformEnhancer: Boolean = false
    @Volatile private var livePcmNeuralPathVerified: Boolean = false

    fun selectMode(
        mode: HorusAudioEnhancementMode,
        routeLabel: String = _state.value.activeRouteLabel,
        outputClass: OutputDeviceClass = _state.value.outputDeviceClass,
    ) {
        recomputeState(mode = mode, routeLabel = routeLabel, outputClass = outputClass)
    }

    fun updateRoute(routeLabel: String, outputClass: OutputDeviceClass) {
        recomputeState(mode = _state.value.selectedMode, routeLabel = routeLabel, outputClass = outputClass)
    }

    fun updateProductionModelStatus(
        loaded: Boolean,
        deviceVerified: Boolean,
        isWaveformEnhancer: Boolean,
        livePcmPathVerified: Boolean = false,
    ) {
        productionModelLoaded = loaded
        productionModelDeviceVerified = deviceVerified
        productionModelIsWaveformEnhancer = isWaveformEnhancer
        livePcmNeuralPathVerified = livePcmPathVerified
        recomputeState(
            mode = _state.value.selectedMode,
            routeLabel = _state.value.activeRouteLabel,
            outputClass = _state.value.outputDeviceClass,
        )
    }

    fun refreshFromRuntimeHub() {
        recomputeState(
            mode = _state.value.selectedMode,
            routeLabel = _state.value.activeRouteLabel,
            outputClass = _state.value.outputDeviceClass,
        )
    }

    private fun recomputeState(
        mode: HorusAudioEnhancementMode,
        routeLabel: String,
        outputClass: OutputDeviceClass,
    ) {
        val spec = specFor(mode)
        val hubTelemetry = aiRuntimeHub.telemetry.value
        val aiEnabledByUser = hubTelemetry.userRuntimeEnabled

        val resolvedState: HorusAiEnhancementRuntimeState
        val backendLabel: String
        val fallback: Boolean
        val aiControlsDsp: Boolean
        val aiProcessesPcm: Boolean
        val detail: String

        when (mode) {
            HorusAudioEnhancementMode.STANDARD_DSP,
            HorusAudioEnhancementMode.VOICE_CLARITY,
            HorusAudioEnhancementMode.MUSIC_DETAIL,
            HorusAudioEnhancementMode.BASS_CONTROL,
            HorusAudioEnhancementMode.DYNAMIC_LOUDNESS,
            -> {
                resolvedState = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE
                backendLabel = "STANDARD_DSP"
                fallback = false
                aiControlsDsp = false
                aiProcessesPcm = false
                detail = "${mode.name}: deterministic DSP active (no neural model required)"
            }

            HorusAudioEnhancementMode.AI_ENHANCED -> {
                if (!aiEnabledByUser) {
                    resolvedState = HorusAiEnhancementRuntimeState.DISABLED_BY_USER
                    backendLabel = "STANDARD_DSP"
                    fallback = true
                    aiControlsDsp = false
                    aiProcessesPcm = false
                    detail = "AI Runtime is OFF; deterministic DSP fallback active"
                } else if (!productionModelLoaded) {
                    resolvedState = HorusAiEnhancementRuntimeState.DSP_FALLBACK
                    backendLabel = "DSP_FALLBACK (MODEL_NOT_FOUND)"
                    fallback = true
                    aiControlsDsp = false
                    aiProcessesPcm = false
                    detail = "No compatible production enhancement model loaded; deterministic DSP fallback active"
                } else if (productionModelDeviceVerified && productionModelIsWaveformEnhancer && livePcmNeuralPathVerified) {
                    resolvedState = HorusAiEnhancementRuntimeState.AI_AUDIO_PROCESSING_ACTIVE
                    backendLabel = "ONNX_DTLN_NEURAL_PCM"
                    fallback = false
                    aiControlsDsp = false
                    aiProcessesPcm = true
                    detail = "Verified neural waveform enhancer processing owned PCM path"
                } else if (productionModelDeviceVerified) {
                    resolvedState = HorusAiEnhancementRuntimeState.AI_CONTROL_ACTIVE
                    backendLabel = "AI_ASSISTED_DSP"
                    fallback = false
                    aiControlsDsp = true
                    aiProcessesPcm = false
                    detail = "Verified model active for DSP control; live neural PCM path not attached"
                } else {
                    resolvedState = HorusAiEnhancementRuntimeState.DSP_FALLBACK
                    backendLabel = "DSP_FALLBACK (UNVERIFIED_MODEL)"
                    fallback = true
                    aiControlsDsp = false
                    aiProcessesPcm = false
                    detail = "Model loaded but not device-verified; deterministic DSP fallback active"
                }
            }

            HorusAudioEnhancementMode.ADAPTIVE_SOUND -> {
                if (!aiEnabledByUser) {
                    resolvedState = HorusAiEnhancementRuntimeState.DISABLED_BY_USER
                    backendLabel = "STANDARD_DSP"
                    fallback = true
                    aiControlsDsp = false
                    aiProcessesPcm = false
                    detail = "AI Runtime is OFF; deterministic DSP fallback active"
                } else if (productionModelLoaded && productionModelDeviceVerified) {
                    resolvedState = HorusAiEnhancementRuntimeState.AI_CONTROL_ACTIVE
                    backendLabel = "AI_ASSISTED_DSP"
                    fallback = false
                    aiControlsDsp = true
                    aiProcessesPcm = false
                    detail = "Adaptive Sound using verified model output to guide DSP parameters"
                } else {
                    resolvedState = HorusAiEnhancementRuntimeState.DSP_FALLBACK
                    backendLabel = "DSP_FALLBACK (DETERMINISTIC_RULES)"
                    fallback = true
                    aiControlsDsp = false
                    aiProcessesPcm = false
                    detail = "No verified classification model provisioned; deterministic rule fallback active"
                }
            }
        }

        _state.value = AiEnhancementUiState(
            selectedMode = mode,
            runtimeState = resolvedState,
            activeBackendLabel = backendLabel,
            modelAvailable = productionModelLoaded,
            modelVerifiedOnDevice = productionModelDeviceVerified,
            fallbackActive = fallback,
            aiControlsDsp = aiControlsDsp,
            aiProcessesPcm = aiProcessesPcm,
            activeRouteLabel = routeLabel,
            outputDeviceClass = outputClass,
            statusDetail = detail,
            activeSpec = spec,
        )
    }

    /**
     * Deterministic offline PCM processor for all 7 modes (used for reproducible A/B benchmarks
     * against [HorusAudioEnhancementMode.STANDARD_DSP] with protective ITU-R BS.1770-5 TruePeakLimiter).
     * Guarantees finite samples, zero unauthorized clipping, and bounded headroom.
     */
    fun processOfflinePcmForMode(
        mode: HorusAudioEnhancementMode,
        monoInput: FloatArray,
        sampleRateHz: Int = 48_000,
    ): Pair<FloatArray, Float> {
        val n = monoInput.size
        val work = FloatArray(n) { i ->
            val v = monoInput[i]
            if (v.isFinite()) v else 0.0f
        }

        val effectiveMode = when (mode) {
            HorusAudioEnhancementMode.ADAPTIVE_SOUND -> {
                val scene = audioIntelligence.analyzePcmSnapshot(work, sampleRateHz, channelCount = 1).scene
                when (scene) {
                    AudioSceneClass.VOICE_SPEECH -> HorusAudioEnhancementMode.VOICE_CLARITY
                    AudioSceneClass.BASS_HEAVY -> HorusAudioEnhancementMode.BASS_CONTROL
                    AudioSceneClass.DYNAMIC_MUSIC -> HorusAudioEnhancementMode.MUSIC_DETAIL
                    else -> HorusAudioEnhancementMode.STANDARD_DSP
                }
            }
            HorusAudioEnhancementMode.AI_ENHANCED -> HorusAudioEnhancementMode.VOICE_CLARITY
            else -> mode
        }

        when (effectiveMode) {
            HorusAudioEnhancementMode.STANDARD_DSP -> Unit
            HorusAudioEnhancementMode.VOICE_CLARITY -> {
                // Gentle 120 Hz high-pass + +2.5 dB vocal presence peaking at 2.2 kHz (Q=1.0)
                applyBiquadInPlace(work, designHighPass(120.0, 0.707, sampleRateHz))
                applyBiquadInPlace(work, designPeakingEq(2200.0, 1.0, 2.5, sampleRateHz))
            }
            HorusAudioEnhancementMode.MUSIC_DETAIL -> {
                // Balanced gentle +1.2 dB low-shelf (100 Hz) + +1.5 dB air shelf (8 kHz)
                applyBiquadInPlace(work, designLowShelf(100.0, 0.707, 1.2, sampleRateHz))
                applyBiquadInPlace(work, designHighShelf(8000.0, 0.707, 1.5, sampleRateHz))
            }
            HorusAudioEnhancementMode.BASS_CONTROL -> {
                // Controlled +2.2 dB sub/mid-bass shelf at 120 Hz with sub-30 Hz rumble protection
                applyBiquadInPlace(work, designHighPass(30.0, 0.707, sampleRateHz))
                applyBiquadInPlace(work, designLowShelf(120.0, 0.707, 2.2, sampleRateHz))
            }
            HorusAudioEnhancementMode.DYNAMIC_LOUDNESS -> {
                // Gentle 2:1 upward/soft-knee compression above -18 dBFS + +2.0 dB makeup
                val threshLin = 10.0.pow(-18.0 / 20.0).toFloat()
                val makeupLin = 10.0.pow(2.0 / 20.0).toFloat()
                var env = 0.0f
                for (i in 0 until n) {
                    val a = abs(work[i])
                    env = if (a > env) env * 0.85f + a * 0.15f else env * 0.995f + a * 0.005f
                    val gain = if (env > threshLin) {
                        val overDb = 20.0 * log10((env / threshLin).toDouble())
                        10.0.pow((-overDb * 0.5) / 20.0).toFloat()
                    } else {
                        1.0f
                    }
                    work[i] = work[i] * gain * makeupLin
                }
            }
            else -> Unit
        }

        // Protective ITU-R BS.1770-5 -1.0 dBTP Lookahead Limiter (never bypassed)
        val stereo = FloatArray(n * 2)
        for (i in 0 until n) {
            stereo[i * 2] = work[i]
            stereo[i * 2 + 1] = work[i]
        }
        val limiter = TruePeakLimiter(sampleRate = sampleRateHz, targetCeilingDbTp = -1.0f)
        val metrics = limiter.processStereoInterleavedRange(stereo, stereo.size)
        val outMono = FloatArray(n) { i -> stereo[i * 2] }
        return outMono to metrics.maxGainReductionDb
    }

    private data class BiquadCoeffs(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

    private fun applyBiquadInPlace(samples: FloatArray, c: BiquadCoeffs) {
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in samples.indices) {
            val x0 = samples[i].toDouble()
            val y0 = c.b0 * x0 + c.b1 * x1 + c.b2 * x2 - c.a1 * y1 - c.a2 * y2
            x2 = x1; x1 = x0
            y2 = y1; y1 = y0
            samples[i] = if (y0.isFinite()) y0.toFloat() else 0.0f
        }
    }

    private fun designHighPass(fc: Double, q: Double, sr: Int): BiquadCoeffs {
        val w0 = 2.0 * PI * fc / sr
        val alpha = sin(w0) / (2.0 * q)
        val cosW0 = cos(w0)
        val a0 = 1.0 + alpha
        return BiquadCoeffs((1.0 + cosW0) / 2.0 / a0, -(1.0 + cosW0) / a0, (1.0 + cosW0) / 2.0 / a0, (-2.0 * cosW0) / a0, (1.0 - alpha) / a0)
    }

    private fun designPeakingEq(fc: Double, q: Double, gainDb: Double, sr: Int): BiquadCoeffs {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / sr
        val alpha = sin(w0) / (2.0 * q)
        val cosW0 = cos(w0)
        val a0 = 1.0 + alpha / a
        return BiquadCoeffs((1.0 + alpha * a) / a0, (-2.0 * cosW0) / a0, (1.0 - alpha * a) / a0, (-2.0 * cosW0) / a0, (1.0 - alpha / a) / a0)
    }

    private fun designLowShelf(fc: Double, q: Double, gainDb: Double, sr: Int): BiquadCoeffs {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / sr
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
        return BiquadCoeffs(
            (a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0,
            (2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)) / a0,
            (a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0,
            (-2.0 * ((a - 1.0) + (a + 1.0) * cosW0)) / a0,
            ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0,
        )
    }

    private fun designHighShelf(fc: Double, q: Double, gainDb: Double, sr: Int): BiquadCoeffs {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / sr
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
        return BiquadCoeffs(
            (a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0,
            (-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)) / a0,
            (a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0,
            (2.0 * ((a - 1.0) - (a + 1.0) * cosW0)) / a0,
            ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0,
        )
    }

    companion object {
        val ALL_MODE_SPECS: Map<HorusAudioEnhancementMode, AudioEnhancementModeSpec> = mapOf(
            HorusAudioEnhancementMode.STANDARD_DSP to AudioEnhancementModeSpec(
                mode = HorusAudioEnhancementMode.STANDARD_DSP,
                inputRequirements = "Mono/Stereo PCM float [-1, 1], 16/44.1/48 kHz",
                outputBehavior = "Unity deterministic baseline with -1.0 dBTP lookahead limiter",
                requiredBackendOrDsp = "Deterministic DSP (TruePeakLimiter)",
                latencyBudgetMs = 2.0f,
                memoryBudgetMb = 4,
                routeRestrictions = "All routes; respects PERSONAL <= 100 dB(A) guard",
                failureFallback = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE,
                userVisibleState = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE,
                requiresNeuralWaveformModel = false,
                supportsAiDspControl = false,
            ),
            HorusAudioEnhancementMode.AI_ENHANCED to AudioEnhancementModeSpec(
                mode = HorusAudioEnhancementMode.AI_ENHANCED,
                inputRequirements = "16 kHz mono 512-sample STFT blocks (128-sample hop) via bounded SPSC buffer",
                outputBehavior = "DTLN 2-stage neural speech enhancement when verified on owned PCM; else DSP_FALLBACK",
                requiredBackendOrDsp = "ONNX Runtime (1.19.2) / LiteRT (1.4.2) + DTLN 2-stage model",
                latencyBudgetMs = 32.0f,
                memoryBudgetMb = 32,
                routeRestrictions = "Owned HORUS PCM path only; never blocks audio callback",
                failureFallback = HorusAiEnhancementRuntimeState.DSP_FALLBACK,
                userVisibleState = HorusAiEnhancementRuntimeState.AI_AUDIO_PROCESSING_ACTIVE,
                requiresNeuralWaveformModel = true,
                supportsAiDspControl = true,
            ),
            HorusAudioEnhancementMode.VOICE_CLARITY to AudioEnhancementModeSpec(
                mode = HorusAudioEnhancementMode.VOICE_CLARITY,
                inputRequirements = "Mono/Stereo PCM float [-1, 1], 16/44.1/48 kHz",
                outputBehavior = "120 Hz HPF + +2.5 dB vocal presence peaking EQ (2.2 kHz) + -1.0 dBTP limiter",
                requiredBackendOrDsp = "Deterministic DSP (Biquad + TruePeakLimiter)",
                latencyBudgetMs = 2.5f,
                memoryBudgetMb = 4,
                routeRestrictions = "All routes; respects exposure guard",
                failureFallback = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE,
                userVisibleState = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE,
                requiresNeuralWaveformModel = false,
                supportsAiDspControl = false,
            ),
            HorusAudioEnhancementMode.MUSIC_DETAIL to AudioEnhancementModeSpec(
                mode = HorusAudioEnhancementMode.MUSIC_DETAIL,
                inputRequirements = "Mono/Stereo PCM float [-1, 1], 44.1/48 kHz",
                outputBehavior = "Gentle +1.2 dB low-shelf (100 Hz) + +1.5 dB air shelf (8 kHz) + -1.0 dBTP limiter",
                requiredBackendOrDsp = "Deterministic DSP (Biquad + TruePeakLimiter)",
                latencyBudgetMs = 2.5f,
                memoryBudgetMb = 4,
                routeRestrictions = "All routes; preserves headroom",
                failureFallback = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE,
                userVisibleState = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE,
                requiresNeuralWaveformModel = false,
                supportsAiDspControl = false,
            ),
            HorusAudioEnhancementMode.BASS_CONTROL to AudioEnhancementModeSpec(
                mode = HorusAudioEnhancementMode.BASS_CONTROL,
                inputRequirements = "Mono/Stereo PCM float [-1, 1], 44.1/48 kHz",
                outputBehavior = "30 Hz sub-rumble HPF + controlled +2.2 dB bass shelf (120 Hz) + -1.0 dBTP limiter",
                requiredBackendOrDsp = "Deterministic DSP (Biquad + TruePeakLimiter)",
                latencyBudgetMs = 2.5f,
                memoryBudgetMb = 4,
                routeRestrictions = "All routes; prevents bass-induced clipping",
                failureFallback = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE,
                userVisibleState = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE,
                requiresNeuralWaveformModel = false,
                supportsAiDspControl = false,
            ),
            HorusAudioEnhancementMode.DYNAMIC_LOUDNESS to AudioEnhancementModeSpec(
                mode = HorusAudioEnhancementMode.DYNAMIC_LOUDNESS,
                inputRequirements = "Mono/Stereo PCM float [-1, 1], 44.1/48 kHz",
                outputBehavior = "2:1 soft-knee compression above -18 dBFS + +2.0 dB makeup + -1.0 dBTP limiter",
                requiredBackendOrDsp = "Deterministic DSP (Compressor + TruePeakLimiter)",
                latencyBudgetMs = 3.0f,
                memoryBudgetMb = 4,
                routeRestrictions = "All routes; exposure guard cannot be bypassed",
                failureFallback = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE,
                userVisibleState = HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE,
                requiresNeuralWaveformModel = false,
                supportsAiDspControl = false,
            ),
            HorusAudioEnhancementMode.ADAPTIVE_SOUND to AudioEnhancementModeSpec(
                mode = HorusAudioEnhancementMode.ADAPTIVE_SOUND,
                inputRequirements = "16/48 kHz PCM snapshot via bounded buffer",
                outputBehavior = "AI-assisted DSP profile selection when verified model active; else deterministic rule fallback",
                requiredBackendOrDsp = "Verified AI model or DeterministicRuleAudioIntelligence + DSP",
                latencyBudgetMs = 15.0f,
                memoryBudgetMb = 16,
                routeRestrictions = "All routes; reverts external PA confirmation on route change",
                failureFallback = HorusAiEnhancementRuntimeState.DSP_FALLBACK,
                userVisibleState = HorusAiEnhancementRuntimeState.AI_CONTROL_ACTIVE,
                requiresNeuralWaveformModel = false,
                supportsAiDspControl = true,
            ),
        )

        fun specFor(mode: HorusAudioEnhancementMode): AudioEnhancementModeSpec =
            ALL_MODE_SPECS.getValue(mode)
    }
}
