package com.horus.audiocompanion.viewmodel

import androidx.compose.runtime.Immutable
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horus.audiocompanion.audio.*
import com.horus.audiocompanion.audio.dsp.AutoEqConnectionController
import com.horus.audiocompanion.audio.dsp.AutoEqDecision
import com.horus.audiocompanion.audio.dsp.AutoEqCatalogResolver
import com.horus.audiocompanion.audio.dsp.AutoEqUserProfileStore
import com.horus.audiocompanion.audio.dsp.ParametricEqImporter
import com.horus.audiocompanion.audio.dsp.ParametricImportResult
import com.horus.audiocompanion.bluetooth.BleDeviceTelemetry
import com.horus.audiocompanion.bluetooth.HorusConnectionState
import com.horus.audiocompanion.data.AuthoritativeDeviceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AutoEqStatus(val activeProfileName: String? = null, val message: String = "AutoEQ idle")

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
    @ApplicationContext private val appContext: Context,
    private val savedStateHandle: SavedStateHandle,
    private val pcmPlayer: HorusPcmPlayer,
    private val dspEngine: HorusDspEngine,
    private val transparencyMonitor: TransparencyMonitorEngine,
    private val authoritativeRepo: AuthoritativeDeviceRepository,
) : ViewModel() {
    private val autoEqResolver = AutoEqCatalogResolver(appContext)
    private val autoEqController = AutoEqConnectionController { autoEqResolver.matcher() }
    private val _autoEqStatus = MutableStateFlow(AutoEqStatus())
    val autoEqStatus: StateFlow<AutoEqStatus> = _autoEqStatus

    private fun applyAutoEqDecision(decision: AutoEqDecision) {
        when (decision) {
            is AutoEqDecision.NoChange -> Unit
            is AutoEqDecision.Apply -> {
                val bands = decision.bandsDb
                savedStateHandle[KEY_BANDS] = bands
                savedStateHandle[KEY_GAIN] = decision.digitalGainDb
                val (_, preamp) = HorusDspMath.computeSafePreampDb(bands, decision.digitalGainDb)
                pcmPlayer.updateParameters(bands, preamp, decision.digitalGainDb)
                val p = decision.match.profile
                _autoEqStatus.value = AutoEqStatus(
                    p.displayName,
                    "Applied ${p.profileOrigin} profile (${decision.match.evidence}, confidence ${decision.match.confidence}, preamp ${"%.1f".format(preamp)} dB)",
                )
            }
            is AutoEqDecision.Reset -> {
                val flat = FloatArray(HorusDspMath.BAND_FREQUENCIES_HZ.size) { 0.0f }
                savedStateHandle[KEY_BANDS] = flat
                savedStateHandle[KEY_GAIN] = 0.0f
                pcmPlayer.updateParameters(flat, 0.0f, 0.0f)
                _autoEqStatus.value = AutoEqStatus(null, "Reset to flat 0 dB: ${decision.reason}")
            }
            is AutoEqDecision.Rejected -> _autoEqStatus.value = AutoEqStatus(null, "Not applied: ${decision.reason}")
        }
    }

    init {
        viewModelScope.launch {
            authoritativeRepo.snapshot
                .map { Triple(it.connectionState == HorusConnectionState.CONNECTED, it.deviceName, it.fastPairModelIdHex) }
                .distinctUntilChanged()
                .collect { (connected, name, fp) ->
                    applyAutoEqDecision(autoEqController.onConnectionChanged(connected, name, fp))
                }
        }
    }

    /** Imports a standard AutoEQ ParametricEQ.txt as an `origin = "user"` profile and re-evaluates the live connection. */
    fun importParametricEq(text: String, deviceName: String, sourceLabel: String): ParametricImportResult {
        val result = ParametricEqImporter.parse(text, deviceName, sourceLabel)
        if (result is ParametricImportResult.Success) {
            AutoEqUserProfileStore(java.io.File(appContext.filesDir, "autoeq_user_profiles.json")).upsert(result.profile)
            autoEqResolver.invalidate()
            val s = authoritativeRepo.snapshot.value
            // Force a fresh evaluation (controller is idempotent per model id, so reset first).
            applyAutoEqDecision(autoEqController.onConnectionChanged(false, null, null))
            applyAutoEqDecision(
                autoEqController.onConnectionChanged(
                    s.connectionState == HorusConnectionState.CONNECTED, s.deviceName, s.fastPairModelIdHex,
                ),
            )
        }
        return result
    }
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
