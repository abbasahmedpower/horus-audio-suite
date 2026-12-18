package com.horus.audiocompanion.viewmodel

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horus.audiocompanion.audio.anc.DualMicCaptureSessionSnapshot
import com.horus.audiocompanion.audio.anc.DualMicrophoneAcquisition
import com.horus.audiocompanion.audio.anc.HorusLatencyLabMeasurer
import com.horus.audiocompanion.audio.anc.LatencyLabRecord
import com.horus.audiocompanion.audio.guards.GuardId
import com.horus.audiocompanion.audio.guards.GuardStatus
import com.horus.audiocompanion.audio.guards.HorusGuardsRegistry
import com.horus.audiocompanion.bluetooth.ActiveBluetoothCodecSnapshot
import com.horus.audiocompanion.bluetooth.BatteryFreshnessStatus
import com.horus.audiocompanion.bluetooth.BleDeviceTelemetry
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.bluetooth.BluetoothAutoDetectMonitor
import com.horus.audiocompanion.bluetooth.BluetoothCodecInspector
import com.horus.audiocompanion.bluetooth.EarbudsCatalogEntry
import com.horus.audiocompanion.bluetooth.PerDeviceAudioProfile
import com.horus.audiocompanion.bluetooth.TelemetrySource
import dagger.hilt.android.qualifiers.ApplicationContext
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.audiocompanion.data.AuthoritativeDeviceRepository
import com.horus.audiocompanion.data.HorusPreferencesRepository
import com.horus.audiocompanion.data.HorusSettingsSnapshot
import com.horus.audiocompanion.media.video.HorusVideoPlayerMode
import com.horus.audiocompanion.touch.HorusTouchGuardController
import com.horus.audiocompanion.touch.TouchGuardUiState
import com.horus.audiocompanion.ui.theme.AppLanguage
import com.horus.audiocompanion.ui.theme.ThemeMode
import com.horus.audiocompanion.engine.BatteryEtaEstimate
import com.horus.audiocompanion.engine.BatteryPredictor
import com.horus.audiocompanion.engine.ConnectionRiskPrediction
import com.horus.audiocompanion.engine.FuzzyConnectionPredictor
import com.horus.audiocompanion.engine.RssiSample
import com.horus.audiocompanion.engine.RssiTrendAnalysis
import com.horus.audiocompanion.engine.TrendPredictor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@Immutable
data class HorusDashboardUiState(
    val selectedTab: Int = 0,
    val selectedAddress: String? = null,
    val selectedDevice: BleDeviceTelemetry? = null,
    val allDevices: List<BleDeviceTelemetry> = emptyList(),
    val isScanning: Boolean = false,
    val scanError: String? = null,
    val backgroundMonitoringActive: Boolean = false,
    val optInCrashReporting: Boolean = false,
    val leftEta: BatteryEtaEstimate = BatteryEtaEstimate("Not Available", "NONE"),
    val rightEta: BatteryEtaEstimate = BatteryEtaEstimate("Not Available", "NONE"),
    val rssiTrend: RssiTrendAnalysis = TrendPredictor.analyzeRssiTrend(emptyList()),
    val connectionRisk: ConnectionRiskPrediction = ConnectionRiskPrediction(null, "INSUFFICIENT_DATA", ""),
    val signalHistory: FloatArray = floatArrayOf(),
)

@HiltViewModel
class HorusViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val savedStateHandle: SavedStateHandle,
    private val scanner: BleScannerManager,
    private val prefs: HorusPreferencesRepository,
    private val authoritativeRepo: AuthoritativeDeviceRepository,
    val guardsRegistry: HorusGuardsRegistry,
    val touchGuardController: HorusTouchGuardController,
) : ViewModel() {
    private val codecInspector = BluetoothCodecInspector(appContext)
    private val autoDetectMonitor = BluetoothAutoDetectMonitor(
        context = appContext,
        authoritativeRepo = authoritativeRepo,
        scanner = scanner,
        onRefreshCodec = { refreshActiveCodec() },
    )
    private val latencyLabMeasurer = HorusLatencyLabMeasurer(appContext)
    private val dualMicAcquisition = DualMicrophoneAcquisition(appContext)

    private val _dualMicSnapshot = MutableStateFlow<DualMicCaptureSessionSnapshot?>(null)
    val dualMicSnapshot: StateFlow<DualMicCaptureSessionSnapshot?> = _dualMicSnapshot

    private val _ancLabBusy = MutableStateFlow(false)
    val ancLabBusy: StateFlow<Boolean> = _ancLabBusy

    val latencyLabRecords: StateFlow<Map<String, LatencyLabRecord>> = prefs.latencyLabRecords.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyMap(),
    )
    private val _activeCodec = MutableStateFlow(
        ActiveBluetoothCodecSnapshot(
            activeCodecName = null,
            sampleRateHz = null,
            bitsPerSample = null,
            channelMode = null,
            selectableCodecs = emptyList(),
            source = TelemetrySource.UNKNOWN,
            activeAudioRouteName = null,
            limitationNote = "Tap Refresh to inspect active Android A2DP codec.",
        ),
    )
    val activeCodec: StateFlow<ActiveBluetoothCodecSnapshot> = _activeCodec
    val perDeviceProfiles: StateFlow<Map<String, PerDeviceAudioProfile>> = prefs.perDeviceProfiles.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyMap(),
    )

    val authoritativeSnapshot: StateFlow<AuthoritativeBatterySnapshot> = authoritativeRepo.snapshot
    val guardStatuses: StateFlow<List<GuardStatus>> = guardsRegistry.allStatuses.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = guardsRegistry.snapshot(),
    )
    val settingsSnapshot: StateFlow<HorusSettingsSnapshot> = prefs.settingsSnapshot.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HorusSettingsSnapshot(),
    )
    val videoPlayerMode: StateFlow<HorusVideoPlayerMode> = prefs.videoPlayerMode.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HorusVideoPlayerMode.INTERNAL,
    )

    fun setVideoPlayerMode(mode: HorusVideoPlayerMode) {
        viewModelScope.launch { prefs.setVideoPlayerMode(mode) }
    }
    val touchGuardTelemetry: StateFlow<TouchGuardUiState> = touchGuardController.state

    fun setTouchGuardEnabled(enabled: Boolean) {
        touchGuardController.setGuardEnabled(enabled)
    }

    fun setTouchGuardLockMedia(locked: Boolean) {
        touchGuardController.setLockMediaButtons(locked)
    }

    fun setTouchGuardDebounceMs(ms: Long) {
        touchGuardController.setDebounceWindowMs(ms)
    }

    fun resetTouchGuardCounters() {
        touchGuardController.resetCounters()
    }

    fun manualRefresh(hasPermissions: Boolean) {
        if (!hasPermissions) {
            authoritativeRepo.updateSnapshot { it.copy(lastError = "Bluetooth permission required") }
            return
        }
        autoDetectMonitor.inspectConnectedAudioRoutes(reason = "MANUAL_REFRESH")
        scanner.startScan(timeoutMs = 8_000L)
        refreshActiveCodec()
    }

    fun selectManualCatalogModel(entry: EarbudsCatalogEntry?) {
        authoritativeRepo.updateSnapshot { snap ->
            if (entry == null) {
                snap.copy(manualCatalogOverrideModelId = null)
            } else {
                snap.copy(
                    manualCatalogOverrideModelId = entry.modelId,
                    deviceName = entry.displayName,
                    modelNumber = entry.modelId,
                    fastPairModelIdHex = entry.fastPairModelId ?: snap.fastPairModelIdHex,
                )
            }
        }
        if (entry == null) {
            autoDetectMonitor.inspectConnectedAudioRoutes(reason = "AUTO_DETECT_RESET")
        }
    }

    fun refreshActiveCodec() {
        codecInspector.inspectAsync { snapshot ->
            _activeCodec.value = snapshot
        }
    }

    fun savePerDeviceProfile(profile: PerDeviceAudioProfile) {
        viewModelScope.launch { prefs.savePerDeviceProfile(profile) }
    }

    fun runLatencyLabMeasurement() {
        if (_ancLabBusy.value) return
        _ancLabBusy.value = true
        viewModelScope.launch {
            try {
                val rec = withContext(Dispatchers.IO) { latencyLabMeasurer.measureActiveRouteLoopback() }
                prefs.saveLatencyLabRecord(rec)
            } finally {
                _ancLabBusy.value = false
            }
        }
    }

    fun runDualMicProbe() {
        if (_ancLabBusy.value) return
        _ancLabBusy.value = true
        viewModelScope.launch {
            try {
                _dualMicSnapshot.value = withContext(Dispatchers.IO) { dualMicAcquisition.probeSimultaneousCapture() }
            } finally {
                _ancLabBusy.value = false
            }
        }
    }
    companion object {
        private const val KEY_TAB = "selected_tab"
        private const val KEY_ADDR = "selected_address"
        private const val KEY_BG_MON = "background_monitoring"
    }

    private val _selectedTab = savedStateHandle.getStateFlow(KEY_TAB, 0)
    private val _selectedAddress = savedStateHandle.getStateFlow<String?>(KEY_ADDR, null)
    private val _bgMonitoring = savedStateHandle.getStateFlow(KEY_BG_MON, false)
    private val _rssiHistory = MutableStateFlow<List<RssiSample>>(emptyList())

    private val leftPredictor = BatteryPredictor()
    private val rightPredictor = BatteryPredictor()

    val uiState: StateFlow<HorusDashboardUiState> = combine(
        _selectedTab,
        _selectedAddress,
        _bgMonitoring,
        scanner.devices,
        scanner.isScanning,
        scanner.scanError,
        prefs.optInCrashReporting,
        _rssiHistory,
    ) { arr ->
        val tab = arr[0] as Int
        val addr = arr[1] as String?
        val bgMon = arr[2] as Boolean
        @Suppress("UNCHECKED_CAST")
        val devs = arr[3] as Map<String, BleDeviceTelemetry>
        val scanning = arr[4] as Boolean
        val scanErr = arr[5] as String?
        val crashOptIn = arr[6] as Boolean
        @Suppress("UNCHECKED_CAST")
        val rssiHist = arr[7] as List<RssiSample>

        val selectedDev = addr?.let { devs[it] }
        val nowElapsed = SystemClock.elapsedRealtime()
        val trend = TrendPredictor.analyzeRssiTrend(rssiHist)
        val risk = FuzzyConnectionPredictor.evaluate(trend)
        val normalized = rssiHist.map { ((it.rssiDbm + 100).coerceIn(0, 60) / 60f) * 100f }.toFloatArray()

        HorusDashboardUiState(
            selectedTab = tab,
            selectedAddress = addr,
            selectedDevice = selectedDev,
            allDevices = devs.values.toList(),
            isScanning = scanning,
            scanError = scanErr,
            backgroundMonitoringActive = bgMon,
            optInCrashReporting = crashOptIn,
            leftEta = leftPredictor.estimate(nowElapsed),
            rightEta = rightPredictor.estimate(nowElapsed),
            rssiTrend = trend,
            connectionRisk = risk,
            signalHistory = normalized,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HorusDashboardUiState())

    init {
        autoDetectMonitor.start()
        viewModelScope.launch {
            while (true) {
                delay(5_000L)
                scanner.refreshFreshness(SystemClock.elapsedRealtime())
            }
        }
        viewModelScope.launch {
            scanner.devices.collect { devs ->
                val addr = _selectedAddress.value ?: return@collect
                val dev = devs[addr] ?: return@collect
                val hist = _rssiHistory.value.toMutableList()
                if (hist.lastOrNull()?.timestampMs != dev.lastRssiUpdateElapsedMs) {
                    hist.add(RssiSample(dev.lastRssiUpdateElapsedMs, dev.bleRssiDbm))
                    if (hist.size > 40) hist.removeAt(0)
                    _rssiHistory.value = hist
                }
                val isStale = dev.batteryStatus == BatteryFreshnessStatus.STALE
                val batTs = dev.lastBatteryUpdateElapsedMs ?: dev.lastRssiUpdateElapsedMs
                leftPredictor.observe(dev.fastPair?.left?.levelPercent, dev.fastPair?.left?.charging ?: false, batTs, isStale)
                rightPredictor.observe(dev.fastPair?.right?.levelPercent, dev.fastPair?.right?.charging ?: false, batTs, isStale)
            }
        }
    }

    fun selectTab(index: Int) {
        savedStateHandle[KEY_TAB] = index
    }

    fun selectDevice(address: String) {
        savedStateHandle[KEY_ADDR] = address
        _rssiHistory.value = emptyList()
        viewModelScope.launch { prefs.setSelectedDeviceAddress(address) }
    }

    fun setBackgroundMonitoring(enabled: Boolean) {
        savedStateHandle[KEY_BG_MON] = enabled
    }

    fun setOptInCrashReporting(enabled: Boolean) {
        viewModelScope.launch { prefs.setOptInCrashReporting(enabled) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { prefs.setThemeMode(mode) }
    }

    fun setAppLanguage(language: AppLanguage) {
        viewModelScope.launch { prefs.setAppLanguage(language) }
    }

    fun setBoostLimits(maxBoostLimitDb: Float, warningThresholdDb: Float) {
        viewModelScope.launch { prefs.setBoostLimits(maxBoostLimitDb, warningThresholdDb) }
    }

    fun setGuardEnabled(guardId: GuardId, enabled: Boolean) {
        viewModelScope.launch { prefs.setGuardEnabled(guardId, enabled) }
    }

    fun applyRestoredSettings(snapshot: HorusSettingsSnapshot) {
        viewModelScope.launch { prefs.applyRestoredSettings(snapshot) }
    }

    fun incrementSessionLaunchCount() {
        viewModelScope.launch { prefs.incrementSessionLaunchCount() }
    }

    fun dismissRatingPrompt() {
        viewModelScope.launch { prefs.dismissRatingPrompt() }
    }

    fun onLifecycleStart(hasScanPerm: Boolean) {
        if (hasScanPerm) {
            scanner.startScan()
            refreshActiveCodec()
        }
    }

    fun onLifecycleStop() {
        scanner.stopScan()
    }

    fun toggleScan() {
        if (scanner.isScanning.value) scanner.stopScan() else scanner.startScan()
    }

    override fun onCleared() {
        autoDetectMonitor.stop()
        super.onCleared()
    }
}
