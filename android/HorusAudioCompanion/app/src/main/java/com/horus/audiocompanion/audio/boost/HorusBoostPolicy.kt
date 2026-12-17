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
    EXPERIMENTAL_PLAYBACK_CAPTURE,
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
    DEFAULT_SAFE(24.0f, "Standard (0..+24 dB)"),
    EXTENDED(64.0f, "Pro (0..+64 dB)"),
    LAB(120.0f, "Extreme (0..+120 dB)"),
}

data class BoostApplyState(
    val audioSessionId: Int,
    val enabled: Boolean,
    val requestedGainDb: Float,
    val targetGainMb: Int,
    val highBoostWarningShown: Boolean,
    val requiredWarningTierDb: Int?,
    val message: String,
)

/**
 * Pure domain math & policy validation for HORUS Audio Suite 10.2.0.
 * Request range:
 * - Tier 1 Standard: 0.0..+24.0 dB (0..200% display scale)
 * - Tier 2 Pro:      0.0..+64.0 dB (0..500% display scale)
 * - Tier 3 Extreme:  0.0..+120.0 dB (0..1000% display scale, opt-in unlockable)
 * Warning tiers at 20 / 36 / 48 / 64 dB; true-peak limiter always -1.0 dBTP.
 */
object HorusBoostPolicy {
    const val STANDARD_CEILING_DB = 24.0f
    const val PRO_CEILING_DB = 64.0f
    const val EXTREME_CEILING_DB = 120.0f
    const val HARD_CEILING_DB = 120.0f
    const val EXTERNAL_NATIVE_EFFECT_CAP_DB = 120.0f
    const val EXPERIMENTAL_SESSION_ZERO_CAP_DB = 120.0f
    const val WARNING_GATE_DB = 20.0f
    const val WARNING_TIER_1_DB = 20.0f
    const val WARNING_TIER_2_DB = 36.0f
    const val WARNING_TIER_3_DB = 48.0f
    const val WARNING_TIER_4_DB = 64.0f
    const val LIMITER_CEILING_DBTP = -1.0f
    private const val KNEE_DB = 12.0f

    fun displayPercentForGainDb(gainDb: Float): Int {
        if (!gainDb.isFinite() || gainDb <= 0.0f) return 0
        val db = gainDb.coerceIn(0.0f, HARD_CEILING_DB)
        return when {
            db <= STANDARD_CEILING_DB -> ((db / STANDARD_CEILING_DB) * 200.0f).roundToInt()
            db <= PRO_CEILING_DB -> (200.0f + ((db - STANDARD_CEILING_DB) / (PRO_CEILING_DB - STANDARD_CEILING_DB)) * 300.0f).roundToInt()
            else -> (500.0f + ((db - PRO_CEILING_DB) / (EXTREME_CEILING_DB - PRO_CEILING_DB)) * 500.0f).roundToInt()
        }.coerceIn(0, 1000)
    }

    /**
     * Single source of truth for per-tier and per-backend maximum gain (in dB).
     * All active backends honor the user-selected [BoostPolicyTier] up to [HARD_CEILING_DB] (64 dB),
     * protected by Stage-1 DynamicsProcessing MBC + -1.0 dBTP limiter on native sessions and
     * the ITU-R BS.1770-5 -1.0 dBTP limiter on HORUS PCM / PlaybackCapture.
     */
    fun maxGainDbFor(
        tier: BoostPolicyTier,
        backend: AudioEffectBackend,
    ): Float = when (backend) {
        AudioEffectBackend.NONE -> 0.0f
        AudioEffectBackend.HORUS_PCM_DSP,
        AudioEffectBackend.EXPERIMENTAL_PLAYBACK_CAPTURE,
        -> tier.maxGainDb.coerceAtMost(HARD_CEILING_DB)
        AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER,
        AudioEffectBackend.ANDROID_DYNAMICS_PROCESSING,
        -> tier.maxGainDb.coerceAtMost(EXTERNAL_NATIVE_EFFECT_CAP_DB)
        AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO ->
            tier.maxGainDb.coerceAtMost(EXPERIMENTAL_SESSION_ZERO_CAP_DB)
    }

    fun tierForMaxLimitDb(maxLimitDb: Float): BoostPolicyTier = when {
        !maxLimitDb.isFinite() || maxLimitDb <= BoostPolicyTier.DEFAULT_SAFE.maxGainDb -> BoostPolicyTier.DEFAULT_SAFE
        maxLimitDb <= BoostPolicyTier.EXTENDED.maxGainDb -> BoostPolicyTier.EXTENDED
        else -> BoostPolicyTier.LAB
    }

    fun clampGainDbFor(
        requestedDb: Float,
        tier: BoostPolicyTier,
        backend: AudioEffectBackend,
    ): TargetGainDb {
        if (!requestedDb.isFinite() || requestedDb <= 0.0f) return TargetGainDb(0.0f)
        val cap = maxGainDbFor(tier, backend)
        return TargetGainDb(requestedDb.coerceIn(0.0f, cap))
    }

    fun dbToMillibelsFor(
        requestedDb: Float,
        tier: BoostPolicyTier,
        backend: AudioEffectBackend,
    ): TargetGainMillibels {
        val clamped = clampGainDbFor(requestedDb, tier, backend)
        return TargetGainMillibels((clamped.db * 100.0f).roundToInt())
    }

    fun requiredWarningTier(gainDb: Float): Int? {
        if (!gainDb.isFinite() || gainDb <= WARNING_TIER_1_DB) return null
        return when {
            gainDb > WARNING_TIER_4_DB -> 64
            gainDb > WARNING_TIER_3_DB -> 48
            gainDb > WARNING_TIER_2_DB -> 36
            else -> 20
        }
    }

    fun applyBoost(
        audioSessionId: Int,
        enabled: Boolean,
        gainDb: Float,
        userConfirmedHighGain: Boolean,
        confirmedUpToDb: Float = if (userConfirmedHighGain) HARD_CEILING_DB else PRO_CEILING_DB,
    ): BoostApplyState {
        val coercedDb = if (gainDb.isFinite()) gainDb.coerceIn(0.0f, HARD_CEILING_DB) else 0.0f
        if (audioSessionId < 0) {
            return BoostApplyState(
                audioSessionId = audioSessionId,
                enabled = false,
                requestedGainDb = coercedDb,
                targetGainMb = 0,
                highBoostWarningShown = false,
                requiredWarningTierDb = null,
                message = "Invalid audio session ID ($audioSessionId).",
            )
        }
        val tier = requiredWarningTier(coercedDb)
        val effectiveConfirmed = if (userConfirmedHighGain) confirmedUpToDb.coerceAtLeast(PRO_CEILING_DB) else PRO_CEILING_DB
        if (enabled && coercedDb > effectiveConfirmed) {
            return BoostApplyState(
                audioSessionId = audioSessionId,
                enabled = false,
                requestedGainDb = coercedDb,
                targetGainMb = 0,
                highBoostWarningShown = true,
                requiredWarningTierDb = tier,
                message = "Extreme gain (> +${tier ?: 64} dB) requires one-time Extreme Boost unlock confirmation.",
            )
        }
        val mb = (coercedDb * 100.0f).roundToInt()
        val effectiveEnabled = enabled && mb > 0
        return BoostApplyState(
            audioSessionId = audioSessionId,
            enabled = effectiveEnabled,
            requestedGainDb = coercedDb,
            targetGainMb = if (effectiveEnabled) mb else 0,
            highBoostWarningShown = false,
            requiredWarningTierDb = tier,
            message = if (effectiveEnabled) "Applied +${"%.1f".format(coercedDb)} dB ($mb mB) to session $audioSessionId" else "Disabled",
        )
    }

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
