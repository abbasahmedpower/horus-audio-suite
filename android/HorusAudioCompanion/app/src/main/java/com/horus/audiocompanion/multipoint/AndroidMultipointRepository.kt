package com.horus.audiocompanion.multipoint

import android.content.Context
import android.media.AudioManager
import java.util.concurrent.Executors

/**
 * Connects BluetoothConnectionObserver, AudioRouteMonitor, CallStateObserver,
 * and HorusLanMultipointEngine to MultipointStatusManager.
 */
class AndroidMultipointRepository(
    private val context: Context,
    private val statusManager: MultipointStatusManager,
) {
    private val btObserver = BluetoothConnectionObserver(context)
    private val routeMonitor = AudioRouteMonitor(context)
    private val callObserver = CallStateObserver(context)
    private val lanEngine = HorusLanMultipointEngine()
    private val handoffExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HorusLanHandoff").apply { isDaemon = true }
    }

    fun refreshObservedState(hasConnectPermission: Boolean = false) {
        val btSnapshot = btObserver.inspect(hasConnectPermission)
        val paired = btSnapshot.pairedDeviceNames
        val route = routeMonitor.currentRouteLabel()
        val callActive = callObserver.isCallOrRingtoneActive()
        val budsName = paired.firstOrNull {
            it.contains("Redmi", ignoreCase = true) ||
                it.contains("Buds", ignoreCase = true) ||
                it.contains("Pods", ignoreCase = true)
        } ?: paired.firstOrNull()

        statusManager.updateObservedLink(
            earbudsName = budsName,
            pairedList = paired,
            activeRoute = route,
            a2dpConnected = btSnapshot.a2dpConnected,
            hfpConnected = btSnapshot.hfpConnected,
            callActive = callActive,
            nativeMultipointVerified = if (statusManager.state.value.discoveredPeers.isNotEmpty()) {
                CapabilityStatus.PARTIALLY_SUPPORTED
            } else {
                CapabilityStatus.NOT_TESTED
            },
        )
    }

    fun startLanDiscovery() {
        val started = lanEngine.start(
            headsetProvider = { statusManager.state.value.connectedEarbuds },
            audioActiveProvider = {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.isMusicActive == true
            },
            onPeersChanged = { peers ->
                statusManager.updateDiscoveredPeers(peers)
            },
            onHandoffRequested = { fromHost, headset ->
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                runCatching { am?.setParameters("A2dpSuspended=true") }
                statusManager.setLanStatusMessage("Released audio route for $fromHost ($headset)")
                "Audio route released on Android for $fromHost"
            },
        )
        if (started) {
            statusManager.updateLanDiscoveryState(
                listening = true,
                udpPort = lanEngine.boundUdpPort,
                tcpPort = lanEngine.boundTcpPort,
                message = "LAN Discovery active on UDP ${lanEngine.boundUdpPort} / TCP ${lanEngine.boundTcpPort}",
            )
        } else {
            statusManager.updateLanDiscoveryState(
                listening = false,
                udpPort = HorusLanProtocol.DEFAULT_UDP_PORT,
                tcpPort = HorusLanProtocol.DEFAULT_TCP_PORT,
                message = "Failed to bind LAN ports",
            )
        }
    }

    fun stopLanDiscovery() {
        lanEngine.stop()
        statusManager.updateLanDiscoveryState(
            listening = false,
            udpPort = HorusLanProtocol.DEFAULT_UDP_PORT,
            tcpPort = HorusLanProtocol.DEFAULT_TCP_PORT,
            message = "LAN Discovery stopped",
        )
    }

    fun requestAudioHandoff(peer: LanPeerInfo) {
        val headset = statusManager.state.value.connectedEarbuds
        handoffExecutor.execute {
            val result = lanEngine.sendHandoffRequest(peer.ipAddress, peer.tcpPort, headset)
            result.onSuccess { msg ->
                statusManager.setLanStatusMessage("Handoff -> ${peer.hostName}: $msg")
            }.onFailure { err ->
                statusManager.setLanStatusMessage("Handoff failed (${peer.hostName}): ${err.message}")
            }
        }
    }

    fun setAutoHandoffOnCall(enabled: Boolean) {
        statusManager.setPauseOnCall(enabled)
        statusManager.setLanStatusMessage(
            if (enabled) "Auto-handoff on incoming call enabled" else "Auto-handoff on incoming call disabled",
        )
    }
}
