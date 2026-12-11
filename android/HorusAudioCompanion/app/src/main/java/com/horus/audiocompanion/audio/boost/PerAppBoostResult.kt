package com.horus.audiocompanion.audio.boost

/**
 * Per-app external boost UI model (Task 8):
 * Guarantees EVERY external app displays one of five truthful outcomes with a non-blank
 * human-readable explanation — NEVER bare "UNSUPPORTED".
 */
enum class PerAppBoostOutcome {
    NOT_ANNOUNCED,
    PENDING,
    APPLIED,
    REFUSED,
    UNSUPPORTED,
}

data class PerAppExternalBoostUiModel(
    val packageName: String,
    val audioSessionId: Int?,
    val outcome: PerAppBoostOutcome,
    val configuredGainDb: Float = 0.0f,
    val measuredDeltaDb: Float? = null,
    val discoverySource: SessionDiscoverySource = SessionDiscoverySource.BROADCAST_OPEN_EFFECT_SESSION,
    val reason: String,
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    init {
        require(packageName.isNotBlank()) { "packageName must not be blank" }
        require(reason.isNotBlank()) { "reason must not be blank (bare UNSUPPORTED is forbidden)" }
        require(reason.trim() != "UNSUPPORTED") { "Bare 'UNSUPPORTED' without explanation is forbidden" }
    }

    fun formatBadgeText(): String = when (outcome) {
        PerAppBoostOutcome.NOT_ANNOUNCED -> "NOT_ANNOUNCED"
        PerAppBoostOutcome.PENDING -> "PENDING"
        PerAppBoostOutcome.APPLIED -> {
            val measured = measuredDeltaDb
            if (measured != null && measured.isFinite()) {
                "APPLIED (+${"%.1f".format(measured)} dB measured)"
            } else {
                "APPLIED (+${"%.1f".format(configuredGainDb)} dB configured • unmeasured)"
            }
        }
        PerAppBoostOutcome.REFUSED -> "REFUSED($reason)"
        PerAppBoostOutcome.UNSUPPORTED -> "UNSUPPORTED($reason)"
    }

    fun formatSummaryLine(): String {
        val sidPart = audioSessionId?.let { " #$it" } ?: ""
        return when (outcome) {
            PerAppBoostOutcome.NOT_ANNOUNCED -> "$packageName: NOT_ANNOUNCED — $reason"
            PerAppBoostOutcome.PENDING -> "$packageName$sidPart: PENDING — $reason"
            PerAppBoostOutcome.APPLIED -> "$packageName$sidPart: ${formatBadgeText()} — $reason"
            PerAppBoostOutcome.REFUSED -> "$packageName$sidPart: REFUSED($reason)"
            PerAppBoostOutcome.UNSUPPORTED -> "$packageName$sidPart: UNSUPPORTED($reason)"
        }
    }
}
