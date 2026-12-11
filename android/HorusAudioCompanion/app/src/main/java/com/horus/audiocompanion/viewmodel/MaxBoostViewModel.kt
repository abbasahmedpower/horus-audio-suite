package com.horus.audiocompanion.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horus.audiocompanion.audio.HorusSessionBrain
import com.horus.audiocompanion.audio.MaxBoostController
import com.horus.audiocompanion.audio.MaxBoostUiState
import com.horus.audiocompanion.audio.SessionBrainUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MaxBoostViewModel @Inject constructor(
    private val controller: MaxBoostController,
    private val sessionBrain: HorusSessionBrain,
) : ViewModel() {
    val state: StateFlow<MaxBoostUiState> = controller.state
    val sessionBrainState: StateFlow<SessionBrainUiState> = sessionBrain.state

    init {
        val initial = controller.state.value
        sessionBrain.syncBoostParameters(
            enabled = initial.volumeBoostEnabled,
            percent = initial.volumeBoostPercent,
        )
    }

    fun refreshSystemState() = controller.refreshSystemState()
    fun setVolumeBoostEnabled(enabled: Boolean) {
        controller.setVolumeBoostEnabled(enabled)
        val cur = controller.state.value
        sessionBrain.syncBoostParameters(cur.volumeBoostEnabled, cur.volumeBoostPercent)
    }

    fun setVolumeBoostPercent(percent: Int) {
        controller.setVolumeBoostPercent(percent)
        val cur = controller.state.value
        sessionBrain.syncBoostParameters(cur.volumeBoostEnabled, cur.volumeBoostPercent)
    }

    fun runPerDeviceTruthProbe() {
        viewModelScope.launch {
            sessionBrain.runPerDeviceTruthProbe()
        }
    }

    fun acceptCalibrationConsent() = sessionBrain.acceptCalibrationConsent()
    fun declineCalibrationConsent() = sessionBrain.declineCalibrationConsent()
    fun ensureRouteCalibrated(reason: String = "ui") = sessionBrain.ensureRouteCalibrated(debounceMs = 0L, reason = reason)
    fun runSessionZeroStackingProbe() {
        viewModelScope.launch {
            sessionBrain.runSessionZeroStackingProbe()
        }
    }

    fun probeTier3GlobalSessionZero() = sessionBrain.probeTier3GlobalSessionZero()
    fun setTier3GlobalMixOptIn(enabled: Boolean) = sessionBrain.setTier3GlobalMixOptIn(enabled)
    fun setShizukuDiscoveryOptIn(enabled: Boolean) = sessionBrain.setShizukuDiscoveryOptIn(enabled)
    fun pollShizukuSessionsOnce() = sessionBrain.pollShizukuSessionsOnce()
    fun setExperimentalCaptureOptIn(enabled: Boolean) = sessionBrain.setExperimentalCaptureOptIn(enabled)
    fun setSystemSoundPercent(percent: Int) = controller.setSystemSoundPercent(percent)
    fun setOverlayEnabled(enabled: Boolean) = controller.setOverlayEnabled(enabled)
}
