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

    private data class BoostSyncKey(
        val enabled: Boolean,
        val boostIndex: Int,
        val extremeOptIn: Boolean,
    )

    init {
        viewModelScope.launch {
            controller.state
                .map {
                    BoostSyncKey(
                        enabled = it.volumeBoostEnabled,
                        boostIndex = it.boostIndex,
                        extremeOptIn = it.extremeBoostUnlocked || it.policyTier == com.horus.audiocompanion.audio.boost.BoostPolicyTier.LAB,
                    )
                }
                .distinctUntilChanged()
                .collect { key ->
                    sessionBrain.syncExtremeBoostIndex(
                        enabled = key.enabled,
                        boostIndex = key.boostIndex,
                        extremeOptIn = key.extremeOptIn,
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

    // R12-Fix1: Single unified update path via controller.state StateFlow collector (eliminates double Binder IPC per tick)
    fun setVolumeBoostEnabled(enabled: Boolean) {
        controller.setVolumeBoostEnabled(enabled)
    }

    fun setVolumeBoostPercent(boostIndex: Int) {
        setBoostIndex(boostIndex)
    }

    fun setBoostIndex(boostIndex: Int) {
        controller.setBoostIndex(boostIndex)
        val cur = controller.state.value
        val optIn = cur.extremeBoostUnlocked || cur.policyTier == com.horus.audiocompanion.audio.boost.BoostPolicyTier.LAB
        sessionBrain.syncExtremeBoostIndex(
            enabled = cur.volumeBoostEnabled,
            boostIndex = cur.boostIndex,
            extremeOptIn = optIn,
        )
    }

    fun setPreferredSessionZeroBackend(mode: com.horus.audiocompanion.audio.boost.SessionZeroBackendMode) {
        com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.preferredBackendMode = mode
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
    fun setExperimentalDynamicsLimiterEnabled(enabled: Boolean) =
        sessionBrain.setExperimentalDynamicsLimiterEnabled(enabled)
    fun buildOemAudioDiagnosticsReport(): String = sessionBrain.buildOemAudioDiagnosticsReport()
    fun setEnhancedSessionTrackingEnabled(enabled: Boolean) =
        sessionBrain.setEnhancedSessionTrackingEnabled(enabled)
    fun reconcileEnhancedSessionsOnce() = sessionBrain.reconcileEnhancedSessionsOnce(force = true)

    fun inspectAudioPath(): com.horus.audiocompanion.audio.inspector.AudioPathInspectionReport =
        sessionBrain.inspectAudioPath(uiReportsBoostActive = controller.state.value.volumeBoostEnabled)
}
