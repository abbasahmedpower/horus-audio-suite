package com.horus.audiocompanion.viewmodel

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horus.audiocompanion.ai.AiEnhancementUiState
import com.horus.audiocompanion.ai.HorusAiAudioEnhancementController
import com.horus.audiocompanion.ai.HorusAiRuntimeHub
import com.horus.audiocompanion.ai.HorusAiTelemetryState
import com.horus.audiocompanion.ai.HorusAudioEnhancementMode
import com.horus.audiocompanion.audio.HorusSessionBrain
import com.horus.audiocompanion.audio.MaxBoostController
import com.horus.audiocompanion.audio.anc.DualMicCaptureSessionSnapshot
import com.horus.audiocompanion.audio.anc.DualMicrophoneAcquisition
import com.horus.audiocompanion.audio.anc.HorusLatencyLabMeasurer
import com.horus.audiocompanion.audio.anc.LatencyLabRecord
import com.horus.audiocompanion.audio.dsp.HorusExplicitAudioMode
import com.horus.audiocompanion.audio.dsp.HorusExplicitAudioModePolicy
import com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig
import com.horus.audiocompanion.audio.dsp.HorusRouteProfileManager
import com.horus.audiocompanion.audio.dsp.HorusSplAndExposureGuard
import com.horus.audiocompanion.audio.dsp.SplEstimate
import com.horus.audiocompanion.audio.inspector.AudioPathInspectionReport
import com.horus.audiocompanion.audio.inspector.HorusAudioPathInspector
import com.horus.audiocompanion.audio.inspector.OutputDeviceClass
import com.horus.audiocompanion.ui.components.HorusSplGuardUiState
import com.horus.audiocompanion.audio.guards.GuardId
import com.horus.audiocompanion.audio.guards.GuardStatus
import com.horus.audiocompanion.audio.guards.HorusGuardsRegistry
import com.horus.audiocompanion.bluetooth.ActiveBluetoothCodecSnapshot
import com.horus.audiocompanion.bluetooth.BatteryFreshnessStatus
import com.horus.audiocompanion.bluetooth.BleDeviceTelemetry
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.bluetooth.BluetoothAutoDetectMonitor
import com.horus.audiocompanion.bluetooth.BluetoothCodecHubState
import com.horus.audiocompanion.bluetooth.BluetoothCodecInspector
import com.horus.audiocompanion.bluetooth.BluetoothCodecStabilityMode
import com.horus.audiocompanion.bluetooth.EarbudsCatalogEntry
import com.horus.audiocompanion.bluetooth.HorusBluetoothCodec
import com.horus.audiocompanion.bluetooth.HorusBluetoothCodecHub
import com.horus.audiocompanion.bluetooth.PerDeviceAudioProfile
import com.horus.audiocompanion.bluetooth.StandardNonRootCodecSwitchBridge
import com.horus.audiocompanion.bluetooth.TelemetrySource
import com.horus.audiocompanion.bluetooth.UniversalCompanionBridge
import com.horus.audiocompanion.bluetooth.UniversalCompanionUiState
import com.horus.audiocompanion.bluetooth.UniversalCustomPhotoStore
import com.horus.audiocompanion.bluetooth.UniversalModelCatalogLoader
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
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
    val aiRuntimeHub: HorusAiRuntimeHub,
    val aiEnhancementController: HorusAiAudioEnhancementController,
    private val sessionBrain: HorusSessionBrain,
    private val maxBoostController: MaxBoostController,
) : ViewModel() {
    val aiRuntimeTelemetry: StateFlow<HorusAiTelemetryState> = aiRuntimeHub.telemetry
    val aiEnhancementState: StateFlow<AiEnhancementUiState> = aiEnhancementController.state

    private val _requestedOutputClass = MutableStateFlow(OutputDeviceClass.PERSONAL)
    private val _externalPaConfirmed = MutableStateFlow(false)
    private val _unleashedBassOverdrive = MutableStateFlow(false)
    val unleashedBassOverdrive: StateFlow<Boolean> = _unleashedBassOverdrive
    private val routeProfileManager = HorusRouteProfileManager()
    private val codecSwitchBridge = StandardNonRootCodecSwitchBridge()
    private val _genesisMasteringConfig = MutableStateFlow(HorusGenesisMasteringConfig())
    val genesisMasteringConfig: StateFlow<HorusGenesisMasteringConfig> = _genesisMasteringConfig
    private val userMutatedGenesis = AtomicBoolean(false)
    private val userMutatedEnhancement = AtomicBoolean(false)
    private val _preferredBluetoothCodec = MutableStateFlow(HorusBluetoothCodec.UNKNOWN)
    private val _codecStabilityMode = MutableStateFlow(BluetoothCodecStabilityMode.BALANCED_STABLE)
    private var lastObservedSplRoute: String? = null

    val audioPathReport: StateFlow<AudioPathInspectionReport> = combine(
        maxBoostController.state,
        sessionBrain.state,
    ) { boostUi, _ ->
        sessionBrain.inspectAudioPath(uiReportsBoostActive = boostUi.volumeBoostEnabled)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        sessionBrain.inspectAudioPath(uiReportsBoostActive = false),
    )

    val pinnedExternalPaDevices: StateFlow<Set<String>> = prefs.pinnedExternalPaDevices.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptySet(),
    )

    val splGuardState: StateFlow<HorusSplGuardUiState> = combine(
        maxBoostController.state,
        sessionBrain.state,
        _requestedOutputClass,
        _externalPaConfirmed,
        pinnedExternalPaDevices,
    ) { boostUi, brainUi, reqClass, paConfirmed, pinnedSet ->
        val routeLabel = brainUi.activeRouteKey.outputRoute
        val deviceName = authoritativeRepo.snapshot.value.deviceName
            .takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }
            ?: _activeCodec.value.activeAudioRouteName?.takeIf { it.isNotBlank() }
            ?: routeLabel
        val pinKey = "${deviceName.trim()}|${routeLabel.trim()}"
        val isPinnedSubwoofer = pinKey in pinnedSet || deviceName.trim() in pinnedSet
        val routeChanged = lastObservedSplRoute != null && lastObservedSplRoute != routeLabel
        lastObservedSplRoute = routeLabel

        // Gate 1 (AUD-01): Pure projection inside combine (zero side-effects on Main thread!)
        val effectivePaConfirmed = isPinnedSubwoofer || (paConfirmed && !routeChanged)
        val effectiveReqClass = when {
            isPinnedSubwoofer -> OutputDeviceClass.EXTERNAL_SPEAKER_PA
            routeChanged -> OutputDeviceClass.PERSONAL
            else -> reqClass
        }
        val routeType = HorusAudioPathInspector.classifyRouteType(routeLabel)
        val ceiling = HorusSplAndExposureGuard.resolveOutputCeiling(
            requestedClass = effectiveReqClass,
            requestedCeilingDb = if (effectiveReqClass == OutputDeviceClass.EXTERNAL_SPEAKER_PA) 120.0f else 100.0f,
            routeType = routeType,
            explicitExternalPaConfirmed = effectivePaConfirmed,
            extremeOptIn = com.horus.audiocompanion.audio.boost.ExtremeBoostOptIn(boostUi.extremeBoostUnlocked),
            routeChanged = routeChanged && !isPinnedSubwoofer,
            pinnedExternalPaDevice = effectivePaConfirmed && effectiveReqClass == OutputDeviceClass.EXTERNAL_SPEAKER_PA,
        )
        val splEstimate: SplEstimate = SplEstimate.Unknown("No acoustic calibration data for $deviceName")
        val isUnleashed = ceiling.effectiveClass == OutputDeviceClass.EXTERNAL_SPEAKER_PA ||
            brainUi.genesisMasteringConfig.unleashedOverride ||
            brainUi.boostPowerTier == com.horus.audiocompanion.audio.boost.HorusBoostPowerTier.UNLEASHED_OVERDRIVE
        val warning = HorusSplAndExposureGuard.evaluateWarning(
            splEstimate = splEstimate,
            effectiveClass = ceiling.effectiveClass,
            boostIndex = boostUi.boostIndex,
            mediaVolumePercent = boostUi.systemSoundPercent,
            unleashedOverride = isUnleashed,
        )
        HorusSplGuardUiState(
            activeRouteLabel = routeLabel,
            activeDeviceName = deviceName,
            activeDevicePinKey = pinKey,
            isDevicePinnedAsExternalPa = isPinnedSubwoofer,
            effectiveOutputClass = ceiling.effectiveClass,
            externalPaConfirmed = effectivePaConfirmed && ceiling.effectiveClass == OutputDeviceClass.EXTERNAL_SPEAKER_PA,
            splEstimate = splEstimate,
            ceilingDecision = ceiling,
            warning = warning,
            doseState = null,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HorusSplGuardUiState())

    fun setAiRuntimeEnabled(enabled: Boolean) {
        aiRuntimeHub.setUserRuntimeEnabled(enabled)
        aiEnhancementController.refreshFromRuntimeHub()
    }

    private var lastNonPaRouteProfile: com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile =
        com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile.EARBUDS_HEADPHONES

    private fun vocalProbabilityFor(mode: HorusAudioEnhancementMode): Float = when (mode) {
        HorusAudioEnhancementMode.STANDARD_DSP -> 0.0f
        HorusAudioEnhancementMode.VOICE_CLARITY -> 0.90f
        HorusAudioEnhancementMode.AI_ENHANCED -> 0.65f
        HorusAudioEnhancementMode.MUSIC_DETAIL -> 0.35f
        HorusAudioEnhancementMode.BASS_CONTROL -> 0.10f
        HorusAudioEnhancementMode.DYNAMIC_LOUDNESS -> 0.45f
        HorusAudioEnhancementMode.ADAPTIVE_SOUND -> 0.55f
    }

    fun selectEnhancementMode(mode: HorusAudioEnhancementMode) {
        val spl = splGuardState.value
        sessionBrain.controlCoordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.SelectEnhancementMode(
                mode = mode,
                requestId = sessionBrain.controlCoordinator.nextRequestId(),
            ),
        )
        aiEnhancementController.selectMode(
            mode = mode,
            routeLabel = spl.activeRouteLabel,
            outputClass = spl.effectiveOutputClass,
        )
        // Live Hot-Apply & clean two-way revert: map each Audio Enhancement mode to real DSP tuning
        val base = _genesisMasteringConfig.value
        val vocalProb = vocalProbabilityFor(mode)
        val tunedCfg = when (mode) {
            HorusAudioEnhancementMode.STANDARD_DSP -> base.copy(
                aiVocalPresenceEnabled = false,
                dynamicEqEnabled = false,
                bassManagementEnabled = true,
            )
            HorusAudioEnhancementMode.VOICE_CLARITY -> base.copy(
                aiVocalPresenceEnabled = true,
                dynamicEqEnabled = true,
                bassManagementEnabled = true,
            )
            HorusAudioEnhancementMode.AI_ENHANCED -> base.copy(
                aiVocalPresenceEnabled = true,
                dynamicEqEnabled = true,
                bassManagementEnabled = true,
            )
            HorusAudioEnhancementMode.MUSIC_DETAIL -> base.copy(
                aiVocalPresenceEnabled = false,
                dynamicEqEnabled = true,
                bassManagementEnabled = true,
            )
            HorusAudioEnhancementMode.BASS_CONTROL -> base.copy(
                aiVocalPresenceEnabled = false,
                dynamicEqEnabled = true,
                bassManagementEnabled = true,
            )
            HorusAudioEnhancementMode.DYNAMIC_LOUDNESS -> base.copy(
                aiVocalPresenceEnabled = true,
                dynamicEqEnabled = true,
                loudnessDensity = base.loudnessDensity.coerceAtLeast(0.75f),
            )
            HorusAudioEnhancementMode.ADAPTIVE_SOUND -> base.copy(
                aiVocalPresenceEnabled = true,
                dynamicEqEnabled = true,
                bassManagementEnabled = true,
            )
        }
        com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.genesisVocalProbability = vocalProb
        userMutatedEnhancement.set(true)
        userMutatedGenesis.set(true)
        _genesisMasteringConfig.value = tunedCfg
        sessionBrain.updateGenesisMasteringConfig(
            config = tunedCfg,
            activeCodecLabel = bluetoothCodecHubState.value.activeCodec.displayLabel,
        )
        viewModelScope.launch {
            prefs.setEnhancementMode(mode)
            prefs.setGenesisMasteringConfig(tunedCfg)
        }
    }

    fun setExplicitAudioMode(mode: HorusExplicitAudioMode) {
        val current = _genesisMasteringConfig.value
        val updated = current.copy(
            explicitMode = mode,
            unchainedArmed = false,
            unleashedOverride = false,
        )
        updateGenesisMasteringConfig(updated)
    }

    fun setUnchainedOptIn(enabled: Boolean) {
        val updated = _genesisMasteringConfig.value.copy(
            unchainedOptIn = enabled,
            unchainedArmed = false,
        )
        updateGenesisMasteringConfig(updated)
    }

    fun armUnchained(): Boolean {
        val armed = HorusExplicitAudioModePolicy.arm(_genesisMasteringConfig.value)
        if (!armed.unchainedArmed) return false
        updateGenesisMasteringConfig(armed)
        return true
    }

    fun disarmUnchained() {
        updateGenesisMasteringConfig(HorusExplicitAudioModePolicy.disarmForRouteChange(_genesisMasteringConfig.value))
    }

    fun selectBoostPowerTier(tier: com.horus.audiocompanion.audio.boost.HorusBoostPowerTier) {
        sessionBrain.setBoostPowerTier(tier, _unleashedBassOverdrive.value)
        if (tier == com.horus.audiocompanion.audio.boost.HorusBoostPowerTier.UNLEASHED_OVERDRIVE ||
            tier == com.horus.audiocompanion.audio.boost.HorusBoostPowerTier.EXTREME_DIRECT
        ) {
            maxBoostController.setExtremeBoostUnlocked(true)
        }
    }

    fun setUnleashedBassOverdrive(enabled: Boolean) {
        _unleashedBassOverdrive.value = enabled
        sessionBrain.setBoostPowerTier(sessionBrain.state.value.boostPowerTier, enabled)
    }

    fun updateGenesisMasteringConfig(config: HorusGenesisMasteringConfig) {
        if (config.routeProfile != com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile.SUBWOOFER_PA_DJ) {
            lastNonPaRouteProfile = config.routeProfile
        }
        val routeLabel = sessionBrain.state.value.activeRouteKey.outputRoute
        routeProfileManager.setUserOverride(routeLabel, config.routeProfile)
        val codecHub = bluetoothCodecHubState.value
        val synced = config.copy(sbcHiResRescueEnabled = codecHub.sbcHiResRescueActive)
        userMutatedGenesis.set(true)
        _genesisMasteringConfig.value = synced
        sessionBrain.updateGenesisMasteringConfig(
            config = synced,
            activeCodecLabel = codecHub.activeCodec.displayLabel,
        )
        viewModelScope.launch {
            prefs.setGenesisMasteringConfig(synced)
        }
    }

    fun selectPreferredBluetoothCodec(codec: HorusBluetoothCodec) {
        _preferredBluetoothCodec.value = codec
        val hub = bluetoothCodecHubState.value
        sessionBrain.controlCoordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.SelectCodecPreference(
                codec = codec,
                requestId = sessionBrain.controlCoordinator.nextRequestId(),
            ),
        )
        codecSwitchBridge.requestCodecSwitch(codec, _codecStabilityMode.value, hub)
    }

    fun selectBluetoothCodecStabilityMode(mode: BluetoothCodecStabilityMode) {
        _codecStabilityMode.value = mode
    }

    fun selectOutputDeviceClass(outputClass: OutputDeviceClass, explicitExternalPaConfirmed: Boolean) {
        sessionBrain.controlCoordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.SelectExposureProfile(
                outputClass = outputClass,
                explicitConfirmed = explicitExternalPaConfirmed,
                requestId = sessionBrain.controlCoordinator.nextRequestId(),
            ),
        )
        if (outputClass == OutputDeviceClass.EXTERNAL_SPEAKER_PA && explicitExternalPaConfirmed) {
            val curProf = _genesisMasteringConfig.value.routeProfile
            if (curProf != com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile.SUBWOOFER_PA_DJ) {
                lastNonPaRouteProfile = curProf
            }
            _requestedOutputClass.value = OutputDeviceClass.EXTERNAL_SPEAKER_PA
            _externalPaConfirmed.value = true
            val subCfg = HorusExplicitAudioModePolicy.disarmForRouteChange(
                _genesisMasteringConfig.value.copy(
                    routeProfile = com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile.SUBWOOFER_PA_DJ,
                    unleashedOverride = true,
                ),
            )
            userMutatedGenesis.set(true)
            _genesisMasteringConfig.value = subCfg
            sessionBrain.updateGenesisMasteringConfig(
                config = subCfg,
                activeCodecLabel = bluetoothCodecHubState.value.activeCodec.displayLabel,
            )
            viewModelScope.launch { prefs.setGenesisMasteringConfig(subCfg) }
        } else {
            _requestedOutputClass.value = OutputDeviceClass.PERSONAL
            _externalPaConfirmed.value = false
            val revertedCfg = HorusExplicitAudioModePolicy.disarmForRouteChange(
                _genesisMasteringConfig.value.copy(
                    routeProfile = lastNonPaRouteProfile,
                    unleashedOverride = false,
                ),
            )
            userMutatedGenesis.set(true)
            _genesisMasteringConfig.value = revertedCfg
            sessionBrain.updateGenesisMasteringConfig(
                config = revertedCfg,
                activeCodecLabel = bluetoothCodecHubState.value.activeCodec.displayLabel,
            )
            viewModelScope.launch { prefs.setGenesisMasteringConfig(revertedCfg) }
        }
    }

    fun togglePinCurrentDeviceAsExternalPa(pin: Boolean) {
        val current = splGuardState.value
        val key = current.activeDevicePinKey.ifBlank { current.activeDeviceName }
        viewModelScope.launch {
            prefs.setDevicePinnedAsExternalPa(key, pin)
        }
        if (pin) {
            selectOutputDeviceClass(OutputDeviceClass.EXTERNAL_SPEAKER_PA, true)
        } else {
            selectOutputDeviceClass(OutputDeviceClass.PERSONAL, false)
        }
    }
    private val codecInspector = BluetoothCodecInspector(appContext)
    private val autoDetectMonitor = BluetoothAutoDetectMonitor(
        context = appContext,
        authoritativeRepo = authoritativeRepo,
        scanner = scanner,
        onRefreshCodec = { refreshActiveCodec() },
    )
    private val latencyLabMeasurer = HorusLatencyLabMeasurer(appContext)
    private val dualMicAcquisition = DualMicrophoneAcquisition(appContext)
    private val universalCustomPhotoStore = UniversalCustomPhotoStore(appContext)
    private val universalBridge by lazy {
        UniversalCompanionBridge(UniversalModelCatalogLoader.loadFromAssets(appContext))
    }
    private val _customPhotoVersion = MutableStateFlow(0L)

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
    val bluetoothCodecHubState: StateFlow<BluetoothCodecHubState> = combine(
        _activeCodec,
        _preferredBluetoothCodec,
        _codecStabilityMode,
    ) { snap, pref, stab ->
        val btConnected = HorusBluetoothCodecHub.isBluetoothAudioRouteActive(appContext) ||
            !snap.activeCodecName.isNullOrBlank()
        val hub = HorusBluetoothCodecHub.evaluateSnapshot(
            snapshot = snap,
            bluetoothConnected = btConnected,
            preferredCodec = pref,
            stabilityMode = stab,
        )
        val curCfg = _genesisMasteringConfig.value
        if (curCfg.sbcHiResRescueEnabled != hub.sbcHiResRescueActive) {
            val updated = curCfg.copy(sbcHiResRescueEnabled = hub.sbcHiResRescueActive)
            _genesisMasteringConfig.value = updated
            sessionBrain.updateGenesisMasteringConfig(updated, hub.activeCodec.displayLabel)
        }
        hub
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BluetoothCodecHubState(),
    )
    val perDeviceProfiles: StateFlow<Map<String, PerDeviceAudioProfile>> = prefs.perDeviceProfiles.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyMap(),
    )

    val authoritativeSnapshot: StateFlow<AuthoritativeBatterySnapshot> = authoritativeRepo.snapshot
    val universalCompanionState: StateFlow<UniversalCompanionUiState> = combine(
        authoritativeRepo.snapshot,
        _customPhotoVersion,
    ) { snap, _ ->
        val provisional = universalBridge.evaluate(snap = snap, nowEpochMs = System.currentTimeMillis())
        val savedPhoto = universalCustomPhotoStore.getPhotoPath(provisional.deviceKey)
        if (savedPhoto != null) {
            universalBridge.evaluate(
                snap = snap,
                nowEpochMs = System.currentTimeMillis(),
                userPhotoPath = savedPhoto,
            )
        } else {
            provisional
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UniversalCompanionUiState(),
    )

    fun setCustomDevicePhoto(uri: Uri) {
        val key = universalCompanionState.value.deviceKey
        viewModelScope.launch(Dispatchers.IO) {
            universalCustomPhotoStore.savePhotoFromUri(key, uri)
            _customPhotoVersion.value = System.currentTimeMillis()
        }
    }

    fun clearCustomDevicePhoto() {
        val key = universalCompanionState.value.deviceKey
        viewModelScope.launch(Dispatchers.IO) {
            universalCustomPhotoStore.clearPhoto(key)
            _customPhotoVersion.value = System.currentTimeMillis()
        }
    }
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
            val savedGenesis = prefs.genesisMasteringConfig.first()
            val savedEnhancement = prefs.enhancementMode.first()
            if (!userMutatedGenesis.get()) {
                val codecHub = bluetoothCodecHubState.value
                val restored = HorusExplicitAudioModePolicy.restoreAfterProcessDeath(savedGenesis)
                val synced = restored.copy(sbcHiResRescueEnabled = codecHub.sbcHiResRescueActive)
                _genesisMasteringConfig.value = synced
                sessionBrain.updateGenesisMasteringConfig(synced, codecHub.activeCodec.displayLabel)
            }
            if (!userMutatedEnhancement.get()) {
                val spl = splGuardState.value
                com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.genesisVocalProbability =
                    vocalProbabilityFor(savedEnhancement)
                aiEnhancementController.selectMode(
                    mode = savedEnhancement,
                    routeLabel = spl.activeRouteLabel,
                    outputClass = spl.effectiveOutputClass,
                )
            }
        }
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
