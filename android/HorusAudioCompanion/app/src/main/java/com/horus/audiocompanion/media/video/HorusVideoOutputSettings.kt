package com.horus.audiocompanion.media.video

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

enum class HdmiAudioOutputMode(val label: String) {
    PROCESSED_PCM("Processed PCM (Keep MaxBoost & EQ)"),
    HDMI_PASSTHROUGH("HDMI Passthrough (Bypass MaxBoost/EQ)"),
}

data class VideoOutputSettings(
    val defaultDecoderMode: VideoDecoderPreference = VideoDecoderPreference.HW,
    val seamlessAutoFallback: Boolean = true,
    val hdmiExternalDisplayEnabled: Boolean = true,
    val hdmiAudioMode: HdmiAudioOutputMode = HdmiAudioOutputMode.PROCESSED_PCM,
)

data class HdmiHardwareStatus(
    val presentationDisplayCount: Int,
    val presentationDisplayNames: List<String>,
    val hdmiAudioSinkCount: Int,
    val hdmiAudioSinkNames: List<String>,
) {
    val hasExternalDisplay: Boolean get() = presentationDisplayCount > 0
    val hasHdmiAudioSink: Boolean get() = hdmiAudioSinkCount > 0
}

object HorusHdmiProbe {
    fun inspect(context: Context): HdmiHardwareStatus {
        val dm = runCatching { context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager }.getOrNull()
        val displays = runCatching {
            dm?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.toList().orEmpty()
        }.getOrDefault(emptyList())

        val am = runCatching { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
        val outputs = runCatching {
            am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.toList().orEmpty()
        }.getOrDefault(emptyList())

        val hdmiSinks = outputs.filter { dev ->
            dev.type == AudioDeviceInfo.TYPE_HDMI ||
                dev.type == AudioDeviceInfo.TYPE_HDMI_ARC ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_HDMI_EARC)
        }
        return HdmiHardwareStatus(
            presentationDisplayCount = displays.size,
            presentationDisplayNames = displays.map { it.name?.toString().orEmpty().ifBlank { "External Display" } },
            hdmiAudioSinkCount = hdmiSinks.size,
            hdmiAudioSinkNames = hdmiSinks.map { it.productName?.toString().orEmpty().ifBlank { "HDMI Audio" } },
        )
    }
}
