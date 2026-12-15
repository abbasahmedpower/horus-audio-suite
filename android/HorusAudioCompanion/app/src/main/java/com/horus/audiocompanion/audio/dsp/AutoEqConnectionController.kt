package com.horus.audiocompanion.audio.dsp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AutoEqUiState(
    val activeProfile: AutoEqProfile? = null,
    val importedProfiles: List<AutoEqProfile> = emptyList(),
    val connectedDeviceName: String? = null,
    val statusMessage: String? = null,
)

/**
 * Connects Bluetooth headset connect/disconnect events to AutoEQ profile application
 * and resets to flat 0 dB on disconnect (R-10 safety).
 */
class AutoEqConnectionController(
    private val catalogProfiles: List<AutoEqProfile> = emptyList(),
    private val onApplyEq: (preampDb: Float, bands10Db: FloatArray) -> Unit,
    private val onResetFlat: () -> Unit,
) {
    private val _state = MutableStateFlow(AutoEqUiState())
    val state: StateFlow<AutoEqUiState> = _state.asStateFlow()

    fun registerImportedProfile(profile: AutoEqProfile, applyImmediately: Boolean = true) {
        val updated = (_state.value.importedProfiles.filterNot { it.id == profile.id }) + profile
        _state.value = _state.value.copy(
            importedProfiles = updated,
            statusMessage = "Imported ${profile.displayName} (Preamp ${"%.1f".format(profile.preampDb)} dB)",
        )
        if (applyImmediately) {
            onApplyEq(profile.preampDb, profile.bands10Db)
            _state.value = _state.value.copy(activeProfile = profile)
        }
    }

    fun onHeadsetConnectionChanged(connected: Boolean, deviceName: String?) {
        if (!connected) {
            if (_state.value.activeProfile != null || _state.value.connectedDeviceName != null) {
                onResetFlat()
                _state.value = _state.value.copy(
                    activeProfile = null,
                    connectedDeviceName = null,
                    statusMessage = "Bluetooth disconnected — AutoEQ reset to flat 0 dB",
                )
            }
            return
        }
        val allProfiles = _state.value.importedProfiles + catalogProfiles
        val match = AutoEqCatalogResolver.findMatch(deviceName, allProfiles)
        if (match != null) {
            onApplyEq(match.preampDb, match.bands10Db)
            _state.value = _state.value.copy(
                activeProfile = match,
                connectedDeviceName = deviceName,
                statusMessage = "AutoEQ applied: ${match.displayName}",
            )
        } else {
            _state.value = _state.value.copy(
                connectedDeviceName = deviceName,
            )
        }
    }
}
