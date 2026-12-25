package com.horus.audiocompanion.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Tune
import com.horus.audiocompanion.media.video.HorusExternalPlayerLauncher
import com.horus.audiocompanion.media.video.HorusVideoPlayerMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.ActiveMicMode
import com.horus.audiocompanion.audio.MaxBoostDspState
import com.horus.audiocompanion.audio.MaxBoostUiState
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.audio.boost.HorusBoostStatusMapper
import com.horus.audiocompanion.audio.boost.PerAppBoostOutcome
import com.horus.audiocompanion.bluetooth.HorusConnectionState
import com.horus.audiocompanion.ui.components.HorusPersistentMiniPlayer
import com.horus.audiocompanion.ui.theme.HorusAdaptiveLayout
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.HorusNavigationChrome
import com.horus.audiocompanion.viewmodel.DspViewModel
import com.horus.audiocompanion.viewmodel.HorusViewModel
import com.horus.audiocompanion.viewmodel.MultipointViewModel
import com.horus.audiocompanion.viewmodel.PlayerViewModel

/**
 * Frozen 4-tab bottom navigation hierarchy:
 * 1. BOOST (Hero) -> 2. EARBUDS -> 3. LIBRARY (Music | Video | Live) -> 4. LAB & SETTINGS.
 */
enum class HorusNavTab(val labelRes: Int) {
    BOOST(R.string.nav_boost),
    EARBUDS(R.string.nav_earbuds),
    LIBRARY(R.string.nav_library),
    LAB_SETTINGS(R.string.nav_lab_settings),
}

/**
 * External intent / launcher shortcut deep-link targets mapped cleanly into [HorusNavTab].
 */
enum class HorusSection(val labelRes: Int) {
    HOME(R.string.nav_boost),
    STUDIO(R.string.nav_boost),
    MUSIC(R.string.library_seg_music),
    VIDEO(R.string.library_seg_video),
    LIVE(R.string.library_seg_live),
    DEVICES(R.string.nav_earbuds),
    ;

    fun toNavTab(): HorusNavTab = when (this) {
        HOME, STUDIO -> HorusNavTab.BOOST
        DEVICES -> HorusNavTab.EARBUDS
        MUSIC, VIDEO, LIVE -> HorusNavTab.LIBRARY
    }

    fun toLibrarySegmentOrNull(): LibrarySegment? = when (this) {
        MUSIC -> LibrarySegment.MUSIC
        VIDEO -> LibrarySegment.VIDEO
        LIVE -> LibrarySegment.LIVE
        else -> null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HorusApp(
    horusVm: HorusViewModel,
    dspVm: DspViewModel,
    multipointVm: MultipointViewModel,
    playerVm: PlayerViewModel,
    maxBoostState: MaxBoostUiState,
    sessionBrainState: SessionBrainUiState,
    hasBluetoothPermissions: Boolean,
    onToggleBoost: (Boolean) -> Unit,
    onBoostPercentChange: (Int) -> Unit,
    onSystemVolumePercentChange: (Int) -> Unit,
    onToggleBackgroundMonitoring: (Boolean) -> Unit,
    onRequestPermissions: () -> Unit,
    onRequestAudioPermission: () -> Unit,
    onRequestVideoPermission: () -> Unit = {},
    onRequestMicPermission: () -> Unit,
    onOpenQuickBoost: () -> Unit,
    onOpenVideoPlayer: () -> Unit,
    onPlayLocalVideo: (Uri) -> Unit = { _ -> onOpenVideoPlayer() },
    onPlayIptvStream: (Uri) -> Unit = { _ -> onOpenVideoPlayer() },
    onImportMusic: () -> Unit,
    onExportBenchmarkSaf: (String) -> Unit,
    initialLibrarySegment: LibrarySegment = LibrarySegment.MUSIC,
    initialShowSettings: Boolean = false,
    onSettingsDismissed: () -> Unit = {},
    onRunTruthProbe: () -> Unit = {},
    onAcceptCalibrationConsent: () -> Unit = {},
    onDeclineCalibrationConsent: () -> Unit = {},
    onToggleMeasuredSessionZero: (Boolean) -> Unit = {},
    onToggleShizukuDiscovery: (Boolean) -> Unit = {},
    onPollShizuku: () -> Unit = {},
    onToggleExperimentalCapture: (Boolean) -> Unit = {},
    onEnsureBoosterServiceRunning: () -> Unit = {},
    onStartTransparencyService: () -> Unit = {},
    onStopTransparencyService: () -> Unit = {},
    onStartVirtualAncService: () -> Unit = {},
    onStopVirtualAncService: () -> Unit = {},
    onSelectPolicyTier: (com.horus.audiocompanion.audio.boost.BoostPolicyTier) -> Unit = {},
    onUnlockExtremeBoost: (Boolean) -> Unit = {},
    onLimiterExperimentChanged: (Boolean) -> Unit = {},
    onBuildOemDiagnosticsReport: () -> String = { "" },
    onToggleEnhancedTracking: (Boolean) -> Unit = {},
    onReconcileEnhancedSessions: () -> Unit = {},
) {
    val dashState by horusVm.uiState.collectAsStateWithLifecycle()
    val authSnap by horusVm.authoritativeSnapshot.collectAsStateWithLifecycle()
    val universalState by horusVm.universalCompanionState.collectAsStateWithLifecycle()
    val activeCodec by horusVm.activeCodec.collectAsStateWithLifecycle()
    val savedDeviceProfiles by horusVm.perDeviceProfiles.collectAsStateWithLifecycle()
    val latencyLabRecords by horusVm.latencyLabRecords.collectAsStateWithLifecycle()
    val dualMicSnapshot by horusVm.dualMicSnapshot.collectAsStateWithLifecycle()
    val ancLabBusy by horusVm.ancLabBusy.collectAsStateWithLifecycle()
    val aiRuntimeTelemetry by horusVm.aiRuntimeTelemetry.collectAsStateWithLifecycle()
    val aiEnhancementState by horusVm.aiEnhancementState.collectAsStateWithLifecycle()
    val unleashedBassOverdrive by horusVm.unleashedBassOverdrive.collectAsStateWithLifecycle()
    val genesisMasteringConfig by horusVm.genesisMasteringConfig.collectAsStateWithLifecycle()
    val bluetoothCodecHubState by horusVm.bluetoothCodecHubState.collectAsStateWithLifecycle()
    val audioPathReport by horusVm.audioPathReport.collectAsStateWithLifecycle()
    val splGuardState by horusVm.splGuardState.collectAsStateWithLifecycle()
    val mpState by multipointVm.state.collectAsStateWithLifecycle()
    val playerState by playerVm.playerState.collectAsStateWithLifecycle()
    val libraryState by playerVm.libraryState.collectAsStateWithLifecycle()
    val guardStatuses by horusVm.guardStatuses.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val settingsSnap by horusVm.settingsSnapshot.collectAsStateWithLifecycle()
    val videoPlayerMode by horusVm.videoPlayerMode.collectAsStateWithLifecycle()
    val transparencyState by dspVm.transparencyState.collectAsStateWithLifecycle()
    val noiseCompensationState by dspVm.noiseCompensationState.collectAsStateWithLifecycle()
    val touchGuardTelemetry by horusVm.touchGuardTelemetry.collectAsStateWithLifecycle()
    val locatorState by playerVm.locatorState.collectAsStateWithLifecycle()
    val autoEqState by dspVm.autoEqState.collectAsStateWithLifecycle()

    LaunchedEffect(playerVm, dspVm) {
        playerVm.bindMusicAudioSessionListener(dspVm::bindActivePlayerSession)
    }

    val btConnected = authSnap.connectionState == HorusConnectionState.CONNECTED
    LaunchedEffect(btConnected, authSnap.deviceName) {
        dspVm.onBluetoothDeviceConnectionChanged(btConnected, authSnap.deviceName)
    }

    val signalHistoryState = remember(dashState.signalHistory) { mutableStateOf(dashState.signalHistory) }
    var activeLibrarySegment by remember(initialLibrarySegment) { mutableStateOf(initialLibrarySegment) }
    var labInitialSegment by remember { mutableStateOf(LabSettingsSegment.DIAGNOSTICS) }
    var highGainResetCount by remember { mutableIntStateOf(0) }
    var updateCheckCount by remember { mutableIntStateOf(0) }
    var pendingAskPlayAction by remember { mutableStateOf<Pair<Uri, () -> Unit>?>(null) }

    pendingAskPlayAction?.let { (targetUri, internalLaunch) ->
        AlertDialog(
            onDismissRequest = { pendingAskPlayAction = null },
            title = { Text(stringResource(R.string.settings_video_player_mode)) },
            text = { Text(com.horus.audiocompanion.engine.HorusLog.redactSecrets(targetUri.toString())) },
            confirmButton = {
                TextButton(onClick = { pendingAskPlayAction = null; internalLaunch() }) {
                    Text(stringResource(R.string.video_mode_internal))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingAskPlayAction = null
                        HorusExternalPlayerLauncher.launchExternalPlayer(context, targetUri)
                    },
                ) {
                    Text(stringResource(R.string.video_mode_external))
                }
            },
        )
    }

    LaunchedEffect(initialShowSettings) {
        if (initialShowSettings) {
            labInitialSegment = LabSettingsSegment.SETTINGS
            horusVm.selectTab(HorusNavTab.LAB_SETTINGS.ordinal)
            onSettingsDismissed()
        }
    }

    val tabs = HorusNavTab.entries
    val selectedIndex = dashState.selectedTab.coerceIn(0, tabs.lastIndex)

    BackHandler(enabled = selectedIndex != HorusNavTab.BOOST.ordinal) {
        horusVm.selectTab(HorusNavTab.BOOST.ordinal)
    }

    val tabIcon: (HorusNavTab) -> ImageVector = { tab ->
        when (tab) {
            HorusNavTab.BOOST -> Icons.Rounded.GraphicEq
            HorusNavTab.EARBUDS -> Icons.Rounded.Headphones
            HorusNavTab.LIBRARY -> Icons.Rounded.LibraryMusic
            HorusNavTab.LAB_SETTINGS -> Icons.Rounded.Tune
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val adaptiveSpec = HorusAdaptiveLayout.compute(
            widthDp = maxWidth.value.toInt(),
            heightDp = maxHeight.value.toInt(),
        )

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = stringResource(R.string.app_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = sessionBrainState.activeRouteKey.outputRoute,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = onOpenQuickBoost,
                            modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                        ) {
                            Icon(Icons.Rounded.GraphicEq, contentDescription = stringResource(R.string.quickboost_title), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(HorusDesignTokens.SpaceXs))
                            Text(stringResource(R.string.quickboost_title), maxLines = 1)
                        }
                    },
                )
            },
            bottomBar = {
                // WP3.4: Single UI state source shared across QuickPanel, BoostHero, and PersistentMiniPlayer
                val miniDisplayStatus = HorusBoostStatusMapper.map(
                    boostEnabled = maxBoostState.volumeBoostEnabled,
                    requestedGainDb = maxBoostState.requestedGainDb,
                    horusPcmActive = maxBoostState.dspState == MaxBoostDspState.HORUS_DSP_ACTIVE,
                    effectStatus = HorusBoostStatusMapper.deriveEffectStatus(sessionBrainState),
                    hasActiveThirdPartySession = sessionBrainState.perAppResults.isNotEmpty(),
                    globalProbeActive = sessionBrainState.tier3GlobalMixEnabled,
                    probeFailureReason = sessionBrainState.calibrationFailureReason,
                    isCalibrating = sessionBrainState.isCalibrating,
                    measuredGlobalDeltaDb = sessionBrainState.currentRouteProbe?.globalSessionZeroLoudness?.measuredDeltaDb,
                )
                val showPersistentMini = !(tabs[selectedIndex] == HorusNavTab.LIBRARY && activeLibrarySegment == LibrarySegment.MUSIC)
                val boostedSessionActive = sessionBrainState.perAppResults.any {
                    it.outcome == PerAppBoostOutcome.APPLIED
                } || sessionBrainState.tier3GlobalMixEnabled ||
                    maxBoostState.dspState == MaxBoostDspState.HORUS_DSP_ACTIVE
                Column {
                    if (showPersistentMini) {
                        HorusPersistentMiniPlayer(
                            playerState = playerState,
                            boostEnabled = maxBoostState.volumeBoostEnabled,
                            effectiveBoostDb = miniDisplayStatus.effectiveDb,
                            boostedSessionActive = boostedSessionActive,
                            onTogglePlayPause = playerVm::togglePlayPause,
                            onNextTrack = playerVm::nextTrack,
                            onOpenLibrary = {
                                activeLibrarySegment = LibrarySegment.MUSIC
                                horusVm.selectTab(HorusNavTab.LIBRARY.ordinal)
                            },
                        )
                    }
                    if (adaptiveSpec.navigationChrome == HorusNavigationChrome.BOTTOM_BAR) {
                        NavigationBar {
                            tabs.forEachIndexed { idx, tab ->
                                NavigationBarItem(
                                    selected = selectedIndex == idx,
                                    onClick = { horusVm.selectTab(idx) },
                                    icon = { Icon(tabIcon(tab), contentDescription = stringResource(tab.labelRes)) },
                                    label = {
                                        Text(
                                            text = stringResource(tab.labelRes),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            },
        ) { padding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                when (adaptiveSpec.navigationChrome) {
                    HorusNavigationChrome.NAVIGATION_RAIL -> {
                        NavigationRail(modifier = Modifier.fillMaxHeight()) {
                            tabs.forEachIndexed { idx, tab ->
                                NavigationRailItem(
                                    selected = selectedIndex == idx,
                                    onClick = { horusVm.selectTab(idx) },
                                    icon = { Icon(tabIcon(tab), contentDescription = stringResource(tab.labelRes)) },
                                    label = {
                                        Text(
                                            text = stringResource(tab.labelRes),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }
                    HorusNavigationChrome.PERSISTENT_SIDEBAR -> {
                        Surface(
                            modifier = Modifier
                                .width(228.dp)
                                .fillMaxHeight(),
                            tonalElevation = HorusDesignTokens.ElevationCard,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(HorusDesignTokens.SpaceMd),
                                verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
                            ) {
                                tabs.forEachIndexed { idx, tab ->
                                    NavigationDrawerItem(
                                        selected = selectedIndex == idx,
                                        onClick = { horusVm.selectTab(idx) },
                                        icon = { Icon(tabIcon(tab), contentDescription = stringResource(tab.labelRes)) },
                                        label = { Text(stringResource(tab.labelRes)) },
                                    )
                                }
                            }
                        }
                    }
                    HorusNavigationChrome.BOTTOM_BAR -> Unit
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(
                            horizontal = adaptiveSpec.horizontalMarginDp.dp,
                            vertical = HorusDesignTokens.SpaceSm,
                        ),
                ) {
                    AnimatedContent(targetState = tabs[selectedIndex], label = "horus_nav_tab") { tab ->
                        when (tab) {
                            HorusNavTab.BOOST -> BoostHeroScreen(
                                boostState = maxBoostState,
                                sessionBrainState = sessionBrainState,
                                playerState = playerState,
                                showDualPane = adaptiveSpec.showDualPane,
                                onToggleBoost = onToggleBoost,
                                onBoostPercentChange = onBoostPercentChange,
                                onSystemVolumePercentChange = onSystemVolumePercentChange,
                                onSelectSoundProfile = { prof ->
                                    playerVm.selectSoundProfile(prof)
                                    if (!prof.isBypass) onEnsureBoosterServiceRunning()
                                },
                                onToggleAbOriginal = playerVm::toggleAbOriginal,
                                onUpdateCustomBand = { idx, db ->
                                    playerVm.updateCustomBand(idx, db)
                                    onEnsureBoosterServiceRunning()
                                },
                                onResetEqFlat = playerVm::resetEqToFlat,
                                onUndoEq = playerVm::undoEqChange,
                                onRestoreSavedEq = playerVm::restoreLastSavedPreset,
                                onBassStrengthChange = { str ->
                                    playerVm.setBassStrength(str)
                                    if (str > 0) onEnsureBoosterServiceRunning()
                                },
                                onPreampDbChange = { db ->
                                    playerVm.setPreampDb(db)
                                    if (kotlin.math.abs(db) > 0.05f) onEnsureBoosterServiceRunning()
                                },
                                onToggleNightMode = { on ->
                                    playerVm.setNightModeEnabled(on)
                                    if (on) onEnsureBoosterServiceRunning()
                                },
                                onToggleSystemMute = { muted ->
                                    playerVm.setSystemMuted(muted)
                                    if (muted) onEnsureBoosterServiceRunning()
                                },
                                onAcceptCalibrationConsent = onAcceptCalibrationConsent,
                                onDeclineCalibrationConsent = onDeclineCalibrationConsent,
                                onRequestMicPermission = onRequestMicPermission,
                                onSelectPolicyTier = onSelectPolicyTier,
                                onUnlockExtremeBoost = onUnlockExtremeBoost,
                                autoEqState = autoEqState,
                                onImportAutoEqText = { raw, name ->
                                    val ok = dspVm.importParametricEqText(raw, name, authSnap.deviceName.takeIf { btConnected } ?: name)
                                    if (ok) onEnsureBoosterServiceRunning()
                                    ok
                                },
                                audioPathReport = audioPathReport,
                                splGuardState = splGuardState,
                                onSelectOutputClass = horusVm::selectOutputDeviceClass,
                                onTogglePinExternalPa = horusVm::togglePinCurrentDeviceAsExternalPa,
                                aiEnhancementState = aiEnhancementState,
                                onSelectEnhancementMode = horusVm::selectEnhancementMode,
                                unleashedBassOverdrive = unleashedBassOverdrive,
                                onSelectBoostPowerTier = horusVm::selectBoostPowerTier,
                                onToggleUnleashedBassOverdrive = horusVm::setUnleashedBassOverdrive,
                                genesisMasteringConfig = genesisMasteringConfig,
                                bluetoothCodecHubState = bluetoothCodecHubState,
                                onUpdateGenesisMasteringConfig = horusVm::updateGenesisMasteringConfig,
                                onSelectPreferredBluetoothCodec = horusVm::selectPreferredBluetoothCodec,
                                onSelectCodecStabilityMode = horusVm::selectBluetoothCodecStabilityMode,
                                onRefreshBluetoothCodec = horusVm::refreshActiveCodec,
                            )
                            HorusNavTab.EARBUDS -> EarbudsHubScreen(
                                snap = authSnap,
                                universalState = universalState,
                                onPickCustomPhoto = horusVm::setCustomDevicePhoto,
                                onClearCustomPhoto = horusVm::clearCustomDevicePhoto,
                                dashState = dashState,
                                signalHistoryState = signalHistoryState,
                                mpState = mpState,
                                transparencyState = transparencyState,
                                locatorState = locatorState,
                                hasBluetoothPermissions = hasBluetoothPermissions,
                                showDualPane = adaptiveSpec.showDualPane,
                                onRequestPermissions = onRequestPermissions,
                                onRefresh = { horusVm.manualRefresh(hasBluetoothPermissions) },
                                onStartTransparency = {
                                    onStartTransparencyService()
                                },
                                onStopTransparency = {
                                    onStopTransparencyService()
                                },
                                onTransparencyGainChange = dspVm::setTransparencyGainDb,
                                onTransparencyWindFilterChange = dspVm::setTransparencyWindFilter,
                                onTransparencyMuteChange = dspVm::setTransparencyMuted,
                                noiseCompensationState = noiseCompensationState,
                                onStartVirtualAnc = {
                                    onStartVirtualAncService()
                                },
                                onStopVirtualAnc = onStopVirtualAncService,
                                onMaskingChange = dspVm::setMaskingSettings,
                                onVoiceClarityChange = dspVm::setVoiceClarityCallMode,
                                touchGuardTelemetry = touchGuardTelemetry,
                                onTouchGuardEnabledChange = horusVm::setTouchGuardEnabled,
                                onTouchGuardLockMediaChange = horusVm::setTouchGuardLockMedia,
                                onTouchGuardDebounceChange = horusVm::setTouchGuardDebounceMs,
                                onTouchGuardResetCounters = horusVm::resetTouchGuardCounters,
                                onRequestMicPermission = {
                                    dspVm.setPendingMicMode(ActiveMicMode.VIRTUAL_NOISE_SHIELD)
                                    onRequestMicPermission()
                                },
                                onRequestTransparencyMicPermission = {
                                    dspVm.setPendingMicMode(ActiveMicMode.TRANSPARENCY)
                                    onRequestMicPermission()
                                },
                                onSelectLocatorMode = playerVm::selectLocatorMode,
                                onSelectLocatorChannel = playerVm::selectLocatorChannel,
                                onRefreshLocatorRoute = { playerVm.refreshLocatorRoute() },
                                onStartLocator = playerVm::startLocator,
                                onStopLocator = playerVm::stopLocator,
                                onEmergencyWhistleMute = { dspVm.triggerEmergencyWhistleMute() },
                                onToggleBgMonitoring = {
                                    horusVm.setBackgroundMonitoring(it)
                                    onToggleBackgroundMonitoring(it)
                                },
                                onToggleCrashReporting = horusVm::setOptInCrashReporting,
                                onToggleScan = horusVm::toggleScan,
                                onSelectDevice = horusVm::selectDevice,
                                onRefreshMultipointLink = multipointVm::refreshObservedLink,
                                onToggleCallPriority = multipointVm::toggleCallPriority,
                                onToggleLanDiscovery = multipointVm::toggleLanDiscovery,
                                onRequestAudioHandoff = multipointVm::requestAudioHandoff,
                                onToggleAutoHandoffOnCall = multipointVm::setAutoHandoffOnCall,
                                activeCodec = activeCodec,
                                savedDeviceProfiles = savedDeviceProfiles,
                                onRefreshCodec = horusVm::refreshActiveCodec,
                                onSaveDeviceProfile = horusVm::savePerDeviceProfile,
                                onSelectManualModel = horusVm::selectManualCatalogModel,
                            )
                            HorusNavTab.LIBRARY -> LibraryHubScreen(
                                activeSegment = activeLibrarySegment,
                                onSelectSegment = { activeLibrarySegment = it },
                                playerState = playerState,
                                libraryState = libraryState,
                                onRequestAudioPermission = onRequestAudioPermission,
                                onRequestVideoPermission = onRequestVideoPermission,
                                onScanLibrary = playerVm::scanDeviceLibrary,
                                onScanVideos = playerVm::scanDeviceVideos,
                                onSearchQueryChange = playerVm::updateSearchQuery,
                                onClearSearchAndFilters = playerVm::clearSearchAndFilters,
                                onPlayLibraryTrack = playerVm::playLibraryTrack,
                                onImportMusic = onImportMusic,
                                onPlayTrack = playerVm::playTrack,
                                onTogglePlayPause = playerVm::togglePlayPause,
                                onSeek = playerVm::seekTo,
                                onNext = playerVm::nextTrack,
                                onPrevious = playerVm::previousTrack,
                                onToggleRepeat = playerVm::toggleRepeat,
                                onToggleShuffle = playerVm::toggleShuffle,
                                onSelectLibraryTab = playerVm::selectLibraryTab,
                                onSelectAudioCategory = playerVm::selectAudioCategory,
                                onSelectAudioSortOrder = playerVm::selectAudioSortOrder,
                                onSelectVideoTab = playerVm::selectVideoTab,
                                onSelectVideoSortOrder = playerVm::selectVideoSortOrder,
                                onMoveQueueItem = playerVm::moveQueueItem,
                                onSetPlaybackSpeed = playerVm::setPlaybackSpeed,
                                onSetSleepTimerMinutes = playerVm::setSleepTimerMinutes,
                                onOpenVideoPlayer = onOpenVideoPlayer,
                                onPlayLocalVideo = { uri ->
                                    when (videoPlayerMode) {
                                        HorusVideoPlayerMode.INTERNAL -> onPlayLocalVideo(uri)
                                        HorusVideoPlayerMode.EXTERNAL -> HorusExternalPlayerLauncher.launchExternalPlayer(context, uri)
                                        HorusVideoPlayerMode.ASK -> pendingAskPlayAction = uri to { onPlayLocalVideo(uri) }
                                    }
                                },
                                onPlayIptvStream = { uri ->
                                    when (videoPlayerMode) {
                                        HorusVideoPlayerMode.INTERNAL -> onPlayIptvStream(uri)
                                        HorusVideoPlayerMode.EXTERNAL -> HorusExternalPlayerLauncher.launchExternalPlayer(context, uri)
                                        HorusVideoPlayerMode.ASK -> pendingAskPlayAction = uri to { onPlayIptvStream(uri) }
                                    }
                                },
                                showListDetail = adaptiveSpec.useListDetailLayout,
                                hingeGapDp = adaptiveSpec.hingeGapDp,
                                startPaneWeight = adaptiveSpec.startPaneWeight,
                            )
                            HorusNavTab.LAB_SETTINGS -> LabSettingsHubScreen(
                                initialSegment = labInitialSegment,
                                sessionBrainState = sessionBrainState,
                                libraryDiagnostics = libraryState.diagnostics,
                                guardStatuses = guardStatuses,
                                settingsSnapshot = settingsSnap,
                                backgroundMonitoring = dashState.backgroundMonitoringActive,
                                crashReportingOptIn = dashState.optInCrashReporting,
                                selectedDeviceAddress = dashState.selectedAddress,
                                updateStatusText = buildString {
                                    append("stable")
                                    if (updateCheckCount > 0) append(" (#$updateCheckCount)")
                                    if (highGainResetCount > 0) append(" • reset #$highGainResetCount")
                                },
                                onRequestMicPermission = onRequestMicPermission,
                                onRunTruthProbe = onRunTruthProbe,
                                onToggleMeasuredSessionZero = onToggleMeasuredSessionZero,
                                onToggleShizukuDiscovery = onToggleShizukuDiscovery,
                                onPollShizuku = onPollShizuku,
                                onToggleExperimentalCapture = onToggleExperimentalCapture,
                                onSelectThemeMode = horusVm::setThemeMode,
                                onSelectAppLanguage = horusVm::setAppLanguage,
                                videoPlayerMode = videoPlayerMode,
                                onSelectVideoPlayerMode = horusVm::setVideoPlayerMode,
                                onUpdateBoostLimits = horusVm::setBoostLimits,
                                onToggleGuard = horusVm::setGuardEnabled,
                                onRestoreBackupSettings = horusVm::applyRestoredSettings,
                                onDismissRatingPrompt = horusVm::dismissRatingPrompt,
                                onToggleBackgroundMonitoring = {
                                    horusVm.setBackgroundMonitoring(it)
                                    onToggleBackgroundMonitoring(it)
                                },
                                onToggleCrashReporting = horusVm::setOptInCrashReporting,
                                onResetHighGainConfirmation = {
                                    highGainResetCount += 1
                                    playerVm.resetEqToFlat()
                                },
                                onCheckUpdates = { updateCheckCount += 1 },
                                onExportBenchmark = {
                                    onExportBenchmarkSaf(dspVm.buildBenchmarkJson(dashState.selectedDevice))
                                },
                                latencyLabRecords = latencyLabRecords,
                                dualMicSnapshot = dualMicSnapshot,
                                ancLabBusy = ancLabBusy,
                                onRunLatencyLab = horusVm::runLatencyLabMeasurement,
                                onRunDualMicProbe = horusVm::runDualMicProbe,
                                onLimiterExperimentChanged = onLimiterExperimentChanged,
                                onBuildOemDiagnosticsReport = onBuildOemDiagnosticsReport,
                                onToggleEnhancedTracking = onToggleEnhancedTracking,
                                onReconcileEnhancedSessions = onReconcileEnhancedSessions,
                                aiRuntimeTelemetry = aiRuntimeTelemetry,
                                onToggleAiRuntime = horusVm::setAiRuntimeEnabled,
                            )
                        }
                    }
                }
            }
        }
    }
}
