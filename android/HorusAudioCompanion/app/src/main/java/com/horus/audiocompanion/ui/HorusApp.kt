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
import com.horus.audiocompanion.viewmodel.DspViewModel
import com.horus.audiocompanion.viewmodel.HorusViewModel
import com.horus.audiocompanion.viewmodel.MultipointViewModel

enum class HorusSection(val labelRes: Int) {
    DASHBOARD(R.string.tab_dashboard),
    EQ_STUDIO(R.string.tab_eq_studio),
    MULTIPOINT(R.string.tab_multipoint),
    BLE_SCAN(R.string.tab_ble_scan),
    INFO(R.string.tab_about),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HorusApp(
    horusVm: HorusViewModel,
    dspVm: DspViewModel,
    multipointVm: MultipointViewModel,
    hasBluetoothPermissions: Boolean,
    onToggleBackgroundMonitoring: (Boolean) -> Unit,
    onRequestPermissions: () -> Unit,
    onExportBenchmarkSaf: (String) -> Unit,
) {
    val dashState by horusVm.uiState.collectAsStateWithLifecycle()
    val dspState by dspVm.uiState.collectAsStateWithLifecycle()
    val mpState by multipointVm.state.collectAsStateWithLifecycle()
    val signalHistoryState = remember(dashState.signalHistory) { mutableStateOf(dashState.signalHistory) }
    val tabs = HorusSection.entries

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
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { idx, tab ->
                    val icon = when (tab) {
                        HorusSection.DASHBOARD -> Icons.Default.GraphicEq
                        HorusSection.EQ_STUDIO -> Icons.Default.Equalizer
                        HorusSection.MULTIPOINT -> Icons.Default.Hub
                        HorusSection.BLE_SCAN -> Icons.Default.Bluetooth
                        HorusSection.INFO -> Icons.Default.Info
                    }
                    NavigationBarItem(
                        selected = dashState.selectedTab == idx,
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

            dashState.scanError?.let { err ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(err, modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
                }
            }

            AnimatedContent(targetState = tabs[dashState.selectedTab], label = "horus_tab") { section ->
                when (section) {
                    HorusSection.DASHBOARD -> DashboardScreen(
                        state = dashState,
                        signalHistoryState = signalHistoryState,
                        onToggleBgMonitoring = {
                            horusVm.setBackgroundMonitoring(it)
                            onToggleBackgroundMonitoring(it)
                        },
                        onToggleCrashReporting = horusVm::setOptInCrashReporting,
                    )
                    HorusSection.EQ_STUDIO -> EqStudioScreen(
                        state = dspState,
                        onSelectMode = dspVm::setSelectionMode,
                        onSelectPreset = dspVm::selectPreset,
                        onUpdateBand = dspVm::updateBand,
                        onSetDigitalGain = dspVm::setDigitalGain,
                        onSetAdaptive = dspVm::setAdaptiveRules,
                        onPlayStop = dspVm::onPlayStopClicked,
                        onConfirmHighGain = dspVm::confirmHighGainAndPlay,
                        onDismissWarning = dspVm::dismissWarning,
                        onExportBenchmarkSaf = { onExportBenchmarkSaf(dspVm.buildBenchmarkJson(dashState.selectedDevice)) },
                    )
                    HorusSection.MULTIPOINT -> MultipointScreen(
                        state = mpState,
                        hasConnectPermission = hasBluetoothPermissions,
                        onRefreshLink = multipointVm::refreshObservedLink,
                        onToggleCallPriority = multipointVm::toggleCallPriority,
                    )
                    HorusSection.BLE_SCAN -> BleScanScreen(
                        devices = dashState.allDevices,
                        selectedAddress = dashState.selectedAddress,
                        isScanning = dashState.isScanning,
                        hasBluetoothPermissions = hasBluetoothPermissions,
                        onToggleScan = horusVm::toggleScan,
                        onSelectDevice = horusVm::selectDevice,
                    )
                    HorusSection.INFO -> InfoScreen()
                }
            }
        }
    }
}
