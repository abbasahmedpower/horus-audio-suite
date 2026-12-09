package com.horus.audiocompanion.audio.guards

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class GuardOutputRoute(val recommendedProfile: String, val maxSafeBoostDb: Float, val isEarbudsOrHeadset: Boolean) {
    PHONE_SPEAKER("Speaker Safe", 12.0f, false),
    BLUETOOTH_EARBUDS("Earbuds Balanced", 8.0f, true),
    LE_AUDIO("LE Audio Balanced", 8.0f, true),
    WIRED_HEADSET("Wired Studio", 10.0f, true),
    USB_AUDIO("USB DAC Clean", 8.0f, true),
}

data class RouteProfileDecision(
    val route: GuardOutputRoute,
    val deviceName: String,
    val recommendedProfile: String,
    val maxSafeBoostDb: Float,
    val routeChanged: Boolean,
)

/**
 * Monitors audio route changes (Bluetooth / Wired / USB / Speaker) and switches safe profile caps.
 */
class RouteGuard : HorusGuard {
    override val id: GuardId = GuardId.ROUTE

    private var currentRoute: GuardOutputRoute = GuardOutputRoute.PHONE_SPEAKER
    private var currentDeviceName: String = "Phone Speaker"

    private val _status = MutableStateFlow(
        GuardStatus(
            id = id,
            title = "RouteGuard",
            severity = GuardSeverity.OK,
            summary = "Route: Phone Speaker (profile: Speaker Safe)",
            metric = "Cap +12.0 dB",
        ),
    )
    override val status: StateFlow<GuardStatus> = _status.asStateFlow()

    fun onRouteChanged(
        route: GuardOutputRoute,
        deviceName: String,
        nowMs: Long = System.currentTimeMillis(),
    ): RouteProfileDecision {
        val cleanName = deviceName.trim().ifEmpty { route.name }
        val changed = route != currentRoute || cleanName != currentDeviceName
        currentRoute = route
        currentDeviceName = cleanName
        _status.value = GuardStatus(
            id = id,
            title = "RouteGuard",
            severity = if (changed) GuardSeverity.INTERVENING else GuardSeverity.OK,
            summary = "Route: $cleanName -> ${route.recommendedProfile}",
            metric = "Cap +${route.maxSafeBoostDb} dB",
            updatedAtMs = nowMs,
        )
        return RouteProfileDecision(
            route = route,
            deviceName = cleanName,
            recommendedProfile = route.recommendedProfile,
            maxSafeBoostDb = route.maxSafeBoostDb,
            routeChanged = changed,
        )
    }

    fun currentRoute(): GuardOutputRoute = currentRoute
}
