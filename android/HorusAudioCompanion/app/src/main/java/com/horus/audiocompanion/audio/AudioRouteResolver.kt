package com.horus.audiocompanion.audio

import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Single source of truth for classifying the active Android output audio route label
 * and external-output device types (shared by HorusSessionBrain and MaxBoostController).
 */
object AudioRouteResolver {
    private val OUTPUT_PRIORITY = intArrayOf(
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
    )

    fun isExternalOutputType(type: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        -> true
        else -> false
    }

    fun detectActiveOutputRouteLabel(audioManager: AudioManager): String {
        val devices = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: return "Phone Speaker"
        for (type in OUTPUT_PRIORITY) {
            val match = devices.firstOrNull { it.type == type }
            if (match != null) {
                val product = match.productName?.toString()?.trim()
                val kind = when (type) {
                    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "LE Audio"
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
                    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headset"
                    AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Audio"
                    else -> "External Output"
                }
                return if (!product.isNullOrBlank()) "$product ($kind)" else kind
            }
        }
        return "Phone Speaker"
    }
}
