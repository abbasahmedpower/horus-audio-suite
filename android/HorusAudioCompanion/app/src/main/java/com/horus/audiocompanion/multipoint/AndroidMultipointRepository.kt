package com.horus.audiocompanion.multipoint

import android.content.Context

/**
 * Connects BluetoothConnectionObserver, AudioRouteMonitor, and CallStateObserver
 * to MultipointStatusManager so UI state reflects real platform observations.
 */
class AndroidMultipointRepository(
    context: Context,
    private val statusManager: MultipointStatusManager,
) {
    private val btObserver = BluetoothConnectionObserver(context)
    private val routeMonitor = AudioRouteMonitor(context)
    private val callObserver = CallStateObserver(context)

    fun refreshObservedState() {
        val paired = btObserver.getPairedDevices()
        val route = routeMonitor.getCurrentAudioRoute()
        val callActive = callObserver.isCallActive()
        val budsName = paired.firstOrNull { it.contains("Redmi", ignoreCase = true) }
        val routeIsBt = route.contains("Bluetooth", ignoreCase = true) || route.contains("A2DP", ignoreCase = true)

        statusManager.updateObservedLink(
            earbudsName = budsName,
            pairedList = paired,
            activeRoute = route,
            a2dpConnected = routeIsBt,
            hfpConnected = callActive && routeIsBt,
            callActive = callActive,
            nativeMultipointVerified = CapabilityStatus.NOT_TESTED,
        )
    }
}
