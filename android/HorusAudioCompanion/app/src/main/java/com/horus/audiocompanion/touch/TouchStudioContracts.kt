package com.horus.audiocompanion.touch

import com.horus.audiocompanion.capability.DeviceCapabilityStatus

enum class TouchScope {
    /** Remaps standard Android AVRCP/MediaSession KeyEvents inside HORUS Player only. */
    HORUS_PLAYER_ONLY,

    /** Native earbud touch configuration (disabled unless supported by verified vendor documentation). */
    NATIVE_EARBUD_CONFIGURATION,
}

enum class MediaGestureEvent {
    PLAY_PAUSE,
    NEXT_TRACK,
    PREVIOUS_TRACK,
    UNKNOWN_KEY_EVENT,
}

data class TouchCapabilityReport(
    val deviceModel: String,
    val scope: TouchScope,
    val status: DeviceCapabilityStatus,
    val leftRightDistinguishableOnAndroid: Boolean = false,
    val notes: String,
)

interface TouchCapabilityManager {
    fun evaluateCapabilities(deviceModel: String): List<TouchCapabilityReport>
    fun isNativeConfigAllowed(): Boolean = false
}

interface MediaButtonEventObserver {
    fun onAndroidMediaKeyCode(keyCode: Int): MediaGestureEvent
}

interface TouchMappingEngine {
    fun resolveAction(scope: TouchScope, event: MediaGestureEvent): String?
}

interface TouchProfileRepository {
    fun listProfileNames(): List<String>
    fun loadMapping(profileName: String): Map<MediaGestureEvent, String>
}

class DefaultHorusTouchManager : TouchCapabilityManager, MediaButtonEventObserver, TouchMappingEngine {
    override fun evaluateCapabilities(deviceModel: String): List<TouchCapabilityReport> = listOf(
        TouchCapabilityReport(
            deviceModel = deviceModel,
            scope = TouchScope.HORUS_PLAYER_ONLY,
            status = DeviceCapabilityStatus.OFFICIAL_SUPPORTED,
            leftRightDistinguishableOnAndroid = false,
            notes = "Android MediaSession receives aggregate AVRCP key events; physical L/R earbud identity is not exposed.",
        ),
        TouchCapabilityReport(
            deviceModel = deviceModel,
            scope = TouchScope.NATIVE_EARBUD_CONFIGURATION,
            status = DeviceCapabilityStatus.UNKNOWN,
            leftRightDistinguishableOnAndroid = false,
            notes = "Disabled: no verified public vendor protocol for native Redmi Buds 4 Lite (M2231E1) touch remapping.",
        ),
    )

    override fun onAndroidMediaKeyCode(keyCode: Int): MediaGestureEvent = when (keyCode) {
        85, 126, 127 -> MediaGestureEvent.PLAY_PAUSE
        87 -> MediaGestureEvent.NEXT_TRACK
        88 -> MediaGestureEvent.PREVIOUS_TRACK
        else -> MediaGestureEvent.UNKNOWN_KEY_EVENT
    }

    override fun resolveAction(scope: TouchScope, event: MediaGestureEvent): String? {
        if (scope == TouchScope.NATIVE_EARBUD_CONFIGURATION) return null
        return when (event) {
            MediaGestureEvent.PLAY_PAUSE -> "horus.player.toggle_playback"
            MediaGestureEvent.NEXT_TRACK -> "horus.player.next_preset_or_track"
            MediaGestureEvent.PREVIOUS_TRACK -> "horus.player.prev_preset_or_track"
            MediaGestureEvent.UNKNOWN_KEY_EVENT -> null
        }
    }
}
