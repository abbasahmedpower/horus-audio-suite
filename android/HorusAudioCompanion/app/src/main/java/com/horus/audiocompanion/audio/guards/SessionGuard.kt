package com.horus.audiocompanion.audio.guards

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Validates third-party audio sessions (non-zero, non-blank, never own HORUS package)
 * and releases stale sessions that stopped sending updates without a CLOSE broadcast.
 */
class SessionGuard(
    private val ownPackageName: String = "com.horus.audiocompanion",
    private val staleTimeoutMs: Long = 10L * 60L * 1000L,
) : HorusGuard {
    override val id: GuardId = GuardId.SESSION

    private val activeLastSeenMs = linkedMapOf<Pair<String, Int>, Long>()

    private val _status = MutableStateFlow(
        GuardStatus(
            id = id,
            title = "SessionGuard",
            severity = GuardSeverity.OK,
            summary = "No active third-party sessions tracked",
            metric = "0 active",
        ),
    )
    override val status: StateFlow<GuardStatus> = _status.asStateFlow()

    @Synchronized
    fun validateAndTrackOpen(
        packageName: String?,
        sessionId: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || sessionId <= 0 || pkg == ownPackageName) {
            _status.value = GuardStatus(
                id = id,
                title = "SessionGuard",
                severity = GuardSeverity.WARNING,
                summary = "Rejected invalid/own session (pkg='$pkg', sid=$sessionId)",
                metric = "${activeLastSeenMs.size} active",
                updatedAtMs = nowMs,
            )
            return false
        }
        activeLastSeenMs[pkg to sessionId] = nowMs
        _status.value = GuardStatus(
            id = id,
            title = "SessionGuard",
            severity = GuardSeverity.OK,
            summary = "Validated session #$sessionId ($pkg)",
            metric = "${activeLastSeenMs.size} active",
            updatedAtMs = nowMs,
        )
        return true
    }

    @Synchronized
    fun markClosed(packageName: String?, sessionId: Int, nowMs: Long = System.currentTimeMillis()) {
        val pkg = packageName?.trim().orEmpty()
        activeLastSeenMs.remove(pkg to sessionId)
        _status.value = GuardStatus(
            id = id,
            title = "SessionGuard",
            severity = GuardSeverity.OK,
            summary = "Closed session #$sessionId ($pkg)",
            metric = "${activeLastSeenMs.size} active",
            updatedAtMs = nowMs,
        )
    }

    @Synchronized
    fun pruneStaleSessions(
        nowMs: Long = System.currentTimeMillis(),
        onReleaseStale: (packageName: String, sessionId: Int) -> Unit,
    ): List<Pair<String, Int>> {
        val stale = activeLastSeenMs.entries
            .filter { (_, lastSeen) -> nowMs - lastSeen >= staleTimeoutMs }
            .map { it.key }
        stale.forEach { key ->
            activeLastSeenMs.remove(key)
            onReleaseStale(key.first, key.second)
        }
        if (stale.isNotEmpty()) {
            _status.value = GuardStatus(
                id = id,
                title = "SessionGuard",
                severity = GuardSeverity.INTERVENING,
                summary = "Released ${stale.size} stale session(s)",
                metric = "${activeLastSeenMs.size} active",
                updatedAtMs = nowMs,
            )
        }
        return stale
    }
}
