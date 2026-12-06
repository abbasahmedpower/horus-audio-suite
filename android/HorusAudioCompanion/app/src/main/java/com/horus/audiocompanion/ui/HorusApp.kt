package com.horus.audiocompanion.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.viewmodel.DspViewModel
import com.horus.audiocompanion.viewmodel.HorusViewModel
import com.horus.audiocompanion.viewmodel.MultipointViewModel
import com.horus.audiocompanion.viewmodel.PlayerViewModel

enum class HorusSection(val labelRes: Int) {
    HOME(R.string.tab_home),
    SOUND(R.string.tab_sound),
    PLAYER(R.string.tab_player),
    FIND_BUDS(R.string.tab_find_buds),
    SETTINGS(R.string.tab_settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HorusApp(
    horusVm: HorusViewModel,
    dspVm: DspViewModel,
    multipointVm: MultipointViewModel,
    playerVm: PlayerViewModel,
    sessionBrainState: SessionBrainUiState,
    hasBluetoothPermissions: Boolean,
    onToggleBackgroundMonitoring: (Boolean) -> Unit,
    onRequestPermissions: () -> Unit,
    onRequestAudioPermission: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onOpenQuickBoost: () -> Unit,
    onOpenVideoPlayer: () -> Unit,
    onImportMusic: () -> Unit,
    onExportBenchmarkSaf: (String) -> Unit,
) {
    val dashState by horusVm.uiState.collectAsStateWithLifecycle()
    val authSnap by horusVm.authoritativeSnapshot.collectAsStateWithLifecycle()
    val dspState by dspVm.uiState.collectAsStateWithLifecycle()
    val mpState by multipointVm.state.collectAsStateWithLifecycle()
    val playerState by playerVm.playerState.collectAsStateWithLifecycle()
    val libraryState by playerVm.libraryState.collectAsStateWithLifecycle()
    val locatorState by playerVm.locatorState.collectAsStateWithLifecycle()
    val signalHistoryState = remember(dashState.signalHistory) { mutableStateOf(dashState.signalHistory) }
    val tabs = HorusSection.entries
    val selectedIndex = dashState.selectedTab.coerceIn(0, tabs.lastIndex)

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.app_title), fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.developer_signature), style = MaterialTheme.typography.labelSmall)
                    }
                },
                actions = {
                    TextButton(onClick = onOpenVideoPlayer) {
                        Icon(Icons.Default.Movie, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.video_player_short))
                    }
                    TextButton(onClick = onOpenQuickBoost) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.quickboost_title))
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { idx, tab ->
                    val icon = when (tab) {
                        HorusSection.HOME -> Icons.Default.Home
                        HorusSection.SOUND -> Icons.Default.Equalizer
                        HorusSection.PLAYER -> Icons.Default.MusicNote
                        HorusSection.FIND_BUDS -> Icons.Default.LocationSearching
                        HorusSection.SETTINGS -> Icons.Default.Settings
                    }
                    NavigationBarItem(
                        selected = selectedIndex == idx,
                        onClick = { horusVm.selectTab(idx) },
                        icon = { Icon(icon, contentDescription = stringResource(tab.labelRes)) },
                        label = { Text(stringResource(tab.labelRes)) },
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!hasBluetoothPermissions) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.perm_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.perm_desc))
                        Button(onClick = onRequestPermissions) { Text(stringResource(R.string.perm_grant)) }
                    }
                }
            }

            AnimatedContent(targetState = tabs[selectedIndex], label = "horus_tab") { section ->
                when (section) {
                    HorusSection.HOME -> HomeProductScreen(
                        snap = authSnap,
                        isScanning = dashState.isScanning,
                        onRefresh = { horusVm.manualRefresh(hasBluetoothPermissions) },
                        onOpenSound = { horusVm.selectTab(HorusSection.SOUND.ordinal) },
                        onOpenPlayer = { horusVm.selectTab(HorusSection.PLAYER.ordinal) },
                        onOpenFindMyBuds = { horusVm.selectTab(HorusSection.FIND_BUDS.ordinal) },
                    )
                    HorusSection.SOUND -> SoundProductScreen(
                        playerState = playerState,
                        onSelectProfile = playerVm::selectSoundProfile,
                        onToggleAbOriginal = playerVm::toggleAbOriginal,
                        onUpdateCustomBand = playerVm::updateCustomBand,
                        onResetToFlat = playerVm::resetEqToFlat,
                        onUndoEq = playerVm::undoEqChange,
                        onRestoreSaved = playerVm::restoreLastSavedPreset,
                    )
                    HorusSection.PLAYER -> PlayerScreen(
                        playerState = playerState,
                        libraryState = libraryState,
                        onRequestAudioPermission = onRequestAudioPermission,
                        onScanLibrary = playerVm::scanDeviceLibrary,
                        onSearchQueryChange = playerVm::updateSearchQuery,
                        onPlayLibraryTrack = playerVm::playLibraryTrack,
                        onImportMusic = onImportMusic,
                        onPlayTrack = playerVm::playTrack,
                        onTogglePlayPause = playerVm::togglePlayPause,
                        onSeek = playerVm::seekTo,
                        onNext = playerVm::nextTrack,
                        onPrevious = playerVm::previousTrack,
                        onToggleRepeat = playerVm::toggleRepeat,
                        onToggleShuffle = playerVm::toggleShuffle,
                    )
                    HorusSection.FIND_BUDS -> FindMyBudsScreen(
                        locatorState = locatorState,
                        onSelectMode = playerVm::selectLocatorMode,
                        onSelectChannel = playerVm::selectLocatorChannel,
                        onRefreshRoute = { playerVm.refreshLocatorRoute() },
                        onStart = playerVm::startLocator,
                        onStop = playerVm::stopLocator,
                    )
                    HorusSection.SETTINGS -> {
                        var devTab by remember { mutableIntStateOf(0) }
                        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            TabRow(selectedTabIndex = devTab) {
                                Tab(selected = devTab == 0, onClick = { devTab = 0 }, text = { Text("Monitor") })
                                Tab(selected = devTab == 1, onClick = { devTab = 1 }, text = { Text("BLE Scan") })
                                Tab(selected = devTab == 2, onClick = { devTab = 2 }, text = { Text("Multipoint") })
                                Tab(selected = devTab == 3, onClick = { devTab = 3 }, text = { Text("Diag/POC") })
                                Tab(selected = devTab == 4, onClick = { devTab = 4 }, text = { Text("About") })
                            }
                            when (devTab) {
                                0 -> DashboardScreen(
                                    state = dashState,
                                    signalHistoryState = signalHistoryState,
                                    onToggleBgMonitoring = {
                                        horusVm.setBackgroundMonitoring(it)
                                        onToggleBackgroundMonitoring(it)
                                    },
                                    onToggleCrashReporting = horusVm::setOptInCrashReporting,
                                )
                                1 -> BleScanScreen(
                                    devices = dashState.allDevices,
                                    selectedAddress = dashState.selectedAddress,
                                    isScanning = dashState.isScanning,
                                    hasBluetoothPermissions = hasBluetoothPermissions,
                                    onToggleScan = horusVm::toggleScan,
                                    onSelectDevice = horusVm::selectDevice,
                                )
                                2 -> MultipointScreen(
                                    state = mpState,
                                    hasConnectPermission = hasBluetoothPermissions,
                                    onRefreshLink = multipointVm::refreshObservedLink,
                                    onToggleCallPriority = multipointVm::toggleCallPriority,
                                )
                                3 -> DiagnosticsScreen(
                                    sessionBrainState = sessionBrainState,
                                    onRequestMicPermission = onRequestMicPermission,
                                )
                                else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { onExportBenchmarkSaf(dspVm.buildBenchmarkJson(dashState.selectedDevice)) }) {
                                        Text(stringResource(R.string.eq_export_btn))
                                    }
                                    InfoScreen()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
