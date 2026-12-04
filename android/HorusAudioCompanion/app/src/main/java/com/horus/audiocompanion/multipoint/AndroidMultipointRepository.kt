package com.horus.audiocompanion.multipoint

import android.content.Context

/**
 * Connects BluetoothConnectionObserver, AudioRouteMonitor, and CallStateObserver
 * to MultipointStatusManager, separating paired, connected, and active-route states.
 */
class AndroidMultipointRepository(
    context: Context,
    private val statusManager: MultipointStatusManager,
) {
    private val btObserver = BluetoothConnectionObserver(context)
    private val routeMonitor = AudioRouteMonitor(context)
    private val callObserver = CallStateObserver(context)

    fun refreshObservedState(hasConnectPermission: Boolean = false) {
        val btSnapshot = btObserver.inspect(hasConnectPermission)
        val paired = btSnapshot.pairedDeviceNames
        val route = routeMonitor.currentRouteLabel()
        val callActive = callObserver.isCallOrRingtoneActive()
        val budsName = paired.firstOrNull { it.contains("Redmi", ignoreCase = true) }

        statusManager.updateObservedLink(
            earbudsName = budsName,
            pairedList = paired,
            activeRoute = route,
            a2dpConnected = btSnapshot.a2dpConnected,
            hfpConnected = btSnapshot.hfpConnected,
            callActive = callActive,
            nativeMultipointVerified = CapabilityStatus.NOT_TESTED,
        )
    }
}
