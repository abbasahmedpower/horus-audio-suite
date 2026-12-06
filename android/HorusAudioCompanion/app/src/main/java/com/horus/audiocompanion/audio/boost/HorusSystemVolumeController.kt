package com.horus.audiocompanion.audio.boost

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import com.horus.audiocompanion.audio.MaxBoostMath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SystemVolumeUiState(
    val streamStep: Int = 0,
    val minStep: Int = 0,
    val maxStep: Int = 15,
    val percent: Int = 0,
    val isVolumeFixed: Boolean = false,
)

/**
 * Clean-room STREAM_MUSIC controller separated from DSP gain.
 * Debounces external volume-change broadcasts to prevent slider feedback loops.
 */
class HorusSystemVolumeController(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val _state = MutableStateFlow(SystemVolumeUiState())
    val state: StateFlow<SystemVolumeUiState> = _state.asStateFlow()

    @Volatile private var lastAppWriteMs = 0L
    private var receiverRegistered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (System.currentTimeMillis() - lastAppWriteMs < 120L) return
            refresh()
        }
    }

    init {
        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
            receiverRegistered = true
        }
        refresh()
    }

    fun refresh() {
        val fixed = audioManager.isVolumeFixed
        val minStep = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
        } else {
            0
        }
        val maxStep = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(minStep + 1)
        val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(minStep, maxStep)
        val pct = MaxBoostMath.computeSystemVolumePercent(cur, minStep, maxStep)
        _state.value = SystemVolumeUiState(cur, minStep, maxStep, pct, fixed)
    }

    fun setPercent(percent: Int) {
        val s = _state.value
        if (s.isVolumeFixed) return
        val targetStep = MaxBoostMath.percentToStreamStep(percent, s.minStep, s.maxStep)
        lastAppWriteMs = System.currentTimeMillis()
        runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0) }
        refresh()
    }

    fun release() {
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(receiver) }
            receiverRegistered = false
        }
    }
}
