package com.horus.audiocompanion.audio.guards

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks AudioEffect control ownership; re-applies settings when control is regained
 * and escalates honestly to BLOCKED if another app/OEM repeatedly steals control.
 */
class ControlGuard(
    private val maxReapplyAttempts: Int = 3,
) : HorusGuard {
    override val id: GuardId = GuardId.CONTROL

    private val lossCounts = mutableMapOf<Int, Int>()

    private val _status = MutableStateFlow(
        GuardStatus(
            id = id,
            title = "ControlGuard",
            severity = GuardSeverity.OK,
            summary = "Effect control nominal",
            metric = "0 losses",
        ),
    )
    override val status: StateFlow<GuardStatus> = _status.asStateFlow()

    @Synchronized
    fun onControlLost(sessionId: Int, nowMs: Long = System.currentTimeMillis()): Boolean {
        val count = (lossCounts[sessionId] ?: 0) + 1
        lossCounts[sessionId] = count
        val canRetry = count <= maxReapplyAttempts
        _status.value = GuardStatus(
            id = id,
            title = "ControlGuard",
            severity = if (canRetry) GuardSeverity.WARNING else GuardSeverity.BLOCKED,
            summary = if (canRetry) {
                "Control lost on session #$sessionId (attempt $count/$maxReapplyAttempts — ready to re-apply)"
            } else {
                "Effect control permanently preempted on session #$sessionId by another app/OEM"
            },
            metric = "Losses: $count",
            updatedAtMs = nowMs,
        )
        return canRetry
    }

    @Synchronized
    fun onControlRegained(
        sessionId: Int,
        nowMs: Long = System.currentTimeMillis(),
        reapplyAction: () -> Boolean,
    ): Boolean {
        val ok = reapplyAction()
        if (ok) {
            lossCounts.remove(sessionId)
            _status.value = GuardStatus(
                id = id,
                title = "ControlGuard",
                severity = GuardSeverity.INTERVENING,
                summary = "Control regained on session #$sessionId — settings re-applied",
                metric = "Restored",
                updatedAtMs = nowMs,
            )
        } else {
            _status.value = GuardStatus(
                id = id,
                title = "ControlGuard",
                severity = GuardSeverity.BLOCKED,
                summary = "Re-apply failed after control regained on session #$sessionId",
                metric = "Reapply failed",
                updatedAtMs = nowMs,
            )
        }
        return ok
    }
}
