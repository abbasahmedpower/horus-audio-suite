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
    val confidence: Float,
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
    fun analyzePcmSnapshot(monoOrInterleaved: FloatArray, sampleRate: Int): SceneAnalysisResult
}

/**
 * Deterministic, zero-dependency, offline rule-based audio intelligence fallback.
 * Uses RMS, peak crest factor, zero-crossing rate, and clipping anomaly detection.
 * Returns UNKNOWN when confidence < 0.70f and never auto-enables loud gain.
 */
class DeterministicRuleAudioIntelligence : HorusAudioIntelligence {
    override fun analyzePcmSnapshot(monoOrInterleaved: FloatArray, sampleRate: Int): SceneAnalysisResult {
        if (monoOrInterleaved.isEmpty() || sampleRate <= 0) {
            return SceneAnalysisResult(
                scene = AudioSceneClass.UNKNOWN,
                confidence = 0.0f,
                recommendedProfile = null,
                clippingRiskDetected = false,
                modelVersion = "horus-rules-v1.0",
                explanation = "Empty or invalid snapshot",
            )
        }

        var sumSq = 0.0
        var peak = 0.0f
        var zcr = 0
        var prev = 0.0f
        var clippedCount = 0
        var validCount = 0

        for (i in monoOrInterleaved.indices) {
            val s = monoOrInterleaved[i]
            if (!s.isFinite()) continue
            validCount++
            val a = abs(s)
            if (a > peak) peak = a
            if (a >= 0.99f) clippedCount++
            sumSq += (s * s).toDouble()
            if (i > 0 && ((prev >= 0f && s < 0f) || (prev < 0f && s >= 0f))) {
                zcr++
            }
            prev = s
        }

        if (validCount == 0) {
            return SceneAnalysisResult(
                scene = AudioSceneClass.UNKNOWN,
                confidence = 0.0f,
                recommendedProfile = null,
                clippingRiskDetected = false,
                modelVersion = "horus-rules-v1.0",
                explanation = "No finite samples",
            )
        }

        val rms = sqrt(sumSq / validCount).toFloat()
        val clippingRisk = clippedCount > (validCount / 50).coerceAtLeast(1)

        if (rms < 0.01f) {
            return SceneAnalysisResult(
                scene = AudioSceneClass.SILENCE_OR_IDLE,
                confidence = 0.92f,
                recommendedProfile = null,
                clippingRiskDetected = false,
                modelVersion = "horus-rules-v1.0",
                explanation = "Low signal energy (RMS=${"%.4f".format(rms)})",
            )
        }

        val zcrRatio = zcr.toFloat() / validCount.toFloat()
        val crest = peak / rms.coerceAtLeast(1e-5f)

        return when {
            zcrRatio < 0.04f && crest < 4.0f -> SceneAnalysisResult(
                scene = AudioSceneClass.BASS_HEAVY,
                confidence = 0.76f,
                recommendedProfile = SoundProfile.BALANCED,
                clippingRiskDetected = clippingRisk,
                modelVersion = "horus-rules-v1.0",
                explanation = "Low ZCR (${"%.3f".format(zcrRatio)}) indicates low-frequency dominant content",
            )
            zcrRatio in 0.04f..0.18f && crest >= 3.0f -> SceneAnalysisResult(
                scene = AudioSceneClass.VOICE_SPEECH,
                confidence = 0.78f,
                recommendedProfile = SoundProfile.VOCAL,
                clippingRiskDetected = clippingRisk,
                modelVersion = "horus-rules-v1.0",
                explanation = "Speech-band ZCR & crest factor (${"%.2f".format(crest)})",
            )
            else -> SceneAnalysisResult(
                scene = AudioSceneClass.DYNAMIC_MUSIC,
                confidence = 0.72f,
                recommendedProfile = SoundProfile.BALANCED,
                clippingRiskDetected = clippingRisk,
                modelVersion = "horus-rules-v1.0",
                explanation = "Broadband music spectrum (crest=${"%.2f".format(crest)})",
            )
        }
    }
}
