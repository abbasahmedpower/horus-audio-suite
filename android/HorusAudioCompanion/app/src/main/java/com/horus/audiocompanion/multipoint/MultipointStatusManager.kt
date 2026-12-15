package com.horus.audiocompanion.multipoint

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class CapabilityStatus {
    VERIFIED_SUPPORTED,
    VERIFIED_UNSUPPORTED,
    PARTIALLY_SUPPORTED,
    NOT_TESTED,
    UNKNOWN,
}

enum class OrchestrationMode {
    MODE_A_NATIVE_MULTIPOINT,
    MODE_B_CALL_PRIORITY_RESUMPTION,
}

enum class ConnectionProfileType {
    ANDROID_WINDOWS,
    ANDROID_FEDORA,
    DUAL_ANDROID,
    WINDOWS_FEDORA,
}

data class SavedHostProfile(
    val profileType: ConnectionProfileType,
    val primaryHost: String,
    val secondaryHost: String,
    val pauseComputerOnCall: Boolean = true,
    val resumeComputerAfterCall: Boolean = true,
)

data class MultipointUiState(
    val connectedEarbuds: String = "Not Available",
    val pairedDevices: List<String> = emptyList(),
    val activeHost: String = "Not Available",
    val activeProfiles: List<String> = emptyList(),
    val currentMediaSource: String = "Not Available",
    val currentCallSource: String = "None",
    val currentAudioRoute: String = "Not Available",
    val connectionQuality: String = "Not Verified",
    val lastTransition: String = "None",
    val mode: OrchestrationMode = OrchestrationMode.MODE_B_CALL_PRIORITY_RESUMPTION,
    val nativeMultipointStatus: CapabilityStatus = CapabilityStatus.NOT_TESTED,
    val internalMixingStatus: CapabilityStatus = CapabilityStatus.NOT_TESTED,
    val callPriorityEnabled: Boolean = true,
    val pauseOnCall: Boolean = true,
    val resumeAfterCall: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val selectedProfile: ConnectionProfileType = ConnectionProfileType.ANDROID_WINDOWS,
    val lanListening: Boolean = false,
    val lanUdpPort: Int = HorusLanProtocol.DEFAULT_UDP_PORT,
    val lanTcpPort: Int = HorusLanProtocol.DEFAULT_TCP_PORT,
    val discoveredPeers: List<LanPeerInfo> = emptyList(),
    val lanStatusMessage: String? = null,
)

/**
 * Single authoritative state holder for Multipoint Control Center.
 * Never fabricates active audio routes or verified hardware multipoint status.
 */
class MultipointStatusManager(
    private val coordinator: AudioSourceCoordinator = AudioSourceCoordinator(),
) {
    private val _state = MutableStateFlow(MultipointUiState())
    val state: StateFlow<MultipointUiState> = _state.asStateFlow()

    fun toggleCallPriority(enabled: Boolean) {
        _state.update {
            it.copy(
                callPriorityEnabled = enabled,
                lastTransition = "Call Priority ${if (enabled) "Enabled" else "Disabled"}",
            )
        }
    }

    fun selectProfile(profile: ConnectionProfileType) {
        _state.update {
            it.copy(
                selectedProfile = profile,
                lastTransition = "Profile -> ${profile.name}",
            )
        }
    }

    fun setPauseOnCall(enabled: Boolean) {
        _state.update { it.copy(pauseOnCall = enabled) }
    }

    fun setResumeAfterCall(enabled: Boolean) {
        _state.update { it.copy(resumeAfterCall = enabled) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        _state.update { it.copy(notificationsEnabled = enabled) }
    }

    fun updateLanDiscoveryState(listening: Boolean, udpPort: Int, tcpPort: Int, message: String? = null) {
        _state.update {
            it.copy(
                lanListening = listening,
                lanUdpPort = udpPort,
                lanTcpPort = tcpPort,
                lanStatusMessage = message ?: it.lanStatusMessage,
            )
        }
    }

    fun updateDiscoveredPeers(peers: List<LanPeerInfo>) {
        _state.update {
            it.copy(
                discoveredPeers = peers,
                nativeMultipointStatus = if (peers.isNotEmpty()) CapabilityStatus.PARTIALLY_SUPPORTED else it.nativeMultipointStatus,
            )
        }
    }

    fun setLanStatusMessage(message: String) {
        _state.update {
            it.copy(
                lanStatusMessage = message,
                lastTransition = message,
            )
        }
    }

    fun updateObservedLink(
        earbudsName: String?,
        pairedList: List<String>,
        activeRoute: String?,
        a2dpConnected: Boolean,
        hfpConnected: Boolean,
        callActive: Boolean,
        nativeMultipointVerified: CapabilityStatus = CapabilityStatus.NOT_TESTED,
    ) {
        val activeProfiles = buildList {
            if (a2dpConnected) add("A2DP")
            if (hfpConnected) add("HFP")
        }
        val effectiveMode = if (nativeMultipointVerified == CapabilityStatus.VERIFIED_SUPPORTED) {
            OrchestrationMode.MODE_A_NATIVE_MULTIPOINT
        } else {
            OrchestrationMode.MODE_B_CALL_PRIORITY_RESUMPTION
        }
        _state.update {
            it.copy(
                connectedEarbuds = earbudsName ?: "Not Available",
                pairedDevices = pairedList,
                activeHost = if (a2dpConnected || hfpConnected) "This Android Device" else "Not Available",
                activeProfiles = activeProfiles,
                currentAudioRoute = activeRoute ?: "Not Available",
                currentMediaSource = if (a2dpConnected && !callActive) "Local / A2DP" else "Not Available",
                currentCallSource = if (callActive && hfpConnected) "Cellular / HFP" else "None",
                mode = effectiveMode,
                nativeMultipointStatus = nativeMultipointVerified,
                lastTransition = "Link state updated (${activeProfiles.joinToString("+").ifEmpty { "Idle" }})",
            )
        }
    }
}
