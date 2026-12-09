package com.horus.audiocompanion.audio.guards

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class HonestBoostUiState {
    PROCESSING_ACTIVE,
    PLAYBACK_DETECTED,
    STANDBY,
    UNSUPPORTED_SESSION,
    EFFECT_CONTROL_LOST,
    FAILED,
}

data class VerifiedAudioEvidence(
    val effectCreated: Boolean,
    val effectEnabled: Boolean,
    val hasControl: Boolean,
    val verifiedGainDb: Float,
    val playbackDetected: Boolean,
    val unsupported: Boolean = false,
    val failureReason: String? = null,
)

/**
 * Enforces Ground Rule 5: UI may NEVER show "Boost Active" (`PROCESSING_ACTIVE`)
 * unless an effect was created, enabled, verified in control, and applying finite gain > 0 dB.
 */
class HonestyGuard : HorusGuard {
    override val id: GuardId = GuardId.HONESTY

    private val _status = MutableStateFlow(
        GuardStatus(
            id = id,
            title = "HonestyGuard",
            severity = GuardSeverity.OK,
            summary = "UI status backed strictly by verified effect evidence",
            metric = "STANDBY",
        ),
    )
    override val status: StateFlow<GuardStatus> = _status.asStateFlow()

    fun resolveHonestState(
        evidence: VerifiedAudioEvidence,
        claimedActiveByCaller: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): HonestBoostUiState {
        val verifiedActive = evidence.effectCreated &&
            evidence.effectEnabled &&
            evidence.hasControl &&
            evidence.verifiedGainDb.isFinite() &&
            evidence.verifiedGainDb > 0f &&
            !evidence.unsupported &&
            evidence.failureReason == null

        val resolved = when {
            verifiedActive -> HonestBoostUiState.PROCESSING_ACTIVE
            evidence.unsupported -> HonestBoostUiState.UNSUPPORTED_SESSION
            evidence.effectCreated && !evidence.hasControl -> HonestBoostUiState.EFFECT_CONTROL_LOST
            evidence.failureReason != null -> HonestBoostUiState.FAILED
            evidence.playbackDetected -> HonestBoostUiState.PLAYBACK_DETECTED
            else -> HonestBoostUiState.STANDBY
        }

        val vetoedFalseClaim = claimedActiveByCaller && resolved != HonestBoostUiState.PROCESSING_ACTIVE
        _status.value = GuardStatus(
            id = id,
            title = "HonestyGuard",
            severity = if (vetoedFalseClaim) GuardSeverity.INTERVENING else GuardSeverity.OK,
            summary = if (vetoedFalseClaim) {
                "Vetoed unverified 'Boost Active' claim -> downgraded to ${resolved.name}"
            } else {
                "Verified UI state: ${resolved.name}"
            },
            metric = resolved.name,
            updatedAtMs = nowMs,
        )
        return resolved
    }
}
