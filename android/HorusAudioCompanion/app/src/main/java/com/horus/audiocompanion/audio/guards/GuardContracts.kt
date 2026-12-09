package com.horus.audiocompanion.audio.guards

import kotlinx.coroutines.flow.StateFlow

enum class GuardId {
    LIMITER,
    HEARING,
    SESSION,
    CONTROL,
    ROUTE,
    PERMISSION,
    THERMAL,
    HONESTY,
}

enum class GuardSeverity {
    OK,
    WARNING,
    INTERVENING,
    BLOCKED,
}

data class GuardStatus(
    val id: GuardId,
    val title: String,
    val severity: GuardSeverity,
    val summary: String,
    val metric: String = "",
    val updatedAtMs: Long = System.currentTimeMillis(),
)

interface HorusGuard {
    val id: GuardId
    val status: StateFlow<GuardStatus>
}
