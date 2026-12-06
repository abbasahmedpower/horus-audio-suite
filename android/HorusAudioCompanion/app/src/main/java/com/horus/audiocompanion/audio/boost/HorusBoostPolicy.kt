package com.horus.audiocompanion.audio.boost

import kotlin.math.roundToInt

@JvmInline
value class SystemOutputVolume(val stepIndex: Int)

@JvmInline
value class RequestedBoostIntensity(val percent: Int) {
    init {
        require(percent in 0..100) { "Boost intensity must be in 0..100, got $percent" }
    }
}

@JvmInline
value class TargetGainDb(val db: Float)

@JvmInline
value class TargetGainMillibels(val millibels: Int)

@JvmInline
value class AudioSessionId(val id: Int) {
    val isValidNonZero: Boolean get() = id > 0
}

@JvmInline
value class AudioPackageIdentity(val packageName: String) {
    val isValid: Boolean get() = packageName.isNotBlank()
}

enum class AudioEffectBackend {
    NONE,
    HORUS_PCM_DSP,
    ANDROID_LOUDNESS_ENHANCER,
    ANDROID_DYNAMICS_PROCESSING,
    EXPERIMENTAL_SESSION_ZERO,
}

enum class AudioEffectStatus {
    CREATED,
    UPDATED,
    ENABLED,
    DISABLED,
    RELEASED,
    UNSUPPORTED,
    SESSION_INVALID,
    CONTROL_NOT_GRANTED,
    CREATION_FAILED,
    UPDATE_FAILED,
}

enum class AudioEffectCapability {
    HORUS_OWNED_SESSION_SUPPORTED,
    THIRD_PARTY_SESSION_OBSERVED,
    THIRD_PARTY_SESSION_SUPPORTED,
    GLOBAL_PROCESSING_VERIFIED,
    PARTIALLY_SUPPORTED,
    UNSUPPORTED,
    UNKNOWN,
    NOT_TESTED,
}

enum class BoostPolicyTier(val maxGainDb: Float, val label: String) {
    DEFAULT_SAFE(6.0f, "Standard (0..+6 dB)"),
    EXTENDED(12.0f, "Extended (0..+12 dB)"),
    LAB(20.0f, "Max (0..+20 dB)"),
}

/**
 * Pure domain math & policy validation for HORUS Global Boost Engine 3.0.
 * Hard ceiling is +20.0 dB (2000 mB); never uses raw 0..10000 mB as an unquestioned policy.
 */
object HorusBoostPolicy {
    const val HARD_CEILING_DB = 20.0f
    private const val KNEE_DB = 8.0f

    fun dbToMillibels(gainDb: Float): TargetGainMillibels {
        require(gainDb.isFinite()) { "Gain dB must be finite" }
        return TargetGainMillibels((gainDb.coerceIn(0.0f, HARD_CEILING_DB) * 100.0f).roundToInt())
    }

    /**
     * Piecewise perceptual mapping:
     * - For tiers > 8 dB (Extended +12, Max +20): 0..50% -> 0..8 dB, 50..100% -> 8..tier.maxGainDb.
     * - For Standard (+6 dB): linear 0..100% -> 0..6 dB.
     */
    fun intensityToTargetGainDb(
        intensity: RequestedBoostIntensity,
        tier: BoostPolicyTier = BoostPolicyTier.DEFAULT_SAFE,
    ): TargetGainDb {
        val pct = intensity.percent.coerceIn(0, 100)
        val rawDb = if (tier.maxGainDb <= KNEE_DB) {
            (pct / 100.0f) * tier.maxGainDb
        } else if (pct <= 50) {
            (pct / 50.0f) * KNEE_DB
        } else {
            KNEE_DB + ((pct - 50) / 50.0f) * (tier.maxGainDb - KNEE_DB)
        }
        return TargetGainDb(rawDb.coerceIn(0.0f, tier.maxGainDb))
    }

    fun validateGainDb(gainDb: Float, tier: BoostPolicyTier): TargetGainDb? {
        if (!gainDb.isFinite() || gainDb < 0.0f || gainDb > tier.maxGainDb) return null
        return TargetGainDb(gainDb)
    }
}
