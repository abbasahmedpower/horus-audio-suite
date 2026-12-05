package com.horus.audiocompanion.audio

import kotlin.math.abs
import kotlin.math.sqrt

enum class AudioSceneClass {
    UNKNOWN,
    VOICE_SPEECH,
    DYNAMIC_MUSIC,
    BASS_HEAVY,
    SILENCE_OR_IDLE,
}

data class SceneAnalysisResult(
    val scene: AudioSceneClass,
    /** Deterministic non-probabilistic heuristic score in [0.0, 1.0]. NOT calibrated ML probability. */
    val ruleScore: Float,
    val recommendedProfile: SoundProfile?,
    val clippingRiskDetected: Boolean,
    val modelVersion: String,
    val explanation: String,
)

/**
 * Modular interface for on-device audio intelligence.
 * Never runs on the realtime audio callback; always supports deterministic rule fallback.
 */
interface HorusAudioIntelligence {
    fun analyzePcmSnapshot(
        samples: FloatArray,
        sampleRate: Int,
        channelCount: Int = 1,
    ): SceneAnalysisResult
}

/**
 * Deterministic, zero-dependency, offline rule-based audio intelligence fallback.
 * - Evaluates each channel independently for ZCR (never crossing L->R sample boundaries).
 * - Uses sampleRate to compute physical zero-crossing frequency in Hz.
 * - Reports non-probabilistic `ruleScore` (never calibrated probability).
 */
class DeterministicRuleAudioIntelligence : HorusAudioIntelligence {
    override fun analyzePcmSnapshot(
        samples: FloatArray,
        sampleRate: Int,
        channelCount: Int,
    ): SceneAnalysisResult {
        val ch = channelCount.coerceIn(1, 2)
        if (samples.size < ch || sampleRate <= 0) {
            return SceneAnalysisResult(
                scene = AudioSceneClass.UNKNOWN,
                ruleScore = 0.0f,
                recommendedProfile = null,
                clippingRiskDetected = false,
                modelVersion = "horus-rules-v2.0",
                explanation = "Empty or invalid snapshot",
            )
        }

        val frameCount = samples.size / ch
        var sumSq = 0.0
        var peak = 0.0f
        var clippedCount = 0
        var validSamples = 0
        var zcrCrossings = 0
        var zcrIntervals = 0

        for (c in 0 until ch) {
            var hasPrev = false
            var prev = 0.0f
            for (f in 0 until frameCount) {
                val s = samples[f * ch + c]
                if (!s.isFinite()) continue
                validSamples++
                val a = abs(s)
                if (a > peak) peak = a
                if (a >= 0.99f) clippedCount++
                sumSq += (s * s).toDouble()
                if (hasPrev) {
                    zcrIntervals++
                    if ((prev >= 0f && s < 0f) || (prev < 0f && s >= 0f)) {
                        zcrCrossings++
                    }
                }
                prev = s
                hasPrev = true
            }
        }

        if (validSamples == 0) {
            return SceneAnalysisResult(
                scene = AudioSceneClass.UNKNOWN,
                ruleScore = 0.0f,
                recommendedProfile = null,
                clippingRiskDetected = false,
                modelVersion = "horus-rules-v2.0",
                explanation = "No finite samples",
            )
        }

        val rms = sqrt(sumSq / validSamples).toFloat()
        val clippingRisk = clippedCount > (validSamples / 50).coerceAtLeast(1)

        if (rms < 0.01f) {
            return SceneAnalysisResult(
                scene = AudioSceneClass.SILENCE_OR_IDLE,
                ruleScore = 0.92f,
                recommendedProfile = null,
                clippingRiskDetected = false,
                modelVersion = "horus-rules-v2.0",
                explanation = "Low signal energy (RMS=${"%.4f".format(rms)})",
            )
        }

        val zcrPerFrame = if (zcrIntervals > 0) zcrCrossings.toDouble() / zcrIntervals.toDouble() else 0.0
        val estimatedFreqHz = (zcrPerFrame * sampleRate) / 2.0
        val crest = peak / rms.coerceAtLeast(1e-5f)

        return when {
            estimatedFreqHz < 250.0 && crest < 4.0f -> SceneAnalysisResult(
                scene = AudioSceneClass.BASS_HEAVY,
                ruleScore = 0.76f,
                recommendedProfile = SoundProfile.BALANCED,
                clippingRiskDetected = clippingRisk,
                modelVersion = "horus-rules-v2.0",
                explanation = "Low ZCR freq (${"%.1f".format(estimatedFreqHz)} Hz @ ${sampleRate}Hz)",
            )
            estimatedFreqHz in 250.0..3200.0 && crest >= 3.0f -> SceneAnalysisResult(
                scene = AudioSceneClass.VOICE_SPEECH,
                ruleScore = 0.78f,
                recommendedProfile = SoundProfile.VOCAL,
                clippingRiskDetected = clippingRisk,
                modelVersion = "horus-rules-v2.0",
                explanation = "Speech-band ZCR freq (${"%.1f".format(estimatedFreqHz)} Hz, crest=${"%.2f".format(crest)})",
            )
            else -> SceneAnalysisResult(
                scene = AudioSceneClass.DYNAMIC_MUSIC,
                ruleScore = 0.72f,
                recommendedProfile = SoundProfile.BALANCED,
                clippingRiskDetected = clippingRisk,
                modelVersion = "horus-rules-v2.0",
                explanation = "Broadband music spectrum (${"%.1f".format(estimatedFreqHz)} Hz, crest=${"%.2f".format(crest)})",
            )
        }
    }
}
