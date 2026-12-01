package com.horus.audiocompanion.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.os.Build

data class AudioEnvironmentSnapshot(
    val activeBluetoothOutputName: String,
    val supportedSampleRatesHz: List<Int>,
    val mediaVolume: Int,
    val maxMediaVolume: Int,
    val equalizerEffectSupported: Boolean,
    val systemWideEqNote: String,
)

class AndroidAudioInspector(context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun inspect(): AudioEnvironmentSnapshot {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val btOut = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        val rates = btOut?.sampleRates?.toList().orEmpty()
        val eqSupported = AudioEffect.queryEffects()?.any {
            it.type == AudioEffect.EFFECT_TYPE_EQUALIZER
        } == true

        return AudioEnvironmentSnapshot(
            activeBluetoothOutputName = btOut?.productName?.toString() ?: "Not Available",
            supportedSampleRatesHz = rates,
            mediaVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC),
            maxMediaVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            equalizerEffectSupported = eqSupported,
            systemWideEqNote = "Android AudioEffect EQ is session-based; third-party apps may ignore global EQ.",
        )
    }
}
