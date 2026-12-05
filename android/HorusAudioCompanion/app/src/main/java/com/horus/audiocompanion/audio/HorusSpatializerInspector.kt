package com.horus.audiocompanion.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.Spatializer
import android.os.Build

enum class PlatformSpatializerStatus {
    ENABLED,
    AVAILABLE_DISABLED,
    UNAVAILABLE,
    NOT_SUPPORTED_API,
}

data class AndroidSpatializerSnapshot(
    val status: PlatformSpatializerStatus,
    val immersiveLevel: Int,
    val canBeSpatializedStereo: Boolean,
    val headTrackerAvailable: Boolean,
    val activePathLabel: String,
)

/**
 * Queries Android's public Spatializer API (API 32+) and head-tracker availability (API 33+)
 * without double-spatializing or claiming unsupported global processing.
 */
class HorusSpatializerInspector(context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun inspect(): AndroidSpatializerSnapshot {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S_V2) {
            return AndroidSpatializerSnapshot(
                status = PlatformSpatializerStatus.NOT_SUPPORTED_API,
                immersiveLevel = 0,
                canBeSpatializedStereo = false,
                headTrackerAvailable = false,
                activePathLabel = "HORUS AETHER / Stereo (Android < 12L)",
            )
        }
        val spatializer = audioManager.spatializer
        val level = spatializer.immersiveAudioLevel
        val available = spatializer.isAvailable
        val enabled = spatializer.isEnabled
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(48000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val canSpatialize = runCatching { spatializer.canBeSpatialized(attrs, fmt) }.getOrDefault(false)
        val headTrack = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { spatializer.isHeadTrackerAvailable }.getOrDefault(false)
        } else {
            false
        }
        val status = when {
            level == Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE || !available -> PlatformSpatializerStatus.UNAVAILABLE
            enabled -> PlatformSpatializerStatus.ENABLED
            else -> PlatformSpatializerStatus.AVAILABLE_DISABLED
        }
        val label = if (status == PlatformSpatializerStatus.ENABLED) {
            "NATIVE_SPATIAL_PLATFORM (Android Spatializer Active)"
        } else {
            "HORUS_AETHER_BINAURAL / Stereo Bypass"
        }
        return AndroidSpatializerSnapshot(
            status = status,
            immersiveLevel = level,
            canBeSpatializedStereo = canSpatialize,
            headTrackerAvailable = headTrack,
            activePathLabel = label,
        )
    }
}
