package com.horus.audiocompanion.multipoint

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
)
