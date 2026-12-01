package com.horus.audiocompanion.multipoint

import android.content.Context
import android.media.AudioManager

/**
 * Observes call/communication state strictly via public AudioManager.mode API.
 * Never captures or intercepts cellular call audio.
 */
class CallStateObserver(context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun isCallOrRingtoneActive(): Boolean {
        return audioManager.mode in listOf(
            AudioManager.MODE_RINGTONE,
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_IN_COMMUNICATION,
        )
    }

    fun modeLabel(): String = when (audioManager.mode) {
        AudioManager.MODE_RINGTONE -> "Incoming Ringtone"
        AudioManager.MODE_IN_CALL -> "Active Call (HFP/System)"
        AudioManager.MODE_IN_COMMUNICATION -> "VoIP / Communication"
        else -> "Idle / Media"
    }
}
