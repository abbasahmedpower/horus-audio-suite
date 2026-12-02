package com.horus.audiocompanion.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.*
import com.horus.audiocompanion.bluetooth.BatteryFreshnessStatus
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.engine.BatteryPredictor
import com.horus.audiocompanion.engine.FuzzyConnectionPredictor
import com.horus.audiocompanion.engine.RssiSample
import com.horus.audiocompanion.engine.TrendPredictor
import com.horus.audiocompanion.multipoint.MultipointStatusManager
import com.horus.audiocompanion.ui.components.LiveWaveformChart
import com.horus.audiocompanion.widget.WidgetStateStore
import kotlin.math.roundToInt

enum class HorusSection(val label: String) {
    DASHBOARD("Dashboard"),
    DSP_PLAYER("PCM & Gain"),
    MULTIPOINT("Multipoint"),
    DISCOVERY("BLE Scan"),
    INFO("About"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HorusApp(
    scanner: BleScannerManager,
    pcmPlayer: HorusPcmPlayer,
    dspEngine: HorusDspEngine,
    audioSnapshot: AudioEnvironmentSnapshot,
    multipointManager: MultipointStatusManager,
    hasPermissions: Boolean,
    onRequestPermissions: () -> Unit,
) {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    val devices by scanner.devices.collectAsState()
    val scanning by scanner.isScanning.collectAsState()
    val scanError by scanner.scanError.collectAsState()
    val pcmMetering by pcmPlayer.metering.collectAsState()
    val mpState by multipointManager.state.collectAsState()

    var selectedPreset by remember { mutableStateOf(HorusDspPreset.OPEN_FIT_BALANCED) }
    var digitalGainDb by remember { mutableFloatStateOf(selectedPreset.defaultBoostDb) }
    var adaptiveRules by remember { mutableStateOf(false) }
    var appliedConfig by remember {
        mutableStateOf(
            DspAppliedConfig(
                presetName = selectedPreset.displayName,
                adaptiveRulesEnabled = false,
                digitalGainDb = digitalGainDb,
                summedEqPeakDb = HorusDspMath.computeSummedEqPeakDb(selectedPreset.bandsDb),
                effectivePreampDb = HorusDspMath.computeSafePreampDb(selectedPreset.bandsDb, digitalGainDb).second,
                headroomMarginDb = 1.0f,
                limiterThresholdDb = -1.0f,
                limiterActive = false,
                eqActive = false,
                backendType = DspBackendType.UNAVAILABLE,
                engineBackendLabel = "Not Running (Start PCM Playback)",
            ),
        )
    }
    var exportedJson by remember { mutableStateOf<String?>(null) }

    val rssiHistory = remember { mutableStateListOf<RssiSample>() }
    val signalHistoryState = remember { mutableStateOf(floatArrayOf()) }
    val leftPredictor = remember { BatteryPredictor() }
    val rightPredictor = remember { BatteryPredictor() }

    val primary = devices.values.firstOrNull { it.name.contains("Redmi", ignoreCase = true) }
    LaunchedEffect(primary?.lastRssiUpdateMs) {
        primary?.let { dev ->
            rssiHistory.add(RssiSample(dev.lastRssiUpdateMs, dev.bleRssiDbm))
            if (rssiHistory.size > 40) rssiHistory.removeAt(0)
            signalHistoryState.value = rssiHistory.map { s -> ((s.rssiDbm + 100).coerceIn(0, 60) / 60f) * 100f }.toFloatArray()
            WidgetStateStore.updateTelemetry(
                context,
                dev.fastPair?.left?.levelPercent,
                dev.fastPair?.right?.levelPercent,
                dev.bleRssiDbm,
                if (pcmMetering.isPlaying) "PCM DSP Active (+${digitalGainDb.roundToInt()} dB)" else "DSP: Idle",
            )
        }
    }

    val trend = remember(rssiHistory.size, primary?.lastRssiUpdateMs) { TrendPredictor.analyzeRssiTrend(rssiHistory) }
    val risk = remember(trend) { FuzzyConnectionPredictor.evaluate(trend) }
    val tabs = HorusSection.entries

    Scaffold(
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
                        HorusSection.DSP_PLAYER -> Icons.Default.Equalizer
                        HorusSection.MULTIPOINT -> Icons.Default.Hub
                        HorusSection.DISCOVERY -> Icons.Default.Bluetooth
                        HorusSection.INFO -> Icons.Default.Info
                    }
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        icon = { Icon(icon, contentDescription = tab.label) },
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
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!hasPermissions) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Permissions Required", style = MaterialTheme.typography.titleMedium)
                        Text("Read-only BLE & Notifications. Never writes to earbud firmware.")
                        Button(onClick = onRequestPermissions) { Text("Grant Permissions") }
                    }
                }
            }

            scanError?.let { err ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text("BLE Notice: $err", modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
                }
            }

            when (tabs[selectedTab]) {
                HorusSection.DASHBOARD -> {
                    val now = System.currentTimeMillis()
                    val isStale = primary?.batteryStatus == BatteryFreshnessStatus.STALE
                    val leftEta = leftPredictor.update(primary?.fastPair?.left?.levelPercent, primary?.fastPair?.left?.charging ?: false, now, isStale)
                    val rightEta = rightPredictor.update(primary?.fastPair?.right?.levelPercent, primary?.fastPair?.right?.charging ?: false, now, isStale)

                    Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Redmi Buds 4 Lite — Telemetry", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                Text("Left: ${primary?.fastPair?.left?.levelPercent?.let { "$it%" } ?: "Not Available"} ($leftEta)")
                                Text("Right: ${primary?.fastPair?.right?.levelPercent?.let { "$it%" } ?: "Not Available"} ($rightEta)")
                                Text("Case: ${primary?.fastPair?.caseSlot?.levelPercent?.let { "$it%" } ?: "Not Available"}")
                                Text("Freshness: ${primary?.batteryStatus?.name ?: "UNAVAILABLE"} | Source: ${primary?.batterySource ?: "None"}")
                                Text("BLE Adv RSSI Mean: ${if (trend.sampleCount > 0) "${"%.1f".format(trend.bleRssiMeanDbm)} dBm" else "Not Available"} | Variability: ±${"%.1f".format(trend.bleRssiVariabilityDb)} dB")
                                Text("BLE Beacon Status: ${risk.status} (${risk.stabilityScore?.let { "$it/100" } ?: "INSUFFICIENT_DATA"})")
                            }
                        }
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("BLE Adv RSSI Variability (0xFE2C Beacon Only)", style = MaterialTheme.typography.titleSmall)
                                if (signalHistoryState.value.isEmpty()) {
                                    Text("No BLE RSSI samples yet. Start Passive BLE Scan.", style = MaterialTheme.typography.bodySmall)
                                } else {
                                    LiveWaveformChart(signalHistory = signalHistoryState)
                                }
                                Text(risk.recommendation, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }

                HorusSection.DSP_PLAYER -> {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Real-Time AudioTrack PCM DSP Pipeline", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                Text("Configurable Digital Gain: +${(digitalGainDb * 10f).roundToInt() / 10f} dB (0..+12 dB)")
                                Text("Note: Digital gain is NOT a physical SPL safety guarantee.", style = MaterialTheme.typography.bodySmall)
                                Slider(value = digitalGainDb, onValueChange = {
                                    digitalGainDb = it
                                    pcmPlayer.currentDigitalGainDb = it
                                }, valueRange = 0f..12f)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    Text("Adaptive DSP Rules (Rule-Based)")
                                    Switch(checked = adaptiveRules, onCheckedChange = { adaptiveRules = it })
                                }
                                HorusDspPreset.entries.forEach { preset ->
                                    FilterChip(
                                        selected = selectedPreset == preset,
                                        onClick = {
                                            selectedPreset = preset
                                            digitalGainDb = preset.defaultBoostDb
                                            val (_, preamp) = HorusDspMath.computeSafePreampDb(preset.bandsDb, digitalGainDb)
                                            pcmPlayer.currentBandsDb = preset.bandsDb
                                            pcmPlayer.currentPreampDb = preamp
                                            pcmPlayer.currentDigitalGainDb = digitalGainDb
                                        },
                                        label = { Text(preset.displayName) },
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        if (pcmMetering.isPlaying) {
                                            pcmPlayer.stop()
                                        } else {
                                            val (_, preamp) = HorusDspMath.computeSafePreampDb(selectedPreset.bandsDb, digitalGainDb)
                                            pcmPlayer.currentBandsDb = selectedPreset.bandsDb
                                            pcmPlayer.currentPreampDb = preamp
                                            pcmPlayer.currentDigitalGainDb = digitalGainDb
                                            pcmPlayer.startTestTone(440.0)
                                        }
                                    }) { Text(if (pcmMetering.isPlaying) "Stop PCM Audio" else "Play Verified 440Hz PCM") }
                                    OutlinedButton(onClick = {
                                        dspEngine.setAudioSessionId(pcmMetering.audioSessionId)
                                        appliedConfig = dspEngine.applyConfig(selectedPreset, digitalGainDb, adaptiveRules)
                                    }) { Text("Attach Platform Effect") }
                                }
                                Text(
                                    "PCM Session: ${pcmMetering.audioSessionId} | In Peak: ${"%.1f".format(pcmMetering.inputPeakDbfs)} dBFS | " +
                                        "Out Peak: ${"%.1f".format(pcmMetering.outputPeakDbfs)} dBFS | GR: ${"%.2f".format(pcmMetering.gainReductionDb)} dB | " +
                                        "Clip: ${pcmMetering.clippingDetected}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text("Platform Backend: ${appliedConfig.engineBackendLabel} | Preamp: ${"%.2f".format(appliedConfig.effectivePreampDb)} dB", style = MaterialTheme.typography.bodySmall)
                                OutlinedButton(onClick = {
                                    val report = PhoneBenchmarkReport.fromDevice(
                                        dspConfig = appliedConfig,
                                        avSyncMedianMs = null,
                                        avSyncP95Ms = null,
                                        leftBattery = primary?.fastPair?.left?.levelPercent,
                                        rightBattery = primary?.fastPair?.right?.levelPercent,
                                        bleRssi = primary?.bleRssiDbm,
                                    )
                                    exportedJson = report.toJson()
                                }) { Text("Export Benchmark JSON (Latency: NOT_MEASURED)") }
                            }
                        }
                        exportedJson?.let { json ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Text(json, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }

                HorusSection.MULTIPOINT -> {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Multipoint Control Center", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                Text("Earbuds: ${mpState.connectedEarbuds}")
                                Text("Profile: ${mpState.selectedProfile.name} | Mode: ${mpState.mode.name}")
                                Text("Active Host: ${mpState.activeHost} | Route: ${mpState.currentAudioRoute}")
                                Text("Call Source: ${mpState.currentCallSource} | Media Source: ${mpState.currentMediaSource}")
                                Text("Hardware Multipoint: ${mpState.nativeMultipointStatus.name}")
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                    }) { Text("Switch Host (OS Bluetooth)") }
                                    OutlinedButton(onClick = {
                                        multipointManager.toggleCallPriority(!mpState.callPriorityEnabled)
                                    }) { Text(if (mpState.callPriorityEnabled) "Call Priority: ON" else "Call Priority: OFF") }
                                }
                            }
                        }
                    }
                }

                HorusSection.DISCOVERY -> {
                    Button(onClick = { if (scanning) scanner.stopScan() else scanner.startScan() }, enabled = hasPermissions) {
                        Text(if (scanning) "Stop Passive BLE Scan" else "Start Passive BLE Scan")
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(devices.values.toList(), key = { it.address }) { dev ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text("${dev.name} (${dev.address})", style = MaterialTheme.typography.titleSmall)
                                    Text("BLE RSSI: ${dev.bleRssiDbm} dBm | Freshness: ${dev.batteryStatus.name} | 0xFE2C: ${dev.fastPair?.rawHex ?: "Not Available"}")
                                }
                            }
                        }
                    }
                }

                HorusSection.INFO -> InfoScreen()
            }
        }
    }
}
