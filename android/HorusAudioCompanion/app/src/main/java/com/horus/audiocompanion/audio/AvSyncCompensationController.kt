package com.horus.audiocompanion.audio

enum class AvOffsetTrust {
    UNVERIFIED_DEFAULT,
    USER_ESTIMATED,
    MEASURED_LOOPBACK,
}

data class AvRouteOffset(
    val routeKey: String,
    val offsetMs: Int,
    val trust: AvOffsetTrust,
)

/**
 * Route-specific A/V sync offset compensator.
 * Persists offsets keyed by route+codec, bounded to [-500, +500] ms,
 * and never assumes Bluetooth latency is constant across routes.
 */
class AvSyncCompensationController {
    private val offsetsByRoute = mutableMapOf<String, AvRouteOffset>()
    var activeRouteKey: String = "PHONE_SPEAKER"
        private set

    fun onRouteOrCodecChanged(routeKey: String): AvRouteOffset {
        val cleanKey = routeKey.trim().ifEmpty { "UNKNOWN_ROUTE" }
        activeRouteKey = cleanKey
        return offsetsByRoute[cleanKey] ?: AvRouteOffset(cleanKey, 0, AvOffsetTrust.UNVERIFIED_DEFAULT)
    }

    fun setOffsetForActiveRoute(offsetMs: Int, trust: AvOffsetTrust = AvOffsetTrust.USER_ESTIMATED): AvRouteOffset {
        val clamped = offsetMs.coerceIn(-500, 500)
        val entry = AvRouteOffset(activeRouteKey, clamped, trust)
        offsetsByRoute[activeRouteKey] = entry
        return entry
    }

    fun getActiveOffset(): AvRouteOffset =
        offsetsByRoute[activeRouteKey] ?: AvRouteOffset(activeRouteKey, 0, AvOffsetTrust.UNVERIFIED_DEFAULT)
}
