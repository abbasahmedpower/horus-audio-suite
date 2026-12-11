package com.horus.audiocompanion.audio.dsp

sealed interface AutoEqDecision {
    data object NoChange : AutoEqDecision
    data class Apply(val match: AutoEqMatch, val bandsDb: FloatArray, val digitalGainDb: Float = 0.0f) : AutoEqDecision
    /** Restore flat EQ / 0 dB gain (safe state). */
    data class Reset(val reason: String) : AutoEqDecision
    /** A match existed but policy refused to apply it (nothing was applied). */
    data class Rejected(val reason: String) : AutoEqDecision
}

/**
 * Pure, idempotent connect/disconnect policy for AutoEQ (no Android types).
 * Applies only provenance-documented profiles with an unambiguous identity (Fast Pair ID or exact alias),
 * never raises digital gain, and restores flat EQ on disconnect / device change / mismatch.
 */
class AutoEqConnectionController(private val matcherProvider: () -> AutoEqMatcher) {
    companion object {
        const val MIN_AUTO_APPLY_CONFIDENCE = 90
    }

    private var appliedModelId: String? = null
    val activeModelId: String? get() = appliedModelId

    fun onConnectionChanged(connected: Boolean, deviceName: String?, fastPairModelId: String?): AutoEqDecision {
        if (!connected) return resetIfApplied("Headset disconnected") ?: AutoEqDecision.NoChange
        val match = matcherProvider().resolve(deviceName, fastPairModelId)
            ?: return resetIfApplied("Device no longer matches an AutoEQ profile")
                ?: AutoEqDecision.Rejected("No unambiguous AutoEQ profile for this device")
        val p = match.profile
        if (!p.isApplicableByPolicy) {
            return resetIfApplied("Profile '${p.modelId}' lacks verified provenance")
                ?: AutoEqDecision.Rejected("Profile '${p.modelId}' (${p.profileOrigin}) is not auto-applicable")
        }
        if (match.confidence < MIN_AUTO_APPLY_CONFIDENCE) {
            return resetIfApplied("Match confidence ${match.confidence} below policy")
                ?: AutoEqDecision.Rejected("Match confidence ${match.confidence} below $MIN_AUTO_APPLY_CONFIDENCE")
        }
        if (appliedModelId == p.modelId) return AutoEqDecision.NoChange // idempotent
        appliedModelId = p.modelId
        return AutoEqDecision.Apply(match, p.eq10BandDb.map { it.coerceIn(-12f, 12f) }.toFloatArray(), 0.0f)
    }

    private fun resetIfApplied(reason: String): AutoEqDecision? {
        if (appliedModelId == null) return null
        appliedModelId = null
        return AutoEqDecision.Reset(reason)
    }
}
