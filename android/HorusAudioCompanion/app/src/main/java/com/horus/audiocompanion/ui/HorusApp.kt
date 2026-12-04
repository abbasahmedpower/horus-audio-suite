package com.horus.audiocompanion.ui

import android.content.Intent
import android.os.SystemClock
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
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
import com.horus.audiocompanion.multipoint.AndroidMultipointRepository
import com.horus.audiocompanion.multipoint.MultipointStatusManager
import com.horus.audiocompanion.ui.components.LiveWaveformChart
import com.horus.audiocompanion.widget.WidgetStateStore
import kotlinx.coroutines.delay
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
    multipointRepo: AndroidMultipointRepository,
    hasBluetoothPermissions: Boolean,
    backgroundMonitoringActive: Boolean,
    onToggleBackgroundMonitoring: (Boolean) -> Unit,
    onRequestPermissions: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var selectedTab by remember { mutableIntStateOf(0) }
    val devices by scanner.devices.collectAsState()
    val scanning by scanner.isScanning.collectAsState()
    val scanError by scanner.scanError.collectAsState()
    val pcmMetering by pcmPlayer.metering.collectAsState()
    val mpState by multipointManager.state.collectAsState()

    var selectedAddress by remember { mutableStateOf<String?>(null) }
    var selectedPreset by remember { mutableStateOf(HorusDspPreset.OPEN_FIT_BALANCED) }
    var digitalGainDb by remember { mutableFloatStateOf(selectedPreset.defaultBoostDb) }
    var adaptiveRules by remember { mutableStateOf(false) }
    var dspSelectionMode by remember { mutableStateOf(DspSelectionMode.SOFTWARE_PCM) }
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
                backendType = DspBackendType.SOFTWARE_PCM_CHAIN,
                engineBackendLabel = "Software PCM (Precomputed Biquad + Sample-Peak Limiter)",
            ),
        )
    }
    var exportedJson by remember { mutableStateOf<String?>(null) }

    val rssiHistory = remember { mutableStateListOf<RssiSample>() }
    val signalHistoryState = remember { mutableStateOf(floatArrayOf()) }
    val leftPredictor = remember { BatteryPredictor() }
    val rightPredictor = remember { BatteryPredictor() }

    // Periodic freshness check even when BLE advertisements stop
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000L)
            scanner.refreshFreshness(SystemClock.elapsedRealtime())
        }
    }

    val selectedDevice = selectedAddress?.let { devices[it] }
    LaunchedEffect(selectedDevice?.lastRssiUpdateElapsedMs, selectedDevice?.lastBatteryUpdateElapsedMs) {
        selectedDevice?.let { dev ->
            rssiHistory.add(RssiSample(dev.lastRssiUpdateElapsedMs, dev.bleRssiDbm))
            if (rssiHistory.size > 40) rssiHistory.removeAt(0)
            signalHistoryState.value = rssiHistory.map { s -> ((s.rssiDbm + 100).coerceIn(0, 60) / 60f) * 100f }.toFloatArray()
            val isStale = dev.batteryStatus == BatteryFreshnessStatus.STALE
            leftPredictor.observe(dev.fastPair?.left?.levelPercent, dev.fastPair?.left?.charging ?: false, dev.lastBatteryUpdateElapsedMs ?: dev.lastRssiUpdateElapsedMs, isStale)
            rightPredictor.observe(dev.fastPair?.right?.levelPercent, dev.fastPair?.right?.charging ?: false, dev.lastBatteryUpdateElapsedMs ?: dev.lastRssiUpdateElapsedMs, isStale)
            WidgetStateStore.updateTelemetry(
                context,
                dev.fastPair?.left?.levelPercent,
                dev.fastPair?.right?.levelPercent,
                dev.bleRssiDbm,
                if (pcmMetering.isPlaying) "${dspSelectionMode.name} (+${digitalGainDb.roundToInt()} dB)" else "DSP: Idle",
            )
        }
    }

    val trend = remember(rssiHistory.size, selectedDevice?.lastRssiUpdateElapsedMs) { TrendPredictor.analyzeRssiTrend(rssiHistory) }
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
            if (!hasBluetoothPermissions) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Bluetooth Permissions Required", style = MaterialTheme.typography.titleMedium)
                        Text("Read-only BLE & Connection observation. Never writes to earbud firmware.")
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
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val leftEta = leftPredictor.estimate(nowElapsed)
                    val rightEta = rightPredictor.estimate(nowElapsed)

                    Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Selected Device: ${selectedDevice?.let { "${it.name} (${it.address})" } ?: "None — Select in BLE Scan"}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                Text("Left: ${selectedDevice?.fastPair?.left?.levelPercent?.let { "$it%" } ?: "Not Available"} (${leftEta.text} | ${leftEta.confidence})")
                                Text("Right: ${selectedDevice?.fastPair?.right?.levelPercent?.let { "$it%" } ?: "Not Available"} (${rightEta.text} | ${rightEta.confidence})")
                                Text("Case: ${selectedDevice?.fastPair?.caseSlot?.levelPercent?.let { "$it%" } ?: "Not Available"}")
                                Text("Freshness: ${selectedDevice?.batteryStatus?.name ?: "UNAVAILABLE"} | Source: ${selectedDevice?.batterySource ?: "None"}")
                                Text("BLE Adv RSSI Mean: ${if (trend.sampleCount > 0) "${"%.1f".format(trend.bleRssiMeanDbm)} dBm" else "Not Available"} | Variability: ±${"%.1f".format(trend.bleRssiVariabilityDb)} dB")
                                Text("BLE Beacon Status: ${risk.status} (${risk.stabilityScore?.let { "$it/100" } ?: "INSUFFICIENT_DATA"})")
                                Text("Firmware Update: UPDATE_METHOD_NOT_AVAILABLE", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Background BLE Monitoring", fontWeight = FontWeight.Bold)
                                    Text("Starts ForegroundService only when enabled by user.", style = MaterialTheme.typography.bodySmall)
                                }
                                Switch(checked = backgroundMonitoringActive, onCheckedChange = onToggleBackgroundMonitoring)
                            }
                        }
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("BLE Adv RSSI Variability (0xFE2C Beacon Only)", style = MaterialTheme.typography.titleSmall)
                                if (signalHistoryState.value.isEmpty()) {
                                    Text("No BLE RSSI samples yet. Select a device in BLE Scan.", style = MaterialTheme.typography.bodySmall)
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
                                Text("App-Local PCM AudioTrack Pipeline", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                Text("Scope: Processes audio played inside HORUS only (NOT third-party apps).", style = MaterialTheme.typography.bodySmall)
                                Text("Exclusive DSP Mode:", fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    DspSelectionMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = dspSelectionMode == mode,
                                            onClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                dspSelectionMode = mode
                                                pcmPlayer.selectionMode = mode
                                                if (mode != DspSelectionMode.PLATFORM_DYNAMICS) {
                                                    dspEngine.release()
                                                } else if (pcmMetering.audioSessionId > 0) {
                                                    dspEngine.setAudioSessionId(pcmMetering.audioSessionId)
                                                    appliedConfig = dspEngine.applyConfig(selectedPreset, digitalGainDb, adaptiveRules)
                                                }
                                            },
                                            label = { Text(mode.name) },
                                        )
                                    }
                                }
                                Text("Configurable Digital Gain: +${(digitalGainDb * 10f).roundToInt() / 10f} dB (0..+12 dB)")
                                Slider(value = digitalGainDb, onValueChange = {
                                    digitalGainDb = it
                                    val (_, preamp) = HorusDspMath.computeSafePreampDb(selectedPreset.bandsDb, digitalGainDb)
                                    pcmPlayer.updateParameters(selectedPreset.bandsDb, preamp, digitalGainDb)
                                }, valueRange = 0f..12f)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    Text("Adaptive DSP Rules (Non-AI)")
                                    Switch(checked = adaptiveRules, onCheckedChange = { enabled ->
                                        adaptiveRules = enabled
                                        val effectiveBands = if (enabled) {
                                            HorusDspMath.computeRuleBasedAdaptiveBands(selectedPreset.bandsDb, AudioContentType.MUSIC, 0.5f)
                                        } else {
                                            selectedPreset.bandsDb
                                        }
                                        val (_, preamp) = HorusDspMath.computeSafePreampDb(effectiveBands, digitalGainDb)
                                        pcmPlayer.updateParameters(effectiveBands, preamp, digitalGainDb)
                                    })
                                }
                                HorusDspPreset.entries.forEach { preset ->
                                    FilterChip(
                                        selected = selectedPreset == preset,
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            selectedPreset = preset
                                            digitalGainDb = preset.defaultBoostDb
                                            val (_, preamp) = HorusDspMath.computeSafePreampDb(preset.bandsDb, digitalGainDb)
                                            pcmPlayer.updateParameters(preset.bandsDb, preamp, digitalGainDb)
                                        },
                                        label = { Text(preset.displayName) },
                                    )
                                }
                                Button(onClick = {
                                    if (pcmMetering.isPlaying) {
                                        pcmPlayer.stop()
                                        dspEngine.release()
                                    } else {
                                        val (_, preamp) = HorusDspMath.computeSafePreampDb(selectedPreset.bandsDb, digitalGainDb)
                                        pcmPlayer.selectionMode = dspSelectionMode
                                        pcmPlayer.updateParameters(selectedPreset.bandsDb, preamp, digitalGainDb)
                                        pcmPlayer.startTestTone(440.0)
                                    }
                                }) { Text(if (pcmMetering.isPlaying) "Stop PCM Audio" else "Play Verified 440Hz PCM") }
                                Text(
                                    "Session: ${pcmMetering.audioSessionId} | Mode: ${pcmMetering.dspMode.name} | " +
                                        "In: ${"%.1f".format(pcmMetering.inputPeakDbfs)} dBFS | Out: ${"%.1f".format(pcmMetering.outputPeakDbfs)} dBFS | " +
                                        "GR: ${"%.2f".format(pcmMetering.gainReductionDb)} dB | Block DSP: ${"%.3f".format(pcmMetering.dspBlockProcessingMs)} ms",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                OutlinedButton(onClick = {
                                    val report = PhoneBenchmarkReport.fromDevice(
                                        dspConfig = appliedConfig,
                                        avSyncMedianMs = null,
                                        avSyncP95Ms = null,
                                        leftBattery = selectedDevice?.fastPair?.left?.levelPercent,
                                        rightBattery = selectedDevice?.fastPair?.right?.levelPercent,
                                        bleRssi = selectedDevice?.bleRssiDbm,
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
                                    Button(onClick = { multipointRepo.refreshObservedState(hasConnectPermission = hasBluetoothPermissions) }) { Text("Refresh Observed Link") }
                                    OutlinedButton(onClick = {
                                        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                    }) { Text("OS Bluetooth") }
                                }
                            }
                        }
                    }
                }

                HorusSection.DISCOVERY -> {
                    Button(onClick = { if (scanning) scanner.stopScan() else scanner.startScan() }, enabled = hasBluetoothPermissions) {
                        Text(if (scanning) "Stop Passive BLE Scan" else "Start Passive BLE Scan")
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(devices.values.toList(), key = { it.address }) { dev ->
                            val isSelected = dev.address == selectedAddress
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    selectedAddress = dev.address
                                    rssiHistory.clear()
                                },
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text("${dev.name} (${dev.address}) ${if (isSelected) "[SELECTED]" else ""}", style = MaterialTheme.typography.titleSmall)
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
