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
    EXTENDED(9.0f, "Extended (0..+9 dB)"),
    LAB(12.0f, "Lab (0..+12 dB)"),
}

/**
 * Pure domain math & policy validation for HORUS MaxBoost Engine 2.0.
 * Never uses raw 0..10000 mB as an unquestioned safety policy.
 */
object HorusBoostPolicy {
    fun dbToMillibels(gainDb: Float): TargetGainMillibels {
        require(gainDb.isFinite()) { "Gain dB must be finite" }
        return TargetGainMillibels((gainDb * 100.0f).roundToInt())
    }

    fun intensityToTargetGainDb(
        intensity: RequestedBoostIntensity,
        tier: BoostPolicyTier = BoostPolicyTier.DEFAULT_SAFE,
    ): TargetGainDb {
        val clampedDb = ((intensity.percent / 100.0f) * tier.maxGainDb).coerceIn(0.0f, tier.maxGainDb)
        return TargetGainDb(clampedDb)
    }

    fun validateGainDb(gainDb: Float, tier: BoostPolicyTier): TargetGainDb? {
        if (!gainDb.isFinite() || gainDb < 0.0f || gainDb > tier.maxGainDb) return null
        return TargetGainDb(gainDb)
    }
}
