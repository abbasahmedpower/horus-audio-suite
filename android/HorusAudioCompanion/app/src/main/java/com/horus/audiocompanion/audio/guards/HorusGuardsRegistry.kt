package com.horus.audiocompanion.audio.guards

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * Central registry exposing all 8 HORUS safety guards as a single reactive `Flow<List<GuardStatus>>`
 * for real-time display in `DiagnosticsScreen`.
 */
class HorusGuardsRegistry(
    val limiterGuard: LimiterGuard = LimiterGuard(),
    val hearingGuard: HearingGuard = HearingGuard(),
    val sessionGuard: SessionGuard = SessionGuard(),
    val controlGuard: ControlGuard = ControlGuard(),
    val routeGuard: RouteGuard = RouteGuard(),
    val permissionGuard: PermissionGuard = PermissionGuard(),
    val thermalGuard: ThermalGuard = ThermalGuard(),
    val honestyGuard: HonestyGuard = HonestyGuard(),
) {
    val guards: List<HorusGuard> = listOf(
        limiterGuard,
        hearingGuard,
        sessionGuard,
        controlGuard,
        routeGuard,
        permissionGuard,
        thermalGuard,
        honestyGuard,
    )

    val allStatuses: Flow<List<GuardStatus>> = combine(guards.map { it.status }) { arr ->
        arr.toList()
    }

    fun snapshot(): List<GuardStatus> = guards.map { it.status.value }
}
