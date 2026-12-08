package com.horus.audiocompanion.ui

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.data.VideoPermissionState
import com.horus.audiocompanion.media.iptv.HorusIptvScreen
import com.horus.audiocompanion.media.video.MxGestureMath
import com.horus.audiocompanion.viewmodel.DspViewModel
import com.horus.audiocompanion.viewmodel.HorusViewModel
import com.horus.audiocompanion.viewmodel.MultipointViewModel
import com.horus.audiocompanion.viewmodel.PlayerViewModel

enum class HorusSection(val labelRes: Int) {
    HOME(R.string.tab_home),
    STUDIO(R.string.tab_studio),
    MUSIC(R.string.tab_music),
    VIDEO(R.string.tab_video),
    LIVE(R.string.tab_live),
    DEVICES(R.string.tab_devices),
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
    onRequestVideoPermission: () -> Unit = {},
    onRequestMicPermission: () -> Unit,
    onOpenQuickBoost: () -> Unit,
    onOpenVideoPlayer: () -> Unit,
    onPlayLocalVideo: (Uri) -> Unit = { _ -> onOpenVideoPlayer() },
    onPlayIptvStream: (Uri) -> Unit = { _ -> onOpenVideoPlayer() },
    onImportMusic: () -> Unit,
    onExportBenchmarkSaf: (String) -> Unit,
    initialShowSettings: Boolean = false,
    onSettingsDismissed: () -> Unit = {},
) {
    val dashState by horusVm.uiState.collectAsStateWithLifecycle()
    val authSnap by horusVm.authoritativeSnapshot.collectAsStateWithLifecycle()
    val dspState by dspVm.uiState.collectAsStateWithLifecycle()
    val mpState by multipointVm.state.collectAsStateWithLifecycle()
    val playerState by playerVm.playerState.collectAsStateWithLifecycle()
    val libraryState by playerVm.libraryState.collectAsStateWithLifecycle()
    val locatorState by playerVm.locatorState.collectAsStateWithLifecycle()

    LaunchedEffect(playerVm, dspVm) {
        playerVm.bindMusicAudioSessionListener(dspVm::bindActivePlayerSession)
    }
    val signalHistoryState = remember(dashState.signalHistory) { mutableStateOf(dashState.signalHistory) }
    var showSettings by remember { mutableStateOf(initialShowSettings) }
    LaunchedEffect(initialShowSettings) {
        if (initialShowSettings) showSettings = true
    }
    var highGainResetCount by remember { mutableIntStateOf(0) }
    var updateCheckCount by remember { mutableIntStateOf(0) }
    val tabs = HorusSection.entries
    val selectedIndex = dashState.selectedTab.coerceIn(0, tabs.lastIndex)

    if (showSettings) {
        HorusSettingsScreen(
            backgroundMonitoring = dashState.backgroundMonitoringActive,
            crashReportingOptIn = dashState.optInCrashReporting,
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
            updateStatusText = buildString {
                append("Channel: stable (GitHub Releases)")
                if (updateCheckCount > 0) append(" · Checked #$updateCheckCount")
                if (highGainResetCount > 0) append(" · High-gain confirmation reset (#$highGainResetCount)")
            },
            selectedDeviceAddress = dashState.selectedAddress,
            onBack = {
                showSettings = false
                onSettingsDismissed()
            },
        )
        return
    }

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
                    TextButton(onClick = onOpenQuickBoost) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.quickboost_title))
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.nav_settings))
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { idx, tab ->
                    val icon = when (tab) {
                        HorusSection.HOME -> Icons.Default.Home
                        HorusSection.STUDIO -> Icons.Default.Equalizer
                        HorusSection.MUSIC -> Icons.Default.MusicNote
                        HorusSection.VIDEO -> Icons.Default.Movie
                        HorusSection.LIVE -> Icons.Default.LiveTv
                        HorusSection.DEVICES -> Icons.Default.Headphones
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
                        onOpenSound = { horusVm.selectTab(HorusSection.STUDIO.ordinal) },
                        onOpenPlayer = { horusVm.selectTab(HorusSection.MUSIC.ordinal) },
                        onOpenFindMyBuds = { horusVm.selectTab(HorusSection.DEVICES.ordinal) },
                    )
                    HorusSection.STUDIO -> SoundProductScreen(
                        playerState = playerState,
                        onSelectProfile = playerVm::selectSoundProfile,
                        onToggleAbOriginal = playerVm::toggleAbOriginal,
                        onUpdateCustomBand = playerVm::updateCustomBand,
                        onResetToFlat = playerVm::resetEqToFlat,
                        onUndoEq = playerVm::undoEqChange,
                        onRestoreSaved = playerVm::restoreLastSavedPreset,
                    )
                    HorusSection.MUSIC -> PlayerScreen(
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
                        onSelectLibraryTab = playerVm::selectLibraryTab,
                        onMoveQueueItem = playerVm::moveQueueItem,
                        onSetPlaybackSpeed = playerVm::setPlaybackSpeed,
                        onSetSleepTimerMinutes = playerVm::setSleepTimerMinutes,
                    )
                    HorusSection.VIDEO -> Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        when (libraryState.videoPermissionState) {
                            VideoPermissionState.DENIED -> Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        "Video Library Access / صلاحية الفيديوهات",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        "Allow access to scan local videos on your device, or pick a single file via SAF.",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Button(
                                            onClick = onRequestVideoPermission,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Allow / سماح")
                                        }
                                        OutlinedButton(
                                            onClick = onOpenVideoPlayer,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Open File")
                                        }
                                    }
                                }
                            }

                            VideoPermissionState.PARTIAL_ACCESS -> Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                ),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "Partial Video Access / وصول جزئي",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            "Only selected videos are visible (${libraryState.videos.size}).",
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                    FilledTonalButton(onClick = onRequestVideoPermission) {
                                        Text("Select more")
                                    }
                                }
                            }

                            VideoPermissionState.FULL_ACCESS -> Unit
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onOpenVideoPlayer,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Movie, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Open Player")
                            }
                            if (libraryState.hasVideoPermission) {
                                OutlinedButton(
                                    onClick = playerVm::scanDeviceVideos,
                                    enabled = !libraryState.isVideoScanning,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (libraryState.isVideoScanning) "Scanning..." else "Rescan (${libraryState.videos.size})")
                                }
                            }
                        }

                        if (libraryState.isVideoScanning) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }

                        if (libraryState.hasVideoPermission) {
                            if (libraryState.videos.isEmpty() && libraryState.hasScannedVideosOnce && !libraryState.isVideoScanning) {
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        "No local videos found on device.",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(14.dp),
                                    )
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    items(libraryState.videos, key = { it.id }) { vid ->
                                        Card(
                                            onClick = { onPlayLocalVideo(Uri.parse(vid.uriString)) },
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(12.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(vid.title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                                    Text(
                                                        "${vid.folderName} • ${MxGestureMath.formatDurationMs(vid.durationMs)}",
                                                        style = MaterialTheme.typography.bodySmall,
                                                    )
                                                }
                                                Icon(Icons.Default.PlayArrow, contentDescription = "Play ${vid.title}")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    HorusSection.LIVE -> HorusIptvScreen(
                        onPlayStreamUri = onPlayIptvStream,
                    )
                    HorusSection.DEVICES -> {
                        var showAdvanced by remember { mutableStateOf(false) }
                        var devTab by remember { mutableIntStateOf(0) }
                        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            HorusNoiseControlCard(
                                hardwareAncSupported = false,
                                hardwareTransparencySupported = false,
                            )
                            FindMyBudsScreen(
                                locatorState = locatorState,
                                onSelectMode = playerVm::selectLocatorMode,
                                onSelectChannel = playerVm::selectLocatorChannel,
                                onRefreshRoute = { playerVm.refreshLocatorRoute() },
                                onStart = playerVm::startLocator,
                                onStop = playerVm::stopLocator,
                            )
                            OutlinedButton(
                                onClick = { showAdvanced = !showAdvanced },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.devices_advanced_title))
                            }
                            if (showAdvanced) {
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
}
