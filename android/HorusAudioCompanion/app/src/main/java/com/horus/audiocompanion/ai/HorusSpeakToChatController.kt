package com.horus.audiocompanion.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SpeakToChatState {
    IDLE,
    SPEECH_CANDIDATE,
    SPEAKING_DUCKED,
    SILENCE_HOLD,
    RESUMING,
}

data class SpeakToChatConfig(
    val enabled: Boolean = false,
    val onsetConfirmationMs: Long = 200L,
    val silenceHoldMs: Long = 3_000L,
    val cooldownMs: Long = 600L,
    val duckTargetPercent: Int = 15,
    val pauseOnSpeech: Boolean = false,
    val enableProTransparencyWhileSpeaking: Boolean = false,
    val speechLikelihoodThreshold: Float = 0.55f,
    val silenceLikelihoodThreshold: Float = 0.30f,
) {
    val clampedSilenceHoldMs: Long get() = silenceHoldMs.coerceIn(1_500L, 8_000L)
    val clampedDuckPercent: Int get() = duckTargetPercent.coerceIn(10, 20)
}

data class SpeakToChatSnapshot(
    val state: SpeakToChatState = SpeakToChatState.IDLE,
    val enabled: Boolean = false,
    val micPermissionGranted: Boolean = false,
    val microphoneActive: Boolean = false,
    val activeVadBackend: HorusAiBackendType? = null,
    val isNeuralVad: Boolean = false,
    val currentAppliedMediaPercent: Int = 100,
    val savedMediaPercent: Int? = null,
    val mediaPausedBySpeakToChat: Boolean = false,
    val proTransparencyActive: Boolean = false,
    val falsePositiveRejections: Int = 0,
    val lastError: String? = null,
)

/**
 * R12-Fix4 Speak-to-Chat Controller (`IDLE -> SPEECH_CANDIDATE -> SPEAKING_DUCKED -> SILENCE_HOLD -> RESUMING -> IDLE`).
 * - Uses `VOICE_ACTIVITY_DETECTION` from [HorusAiRuntimeHub] (prefers active Sherpa-ONNX VAD, falls back
 *   to clearly labelled `DSP_HYBRID_NATIVE` heuristic).
 * - VAD detects speech activity only; NEVER claims speaker identity from VAD alone.
 * - Restores the exact previous HORUS-controlled media level & pause state on resume.
 * - Opt-in, default OFF; handles permission denial / SecurityException cleanly and immediately
 *   releases microphone resources when disabled.
 */
class HorusSpeakToChatController(
    private val runtimeHub: HorusAiRuntimeHub,
    private val onApplyHorusMediaLevel: (Int) -> Unit = {},
    private val onSetHorusPlaybackPaused: (Boolean) -> Unit = {},
    private val onSetProTransparencyActive: (Boolean) -> Unit = {},
    private val onReleaseMicrophoneHardware: () -> Unit = {},
) {
    companion object {
        private const val SUBSCRIBER_ID = "speak_to_chat"
    }

    private var config = SpeakToChatConfig()
    private var micPermissionGranted = false
    private var currentHorusMediaPercent = 100
    private var savedMediaPercent: Int? = null
    private var wasPausedByUs = false
    private var transparencyActivatedByUs = false

    private var state = SpeakToChatState.IDLE
    private var candidateElapsedMs = 0L
    private var silenceElapsedMs = 0L
    private var cooldownRemainingMs = 0L
    private var falsePositiveCount = 0

    private val _snapshot = MutableStateFlow(SpeakToChatSnapshot())
    val snapshot: StateFlow<SpeakToChatSnapshot> = _snapshot.asStateFlow()

    fun updateHorusMediaLevel(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        if (state == SpeakToChatState.IDLE || state == SpeakToChatState.SPEECH_CANDIDATE) {
            currentHorusMediaPercent = clamped
            _snapshot.value = _snapshot.value.copy(currentAppliedMediaPercent = clamped)
        }
    }

    fun setConfig(newConfig: SpeakToChatConfig, hasMicPermission: Boolean) {
        micPermissionGranted = hasMicPermission
        config = newConfig
        if (!newConfig.enabled) {
            disableAndRelease(reason = null)
            return
        }
        if (!hasMicPermission) {
            disableAndRelease(reason = "RECORD_AUDIO_PERMISSION_DENIED")
            return
        }
        runtimeHub.subscribeFeature(SUBSCRIBER_ID)
        runtimeHub.setMicrophonePipelineActive(true)
        publishSnapshot(lastError = null, micActive = true)
    }

    fun onSecurityException(error: SecurityException) {
        micPermissionGranted = false
        disableAndRelease(reason = "SECURITY_EXCEPTION:${error.message ?: "mic_denied"}")
    }

    fun disableAndRelease(reason: String? = null) {
        restorePreviousMediaState()
        state = SpeakToChatState.IDLE
        candidateElapsedMs = 0L
        silenceElapsedMs = 0L
        cooldownRemainingMs = 0L
        config = config.copy(enabled = false)
        runtimeHub.unsubscribeFeature(SUBSCRIBER_ID)
        runCatching { onReleaseMicrophoneHardware() }
        publishSnapshot(lastError = reason, micActive = false)
    }

    /**
     * Real-time frame step (no audio-buffer allocations).
     */
    fun processAudioFrame(samples: FloatArray, count: Int, frameDurationMs: Long, sampleRateHz: Int): SpeakToChatState {
        if (!config.enabled || !micPermissionGranted || frameDurationMs <= 0L) {
            return state
        }
        val eval = try {
            runtimeHub.evaluateVadFrame(samples, count, sampleRateHz)
        } catch (se: SecurityException) {
            onSecurityException(se)
            return state
        } ?: return state

        val isSpeech = eval.speechLikelihood >= config.speechLikelihoodThreshold
        val isQuiet = eval.speechLikelihood <= config.silenceLikelihoodThreshold

        if (cooldownRemainingMs > 0L) {
            cooldownRemainingMs = (cooldownRemainingMs - frameDurationMs).coerceAtLeast(0L)
        }

        when (state) {
            SpeakToChatState.IDLE -> {
                if (isSpeech && cooldownRemainingMs == 0L) {
                    state = SpeakToChatState.SPEECH_CANDIDATE
                    candidateElapsedMs = frameDurationMs
                }
            }
            SpeakToChatState.SPEECH_CANDIDATE -> {
                if (isSpeech) {
                    candidateElapsedMs += frameDurationMs
                    if (candidateElapsedMs >= config.onsetConfirmationMs) {
                        enterDuckedState()
                    }
                } else {
                    // Short impulse / false positive rejected cleanly without ducking
                    falsePositiveCount++
                    candidateElapsedMs = 0L
                    state = SpeakToChatState.IDLE
                }
            }
            SpeakToChatState.SPEAKING_DUCKED -> {
                if (isQuiet) {
                    state = SpeakToChatState.SILENCE_HOLD
                    silenceElapsedMs = frameDurationMs
                }
            }
            SpeakToChatState.SILENCE_HOLD -> {
                if (isSpeech) {
                    silenceElapsedMs = 0L
                    state = SpeakToChatState.SPEAKING_DUCKED
                } else {
                    silenceElapsedMs += frameDurationMs
                    if (silenceElapsedMs >= config.clampedSilenceHoldMs) {
                        state = SpeakToChatState.RESUMING
                        publishSnapshot(
                            lastError = null,
                            micActive = true,
                            vadBackend = eval.backendUsed,
                            isNeural = eval.isNeuralInference,
                        )
                        restorePreviousMediaState()
                        silenceElapsedMs = 0L
                        cooldownRemainingMs = config.cooldownMs
                        state = SpeakToChatState.IDLE
                    }
                }
            }
            SpeakToChatState.RESUMING -> {
                restorePreviousMediaState()
                state = SpeakToChatState.IDLE
            }
        }

        publishSnapshot(
            lastError = null,
            micActive = true,
            vadBackend = eval.backendUsed,
            isNeural = eval.isNeuralInference,
        )
        return state
    }

    private fun enterDuckedState() {
        savedMediaPercent = currentHorusMediaPercent
        val duckPct = config.clampedDuckPercent
        onApplyHorusMediaLevel(duckPct)
        if (config.pauseOnSpeech) {
            wasPausedByUs = true
            onSetHorusPlaybackPaused(true)
        }
        if (config.enableProTransparencyWhileSpeaking) {
            transparencyActivatedByUs = true
            onSetProTransparencyActive(true)
        }
        candidateElapsedMs = 0L
        silenceElapsedMs = 0L
        state = SpeakToChatState.SPEAKING_DUCKED
    }

    private fun restorePreviousMediaState() {
        val toRestore = savedMediaPercent
        if (toRestore != null) {
            onApplyHorusMediaLevel(toRestore)
            savedMediaPercent = null
        }
        if (wasPausedByUs) {
            onSetHorusPlaybackPaused(false)
            wasPausedByUs = false
        }
        if (transparencyActivatedByUs) {
            onSetProTransparencyActive(false)
            transparencyActivatedByUs = false
        }
    }

    private fun publishSnapshot(
        lastError: String?,
        micActive: Boolean,
        vadBackend: HorusAiBackendType? = _snapshot.value.activeVadBackend,
        isNeural: Boolean = _snapshot.value.isNeuralVad,
    ) {
        val appliedPct = if (state == SpeakToChatState.SPEAKING_DUCKED || state == SpeakToChatState.SILENCE_HOLD) {
            config.clampedDuckPercent
        } else {
            currentHorusMediaPercent
        }
        _snapshot.value = SpeakToChatSnapshot(
            state = state,
            enabled = config.enabled,
            micPermissionGranted = micPermissionGranted,
            microphoneActive = micActive,
            activeVadBackend = vadBackend,
            isNeuralVad = isNeural,
            currentAppliedMediaPercent = appliedPct,
            savedMediaPercent = savedMediaPercent,
            mediaPausedBySpeakToChat = wasPausedByUs,
            proTransparencyActive = transparencyActivatedByUs,
            falsePositiveRejections = falsePositiveCount,
            lastError = lastError,
        )
    }
}
