package com.horus.audiocompanion.viewmodel

import androidx.lifecycle.ViewModel
import com.horus.audiocompanion.audio.HorusSessionBrain
import com.horus.audiocompanion.audio.MaxBoostController
import com.horus.audiocompanion.audio.MaxBoostUiState
import com.horus.audiocompanion.audio.SessionBrainUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class MaxBoostViewModel @Inject constructor(
    private val controller: MaxBoostController,
    private val sessionBrain: HorusSessionBrain,
) : ViewModel() {
    val state: StateFlow<MaxBoostUiState> = controller.state
    val sessionBrainState: StateFlow<SessionBrainUiState> = sessionBrain.state

    fun refreshSystemState() = controller.refreshSystemState()
    fun setVolumeBoostEnabled(enabled: Boolean) {
        controller.setVolumeBoostEnabled(enabled)
        sessionBrain.applyGainToTier2Sessions(controller.state.value.appliedGainDb)
    }

    fun setVolumeBoostPercent(percent: Int) {
        controller.setVolumeBoostPercent(percent)
        sessionBrain.applyGainToTier2Sessions(controller.state.value.appliedGainDb)
    }

    fun probeTier3GlobalSessionZero() = sessionBrain.probeTier3GlobalSessionZero()
    fun setSystemSoundPercent(percent: Int) = controller.setSystemSoundPercent(percent)
    fun setOverlayEnabled(enabled: Boolean) = controller.setOverlayEnabled(enabled)
}
