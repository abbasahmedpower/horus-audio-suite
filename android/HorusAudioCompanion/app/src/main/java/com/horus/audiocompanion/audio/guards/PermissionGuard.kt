package com.horus.audiocompanion.audio.guards

import com.horus.audiocompanion.data.VideoPermissionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks in-context runtime permission status (re-evaluated on Activity ON_RESUME).
 */
class PermissionGuard : HorusGuard {
    override val id: GuardId = GuardId.PERMISSION

    private val _status = MutableStateFlow(
        GuardStatus(
            id = id,
            title = "PermissionGuard",
            severity = GuardSeverity.WARNING,
            summary = "Permissions not yet checked",
            metric = "Pending",
        ),
    )
    override val status: StateFlow<GuardStatus> = _status.asStateFlow()

    fun refresh(
        audioGranted: Boolean,
        videoPermissionState: VideoPermissionState,
        bluetoothGranted: Boolean,
        notificationsGranted: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): List<String> {
        val missing = buildList {
            if (!audioGranted) add("Audio Library")
            if (videoPermissionState == VideoPermissionState.DENIED) add("Video Library")
            if (!bluetoothGranted) add("Bluetooth")
            if (!notificationsGranted) add("Notifications")
        }
        val partialVideo = videoPermissionState == VideoPermissionState.PARTIAL_ACCESS
        val severity = when {
            missing.isEmpty() && !partialVideo -> GuardSeverity.OK
            !audioGranted && videoPermissionState == VideoPermissionState.DENIED -> GuardSeverity.BLOCKED
            else -> GuardSeverity.WARNING
        }
        val summary = when {
            missing.isEmpty() && !partialVideo -> "All in-context permissions granted"
            missing.isEmpty() && partialVideo -> "Granted (Video in Android 14 partial access)"
            else -> "Missing: ${missing.joinToString()}"
        }
        _status.value = GuardStatus(
            id = id,
            title = "PermissionGuard",
            severity = severity,
            summary = summary,
            metric = "${4 - missing.size}/4 granted",
            updatedAtMs = nowMs,
        )
        return missing
    }
}
