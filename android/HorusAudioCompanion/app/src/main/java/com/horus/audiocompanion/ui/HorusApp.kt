package com.horus.audiocompanion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.audio.AudioEnvironmentSnapshot
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.multipoint.AudioSourceCoordinator
import com.horus.audiocompanion.multipoint.BluetoothProfileSnapshot
import com.horus.audiocompanion.multipoint.ConnectionProfileType

enum class HorusSection(val label: String) {
    DASHBOARD("Dashboard"),
    MULTIPOINT("Multipoint"),
    DISCOVERY("Discovery"),
    AUDIO("Audio & EQ"),
    LAB("Latency & Diag"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HorusApp(
    scanner: BleScannerManager,
    audioSnapshot: AudioEnvironmentSnapshot,
    btProfileSnapshot: BluetoothProfileSnapshot,
    audioRouteLabel: String,
    callModeLabel: String,
    coordinator: AudioSourceCoordinator,
    hasPermissions: Boolean,
    onRequestPermissions: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val devices by scanner.devices.collectAsState()
    val scanning by scanner.isScanning.collectAsState()
    var mpState by remember { mutableStateOf(coordinator.currentState()) }
    val tabs = HorusSection.entries

    Scaffold(
        topBar = { TopAppBar(title = { Text("HORUS Audio Companion V3") }) },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { idx, tab ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        icon = { Text("${idx + 1}") },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!hasPermissions) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Bluetooth & Notification Permissions Required", style = MaterialTheme.typography.titleMedium)
                        Text("HORUS operates in Read-Only mode and never writes to undocumented GATT characteristics.")
                        Button(onClick = onRequestPermissions) { Text("Grant Permissions") }
                    }
                }
            }

            when (tabs[selectedTab]) {
                HorusSection.DASHBOARD -> {
                    val primary = devices.values.firstOrNull { it.name.contains("Redmi", ignoreCase = true) }
                    Text("Safety Mode: READ_ONLY_GATT (No firmware writes)", style = MaterialTheme.typography.labelLarge)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Connected Earbuds: ${primary?.name ?: audioSnapshot.activeBluetoothOutputName}")
                            Text("Left Battery: ${primary?.fastPair?.left?.levelPercent?.let { "$it%" } ?: "Not Available"}")
                            Text("Right Battery: ${primary?.fastPair?.right?.levelPercent?.let { "$it%" } ?: "Not Available"}")
                            Text("Case Telemetry: ${primary?.fastPair?.caseSlot?.levelPercent?.let { "$it%" } ?: "Not Available"}")
                            Text("BLE Adv RSSI: ${primary?.bleRssiDbm?.let { "$it dBm" } ?: "Not Available"}")
                            Text("Negotiated Codec: Not Verified (Use Developer Options)")
                        }
                    }
                }

                HorusSection.MULTIPOINT -> {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Multipoint Control Center", style = MaterialTheme.typography.titleLarge)
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Connected Earbuds: ${audioSnapshot.activeBluetoothOutputName}")
                                Text("Paired Devices: ${if (btProfileSnapshot.pairedDeviceNames.isEmpty()) "Not Available" else btProfileSnapshot.pairedDeviceNames.joinToString()}")
                                Text("Active Profiles: A2DP=${btProfileSnapshot.a2dpConnected}, HFP=${btProfileSnapshot.hfpConnected}")
                                Text("Current Audio Route: $audioRouteLabel")
                                Text("Current Call State: $callModeLabel")
                                Text("Orchestration Mode: ${coordinator.effectiveMode().name}")
                                Text("Native Multipoint Verified: ${mpState.nativeMultipointStatus.name}")
                                Text("Internal Mixing Verified: ${mpState.internalMixingStatus.name}")
                                Text("Last Transition: ${mpState.lastTransition}")
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onOpenBluetoothSettings) { Text("Connect / Switch (OS BT)") }
                        }

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Connection Profile: ${mpState.selectedProfile.name}", style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ConnectionProfileType.entries.forEach { p ->
                                        Button(onClick = {
                                            coordinator.selectProfile(p)
                                            mpState = coordinator.currentState()
                                        }) { Text(p.name.take(7)) }
                                    }
                                }
                                ToggleRow("Call Priority Mode", mpState.callPriorityEnabled) {
                                    coordinator.updateOptions(callPriority = it)
                                    mpState = coordinator.currentState()
                                }
                                ToggleRow("Pause Computer Audio on Call", mpState.pauseOnCall) {
                                    coordinator.updateOptions(pauseOnCall = it)
                                    mpState = coordinator.currentState()
                                }
                                ToggleRow("Resume Computer Audio After Call", mpState.resumeAfterCall) {
                                    coordinator.updateOptions(resumeAfterCall = it)
                                    mpState = coordinator.currentState()
                                }
                                ToggleRow("Multipoint Notifications", mpState.notificationsEnabled) {
                                    coordinator.updateOptions(notifications = it)
                                    mpState = coordinator.currentState()
                                }
                            }
                        }
                    }
                }

                HorusSection.DISCOVERY -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { if (scanning) scanner.stopScan() else scanner.startScan() }, enabled = hasPermissions) {
                            Text(if (scanning) "Stop BLE Scan" else "Start Passive BLE Scan")
                        }
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(devices.values.toList(), key = { it.address }) { dev ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text("${dev.name} (${dev.address})", style = MaterialTheme.typography.titleSmall)
                                    Text("BLE RSSI: ${dev.bleRssiDbm} dBm | 0xFE2C: ${dev.fastPair?.rawHex ?: "Not Available"}")
                                }
                            }
                        }
                    }
                }

                HorusSection.AUDIO -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Bluetooth Audio Output: ${audioSnapshot.activeBluetoothOutputName}")
                            Text("OS Media Volume: ${audioSnapshot.mediaVolume} / ${audioSnapshot.maxMediaVolume} (Note: % != dB SPL)")
                            Text("Sample Rates: ${if (audioSnapshot.supportedSampleRatesHz.isEmpty()) "Not Available" else audioSnapshot.supportedSampleRatesHz.joinToString()}")
                            Text("Android AudioEffect EQ: ${if (audioSnapshot.equalizerEffectSupported) "Supported (Session-based)" else "Not Available"}")
                            Text(audioSnapshot.systemWideEqNote, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }

                HorusSection.LAB -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Latency Lab & Device Diagnostics", style = MaterialTheme.typography.titleMedium)
                            Text("Hardware Low-Latency Mode: Hold BOTH earbuds for 1.5s; place in case & close lid to turn off.")
                            Text("Acoustic Latency Measurement: Use external microphone correlation (Software loopback != physical latency).")
                            Text("Privacy: Read-Only GATT; never captures cellular call audio.")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
