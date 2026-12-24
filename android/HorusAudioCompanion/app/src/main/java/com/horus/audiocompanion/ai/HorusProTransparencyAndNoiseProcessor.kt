package com.horus.audiocompanion.ai

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

enum class AmbientNoiseScene {
    QUIET,
    LOW_RUMBLE_TRAFFIC,
    VOICE_CROWD,
    WIND_HIGH_FREQ,
    STEADY_FAN_HUM,
}

enum class HardwareAncEvidenceState {
    UNSUPPORTED_OPEN_FIT_HARDWARE,
    UNKNOWN_NO_EVIDENCE,
    VERIFIED_HARDWARE_ANC,
}

data class ProTransparencyFrameMetrics(
    val inputRms: Float,
    val outputRms: Float,
    val noiseFloorRms: Float,
    val feedbackDetected: Boolean,
    val peakAbsOutput: Float,
    val detectedScene: AmbientNoiseScene,
)

/**
 * R12-Fix4 Pro Transparency (Software Hear-Through) & Adaptive Ambient Noise Processor.
 * - Preallocated state, zero per-frame allocations.
 * - Chain: 120 Hz High-Pass -> Adaptive Noise-Floor Tracker -> Soft Noise Gate ->
 *   Vocal Presence Emphasis (1–4 kHz) -> Controlled AGC -> Feedback/Howling Guard ->
 *   Digital Output Bound `[-0.90f, +0.90f]`.
 * - Digital output bound is an internal digital guard, NOT proof of acoustic safety.
 * - NEVER auto-raises media volume in noisy environments.
 * - NEVER labels software noise processing as Hardware ANC.
 */
class HorusProTransparencyAndNoiseProcessor(
    private val sampleRateHz: Int = 48_000,
) {
    companion object {
        const val OUTPUT_DIGITAL_GUARD_BOUND: Float = 0.90f
        const val HIGH_PASS_CUTOFF_HZ: Float = 120.0f
        const val HYSTERESIS_REQUIRED_FRAMES: Int = 3
    }

    private var active: Boolean = false
    private var hpPrevIn: Float = 0.0f
    private var hpPrevOut: Float = 0.0f
    private var presencePrevIn: Float = 0.0f
    private var presencePrevOut: Float = 0.0f
    private var noiseFloorRms: Float = 0.01f
    private var agcGain: Float = 1.0f

    private var currentScene: AmbientNoiseScene = AmbientNoiseScene.QUIET
    private var candidateScene: AmbientNoiseScene = AmbientNoiseScene.QUIET
    private var candidateSceneStreak: Int = 0

    val isActive: Boolean get() = active
    val activeScene: AmbientNoiseScene get() = currentScene

    fun start(hasMicPermission: Boolean): Boolean {
        if (!hasMicPermission) {
            stopAndRelease()
            return false
        }
        active = true
        return true
    }

    fun stopAndRelease() {
        active = false
        hpPrevIn = 0.0f
        hpPrevOut = 0.0f
        presencePrevIn = 0.0f
        presencePrevOut = 0.0f
        noiseFloorRms = 0.01f
        agcGain = 1.0f
        currentScene = AmbientNoiseScene.QUIET
        candidateScene = AmbientNoiseScene.QUIET
        candidateSceneStreak = 0
    }

    /**
     * Truthful Hardware ANC status per HORUS North Star:
     * Open-fit earbuds (e.g., Redmi Buds 4 Lite `M2231E1`) have NO hardware ANC;
     * unknown devices remain `UNKNOWN_NO_EVIDENCE`. Software hear-through/noise processing
     * NEVER promotes Hardware ANC status.
     */
    fun resolveHardwareAncStatus(modelId: String?, hasVerifiedHardwareAncEvidence: Boolean): HardwareAncEvidenceState {
        if (hasVerifiedHardwareAncEvidence) return HardwareAncEvidenceState.VERIFIED_HARDWARE_ANC
        if (modelId.equals("M2231E1", ignoreCase = true) || modelId.equals("redmi_buds_4_lite", ignoreCase = true)) {
            return HardwareAncEvidenceState.UNSUPPORTED_OPEN_FIT_HARDWARE
        }
        return HardwareAncEvidenceState.UNKNOWN_NO_EVIDENCE
    }

    /**
     * Processes [input] into caller-owned [output] with zero heap allocations.
     */
    fun processHearThroughFrame(
        input: FloatArray,
        output: FloatArray,
        count: Int = input.size,
        vocalPresenceGain: Float = 1.25f,
    ): ProTransparencyFrameMetrics {
        val n = count.coerceIn(0, minOf(input.size, output.size))
        if (!active || n == 0) {
            for (i in 0 until n) output[i] = 0.0f
            return ProTransparencyFrameMetrics(0f, 0f, noiseFloorRms, false, 0f, currentScene)
        }

        val dt = 1.0f / sampleRateHz.coerceAtLeast(8_000).toFloat()
        val hpRc = 1.0f / (2.0f * PI.toFloat() * HIGH_PASS_CUTOFF_HZ)
        val hpAlpha = hpRc / (hpRc + dt)

        val presRc = 1.0f / (2.0f * PI.toFloat() * 1_000.0f)
        val presAlpha = presRc / (presRc + dt)

        var inSumSq = 0.0
        var hpSumSq = 0.0
        var outSumSq = 0.0
        var crossings = 0
        var peakOut = 0.0f
        var prevHp = hpPrevOut

        for (i in 0 until n) {
            val raw = input[i].let { if (it.isFinite()) it else 0.0f }
            inSumSq += raw * raw.toDouble()

            // 1. 120 Hz High-Pass Filter (wind & handling rumble reduction)
            val hp = hpAlpha * (hpPrevOut + raw - hpPrevIn)
            hpPrevIn = raw
            hpPrevOut = hp
            hpSumSq += hp * hp.toDouble()
            if (i > 0 && ((prevHp >= 0f && hp < 0f) || (prevHp < 0f && hp >= 0f))) {
                crossings++
            }
            prevHp = hp

            // 2. Vocal presence shelf (1-4 kHz emphasis)
            val highShelf = presAlpha * (presencePrevOut + hp - presencePrevIn)
            presencePrevIn = hp
            presencePrevOut = highShelf
            val shaped = hp + (highShelf * (vocalPresenceGain - 1.0f).coerceIn(0.0f, 0.8f))

            output[i] = shaped
        }

        val inRms = sqrt(inSumSq / n.toDouble()).toFloat()
        val hpRms = sqrt(hpSumSq / n.toDouble()).toFloat()

        // 3. Adaptive noise floor tracking
        noiseFloorRms = if (hpRms < noiseFloorRms) {
            noiseFloorRms * 0.88f + hpRms * 0.12f
        } else if (hpRms < noiseFloorRms * 2.0f) {
            noiseFloorRms * 0.98f + hpRms * 0.02f
        } else {
            noiseFloorRms
        }.coerceIn(0.002f, 0.25f)

        // 4. Soft noise gate + controlled AGC + howling/feedback guard
        val gateGain = if (hpRms < noiseFloorRms * 1.15f) 0.35f else 1.0f
        val feedbackDetected = hpRms > 0.72f && crossings > (n * 0.15f)
        val targetAgc = when {
            feedbackDetected -> 0.25f
            hpRms > 0.35f -> (0.35f / hpRms).coerceIn(0.35f, 1.0f)
            hpRms > 0.02f -> (0.18f / hpRms).coerceIn(0.8f, 1.8f)
            else -> 1.0f
        }
        agcGain = agcGain * 0.85f + targetAgc * 0.15f
        val totalScale = gateGain * agcGain

        for (i in 0 until n) {
            val scaled = (output[i] * totalScale).coerceIn(-OUTPUT_DIGITAL_GUARD_BOUND, OUTPUT_DIGITAL_GUARD_BOUND)
            output[i] = scaled
            val a = abs(scaled)
            if (a > peakOut) peakOut = a
            outSumSq += a * a.toDouble()
        }

        // 5. Ambient scene classification with hysteresis (never auto-boosts volume)
        val zcr = if (n > 1) crossings.toFloat() / (n - 1).toFloat() else 0.0f
        val estFreqHz = (zcr * sampleRateHz) / 2.0f
        val rawScene = when {
            inRms < 0.015f -> AmbientNoiseScene.QUIET
            inRms > hpRms * 1.8f -> AmbientNoiseScene.LOW_RUMBLE_TRAFFIC
            estFreqHz > 4_000f -> AmbientNoiseScene.WIND_HIGH_FREQ
            estFreqHz in 300f..3_200f && hpRms > noiseFloorRms * 2.0f -> AmbientNoiseScene.VOICE_CROWD
            else -> AmbientNoiseScene.STEADY_FAN_HUM
        }
        if (rawScene == candidateScene) {
            candidateSceneStreak++
            if (candidateSceneStreak >= HYSTERESIS_REQUIRED_FRAMES) {
                currentScene = rawScene
            }
        } else {
            candidateScene = rawScene
            candidateSceneStreak = 1
        }

        return ProTransparencyFrameMetrics(
            inputRms = inRms,
            outputRms = sqrt(outSumSq / n.toDouble()).toFloat(),
            noiseFloorRms = noiseFloorRms,
            feedbackDetected = feedbackDetected,
            peakAbsOutput = peakOut,
            detectedScene = currentScene,
        )
    }
}
