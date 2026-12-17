package com.horus.audiocompanion.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horus.audiocompanion.audio.HorusSessionBrain
import com.horus.audiocompanion.audio.MaxBoostController
import com.horus.audiocompanion.audio.MaxBoostUiState
import com.horus.audiocompanion.audio.SessionBrainUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
        viewModelScope.launch {
            controller.state
                .map { Triple(it.volumeBoostEnabled, it.volumeBoostPercent, it.policyTier) }
                .distinctUntilChanged()
                .collect { (enabled, percent, tier) ->
                    sessionBrain.syncBoostParameters(
                        enabled = enabled,
                        percent = percent,
                        tier = tier,
                    )
                }
        }
        viewModelScope.launch {
            controller.state
                .map { it.horusPlayerActive }
                .distinctUntilChanged()
                .collect { active ->
                    sessionBrain.setHorusOwnPlaybackActive(active)
                }
        }
    }

    fun refreshSystemState() = controller.refreshSystemState()
    fun setVolumeBoostEnabled(enabled: Boolean) {
        controller.setVolumeBoostEnabled(enabled)
        val cur = controller.state.value
        sessionBrain.syncBoostParameters(cur.volumeBoostEnabled, cur.volumeBoostPercent, cur.policyTier)
    }

    fun setVolumeBoostPercent(percent: Int) {
        controller.setVolumeBoostPercent(percent)
        val cur = controller.state.value
        sessionBrain.syncBoostParameters(cur.volumeBoostEnabled, cur.volumeBoostPercent, cur.policyTier)
    }

    fun setHorusOwnPlaybackActive(active: Boolean) = sessionBrain.setHorusOwnPlaybackActive(active)

    fun setNightModeEnabled(enabled: Boolean) = sessionBrain.setNightModeEnabled(enabled)
    fun setSystemMuted(muted: Boolean) = sessionBrain.setSystemMuted(muted)
    fun setBassStrength(strength: Int) = sessionBrain.setBassStrength(strength)
    fun setPreampDb(preampDb: Float) = sessionBrain.setPreampDb(preampDb)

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
    fun setExtremeBoostUnlocked(unlocked: Boolean) = controller.setExtremeBoostUnlocked(unlocked)
    fun setPolicyTier(tier: com.horus.audiocompanion.audio.boost.BoostPolicyTier) = controller.setPolicyTier(tier)
}
