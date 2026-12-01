package com.horus.audiocompanion.multipoint

/**
 * Coordinates Mode A (Native Multipoint, only when VERIFIED_SUPPORTED) vs
 * Mode B (Call Priority & Audio Resumption fallback).
 */
class AudioSourceCoordinator(
    private val history: ConnectionHistoryRepository = ConnectionHistoryRepository(),
) {
    private var state = MultipointUiState()

    fun currentState(): MultipointUiState = state

    fun effectiveMode(): OrchestrationMode {
        return if (state.nativeMultipointStatus == CapabilityStatus.VERIFIED_SUPPORTED) {
            OrchestrationMode.MODE_A_NATIVE_MULTIPOINT
        } else {
            OrchestrationMode.MODE_B_CALL_PRIORITY_RESUMPTION
        }
    }

    fun selectProfile(profileType: ConnectionProfileType) {
        state = state.copy(
            selectedProfile = profileType,
            lastTransition = "Selected profile ${profileType.name}",
        )
        history.record("PROFILE_SELECT", profileType.name)
    }

    fun onCallStateChanged(callActive: Boolean, hostName: String = "Android Phone") {
        val transition = if (callActive) {
            "Call active on $hostName (${effectiveMode().name})"
        } else {
            "Call ended on $hostName; media resumption eligible=${state.resumeAfterCall}"
        }
        state = state.copy(
            currentCallSource = if (callActive) hostName else "None",
            lastTransition = transition,
        )
        history.record(if (callActive) "CALL_START" else "CALL_END", transition)
    }

    fun updateOptions(
        callPriority: Boolean? = null,
        pauseOnCall: Boolean? = null,
        resumeAfterCall: Boolean? = null,
        notifications: Boolean? = null,
    ) {
        state = state.copy(
            callPriorityEnabled = callPriority ?: state.callPriorityEnabled,
            pauseOnCall = pauseOnCall ?: state.pauseOnCall,
            resumeAfterCall = resumeAfterCall ?: state.resumeAfterCall,
            notificationsEnabled = notifications ?: state.notificationsEnabled,
        )
    }
}
