package com.horus.audiocompanion.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.BluetoothMacMasker
import com.horus.audiocompanion.ui.components.LiveWaveformChart
import com.horus.audiocompanion.ui.theme.SemanticColors
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.viewmodel.HorusDashboardUiState

@Composable
fun DashboardScreen(
    state: HorusDashboardUiState,
    signalHistoryState: State<FloatArray>,
    onToggleBgMonitoring: (Boolean) -> Unit,
    onToggleCrashReporting: (Boolean) -> Unit,
) {
    val dev = state.selectedDevice
    val leftPct = dev?.fastPair?.left?.levelPercent
    val rightPct = dev?.fastPair?.right?.levelPercent
    val rssiVal = dev?.bleRssiDbm

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Hero Card: Dual Circular Battery Gauges + BLE RSSI Ring
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = dev?.let { "${it.name} (${BluetoothMacMasker.mask(it.address)})" } ?: stringResource(R.string.selected_device_none),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (dev == null && state.isScanning) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "Scanning for Redmi Buds 4 Lite BLE beacons" },
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    CircularMetricGauge("L", leftPct?.let { it / 100f } ?: 0f, leftPct?.let { "$it%" } ?: "N/A", stringResource(R.string.dash_left_battery_cd))
                    CircularMetricGauge("R", rightPct?.let { it / 100f } ?: 0f, rightPct?.let { "$it%" } ?: "N/A", stringResource(R.string.dash_right_battery_cd))
                    val rssiFrac = rssiVal?.let { ((it + 100).coerceIn(0, 60)) / 60f } ?: 0f
                    CircularMetricGauge("RSSI", rssiFrac, rssiVal?.let { "$it dBm" } ?: "N/A", stringResource(R.string.dash_ble_rssi_cd))
                }
                Text(
                    stringResource(R.string.dash_eta_fmt, state.leftEta.text, state.leftEta.confidence.toString(), state.rightEta.text),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    stringResource(
                        R.string.dash_freshness_fmt,
                        dev?.batteryStatus?.name ?: "UNAVAILABLE",
                        (dev?.rssiFresh ?: false).toString(),
                        "UPDATE_METHOD_NOT_AVAILABLE",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.rssi_chart_title), style = MaterialTheme.typography.titleSmall)
                if (signalHistoryState.value.isEmpty()) {
                    Text(stringResource(R.string.rssi_chart_empty), style = MaterialTheme.typography.bodySmall)
                } else {
                    LiveWaveformChart(signalHistory = signalHistoryState)
                }
                Text("${state.connectionRisk.status} • ${state.connectionRisk.recommendation}", style = MaterialTheme.typography.bodySmall)
            }
        }

        ToggleRowCard(stringResource(R.string.bg_monitoring_title), stringResource(R.string.bg_monitoring_desc), state.backgroundMonitoringActive, onToggleBgMonitoring)
        ToggleRowCard(stringResource(R.string.crash_opt_in_title), stringResource(R.string.crash_opt_in_desc), state.optInCrashReporting, onToggleCrashReporting)
    }
}

@Composable
private fun CircularMetricGauge(label: String, fraction: Float, valueText: String, a11yDesc: String) {
    val ringColor = when {
        fraction <= 0f -> SemanticColors.Degraded
        fraction < 0.25f -> SemanticColors.Poor
        else -> SemanticColors.Excellent
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.semantics { contentDescription = "$a11yDesc: $valueText" },
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(72.dp)) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawArc(ringColor.copy(alpha = 0.2f), 0f, 360f, false, style = Stroke(8f, cap = StrokeCap.Round))
                drawArc(ringColor, -90f, 360f * fraction.coerceIn(0f, 1f), false, style = Stroke(8f, cap = StrokeCap.Round))
            }
            Text(valueText, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ToggleRowCard(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
            HorusSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                contentDescriptionLabel = title,
            )
        }
    }
}
