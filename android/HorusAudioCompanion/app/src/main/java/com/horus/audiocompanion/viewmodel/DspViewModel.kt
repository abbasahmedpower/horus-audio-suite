package com.horus.audiocompanion.viewmodel

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horus.audiocompanion.audio.*
import com.horus.audiocompanion.bluetooth.BleDeviceTelemetry
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@Immutable
data class DspUiState(
    val selectedPreset: HorusDspPreset = HorusDspPreset.OPEN_FIT_BALANCED,
    val bandsDb: FloatArray = HorusDspPreset.OPEN_FIT_BALANCED.bandsDb.copyOf(),
    val digitalGainDb: Float = HorusDspPreset.OPEN_FIT_BALANCED.defaultBoostDb,
    val adaptiveRules: Boolean = false,
    val selectionMode: DspSelectionMode = DspSelectionMode.SOFTWARE_PCM,
    val appliedConfig: DspAppliedConfig = DspAppliedConfig(
        presetName = HorusDspPreset.OPEN_FIT_BALANCED.displayName,
        adaptiveRulesEnabled = false,
        digitalGainDb = HorusDspPreset.OPEN_FIT_BALANCED.defaultBoostDb,
        summedEqPeakDb = 0f,
        effectivePreampDb = -2.5f,
        appliedInputGainDb = -0.5f,
        headroomMarginDb = 1.0f,
        limiterThresholdDb = -1.0f,
        limiterActive = true,
        eqActive = true,
        backendType = DspBackendType.SOFTWARE_PCM_CHAIN,
        engineBackendLabel = "Software PCM",
    ),
    val metering: PcmMeteringSnapshot = PcmMeteringSnapshot(),
    val showHighGainWarning: Boolean = false,
)

@HiltViewModel
class DspViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val pcmPlayer: HorusPcmPlayer,
    private val dspEngine: HorusDspEngine,
    private val transparencyMonitor: TransparencyMonitorEngine,
) : ViewModel() {
    val transparencyState: StateFlow<TransparencyUiState> = transparencyMonitor.state

    fun startTransparency() {
        transparencyMonitor.start(userConsented = true)
    }

    fun stopTransparency(reason: String = "Normal mode selected — Transparency Monitor stopped") {
        transparencyMonitor.stop(reason)
    }

    fun refreshTransparencyPermission() {
        transparencyMonitor.refreshPermission()
    }
    companion object {
        private const val KEY_PRESET = "dsp_preset"
        private const val KEY_GAIN = "dsp_gain"
        private const val KEY_ADAPTIVE = "dsp_adaptive"
        private const val KEY_MODE = "dsp_mode"
        private const val KEY_BANDS = "dsp_bands"
    }

    private val _preset = savedStateHandle.getStateFlow(KEY_PRESET, HorusDspPreset.OPEN_FIT_BALANCED.name)
    private val _gain = savedStateHandle.getStateFlow(KEY_GAIN, HorusDspPreset.OPEN_FIT_BALANCED.defaultBoostDb)
    private val _adaptive = savedStateHandle.getStateFlow(KEY_ADAPTIVE, false)
    private val _mode = savedStateHandle.getStateFlow(KEY_MODE, DspSelectionMode.SOFTWARE_PCM.name)
    private val _bands = savedStateHandle.getStateFlow(KEY_BANDS, HorusDspPreset.OPEN_FIT_BALANCED.bandsDb.copyOf())
    private val _showWarning = MutableStateFlow(false)

    val uiState: StateFlow<DspUiState> = combine(
        _preset,
        _bands,
        _gain,
        _adaptive,
        _mode,
        pcmPlayer.metering,
        _showWarning,
    ) { arr ->
        val preset = HorusDspPreset.valueOf(arr[0] as String)
        val bands = arr[1] as FloatArray
        val gain = arr[2] as Float
        val adaptive = arr[3] as Boolean
        val mode = DspSelectionMode.valueOf(arr[4] as String)
        val metering = arr[5] as PcmMeteringSnapshot
        val warn = arr[6] as Boolean

        val effectiveBands = if (adaptive) {
            HorusDspMath.computeRuleBasedAdaptiveBands(bands, AudioContentType.MUSIC, 0.5f)
        } else {
            bands
        }
        val (summedPeak, preamp) = HorusDspMath.computeSafePreampDb(effectiveBands, gain)
        val cfg = DspAppliedConfig(
            presetName = preset.displayName,
            adaptiveRulesEnabled = adaptive,
            digitalGainDb = gain,
            summedEqPeakDb = summedPeak,
            effectivePreampDb = preamp,
            appliedInputGainDb = if (mode == DspSelectionMode.BYPASS) 0.0f else preamp + gain,
            headroomMarginDb = 1.0f,
            limiterThresholdDb = if (mode == DspSelectionMode.BYPASS) null else -1.0f,
            limiterActive = mode != DspSelectionMode.BYPASS,
            eqActive = mode != DspSelectionMode.BYPASS,
            backendType = when (mode) {
                DspSelectionMode.SOFTWARE_PCM -> DspBackendType.SOFTWARE_PCM_CHAIN
                DspSelectionMode.PLATFORM_DYNAMICS -> DspBackendType.PLATFORM_DYNAMICS
                DspSelectionMode.BYPASS -> DspBackendType.UNAVAILABLE
            },
            engineBackendLabel = "${mode.name} (Session ${metering.audioSessionId})",
        )

        DspUiState(
            selectedPreset = preset,
            bandsDb = effectiveBands,
            digitalGainDb = gain,
            adaptiveRules = adaptive,
            selectionMode = mode,
            appliedConfig = cfg,
            metering = metering,
            showHighGainWarning = warn,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DspUiState())

    private fun pushToAudioEngine() {
        val st = uiState.value
        val (_, preamp) = HorusDspMath.computeSafePreampDb(st.bandsDb, st.digitalGainDb)
        pcmPlayer.selectionMode = st.selectionMode
        pcmPlayer.updateParameters(st.bandsDb, preamp, st.digitalGainDb)
        if (st.selectionMode != DspSelectionMode.PLATFORM_DYNAMICS) {
            dspEngine.release()
        } else if (st.metering.audioSessionId > 0) {
            dspEngine.setAudioSessionId(st.metering.audioSessionId)
            dspEngine.applyConfig(st.selectedPreset, st.digitalGainDb, st.adaptiveRules)
        }
    }

    fun selectPreset(preset: HorusDspPreset) {
        savedStateHandle[KEY_PRESET] = preset.name
        savedStateHandle[KEY_BANDS] = preset.bandsDb.copyOf()
        savedStateHandle[KEY_GAIN] = preset.defaultBoostDb
        pushToAudioEngine()
    }

    fun updateBand(index: Int, gainDb: Float) {
        val next = _bands.value.copyOf()
        if (index in next.indices) {
            next[index] = gainDb.coerceIn(-12f, 12f)
            savedStateHandle[KEY_BANDS] = next
            pushToAudioEngine()
        }
    }

    /** Binds an active Media3 video/IPTV player audioSessionId to the HORUS DSP engine. */
    fun bindActivePlayerSession(audioSessionId: Int) {
        if (audioSessionId > 0) {
            dspEngine.setAudioSessionId(audioSessionId)
        }
    }

    /** Instant flat reset of all 10 EQ bands to 0.0 dB. */
    fun resetEqToZero() {
        savedStateHandle[KEY_BANDS] = FloatArray(HorusDspMath.BAND_FREQUENCIES_HZ.size) { 0.0f }
        pushToAudioEngine()
    }

    fun setDigitalGain(gainDb: Float) {
        savedStateHandle[KEY_GAIN] = HorusDspMath.clampDigitalGainDb(gainDb)
        pushToAudioEngine()
    }

    fun setAdaptiveRules(enabled: Boolean) {
        savedStateHandle[KEY_ADAPTIVE] = enabled
        pushToAudioEngine()
    }

    fun setSelectionMode(mode: DspSelectionMode) {
        savedStateHandle[KEY_MODE] = mode.name
        pushToAudioEngine()
    }

    fun onPlayStopClicked() {
        if (pcmPlayer.metering.value.isPlaying) {
            pcmPlayer.stop()
            dspEngine.release()
        } else if (uiState.value.digitalGainDb > 6.0f) {
            _showWarning.value = true
        } else {
            startPlaybackNow()
        }
    }

    fun confirmHighGainAndPlay() {
        _showWarning.value = false
        startPlaybackNow()
    }

    fun dismissWarning() {
        _showWarning.value = false
    }

    private fun startPlaybackNow() {
        pushToAudioEngine()
        pcmPlayer.startTestTone(440.0)
    }

    fun buildBenchmarkJson(selectedDevice: BleDeviceTelemetry?): String {
        val report = PhoneBenchmarkReport.fromDevice(
            dspConfig = uiState.value.appliedConfig,
            avSyncMedianMs = null,
            avSyncP95Ms = null,
            leftBattery = selectedDevice?.fastPair?.left?.levelPercent,
            rightBattery = selectedDevice?.fastPair?.right?.levelPercent,
            bleRssi = selectedDevice?.bleRssiDbm,
        )
        return report.toJson()
    }

    override fun onCleared() {
        pcmPlayer.stop()
        dspEngine.release()
        transparencyMonitor.stop("DspViewModel cleared")
        super.onCleared()
    }
}
