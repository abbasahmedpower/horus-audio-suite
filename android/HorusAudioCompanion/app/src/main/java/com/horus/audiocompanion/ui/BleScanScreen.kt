package com.horus.audiocompanion.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.BleDeviceTelemetry

@Composable
fun BleScanScreen(
    devices: List<BleDeviceTelemetry>,
    selectedAddress: String?,
    isScanning: Boolean,
    hasBluetoothPermissions: Boolean,
    onToggleScan: () -> Unit,
    onSelectDevice: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = onToggleScan, enabled = hasBluetoothPermissions) {
            Text(stringResource(if (isScanning) R.string.ble_stop_scan else R.string.ble_start_scan))
        }
        if (devices.isEmpty()) {
            Text(stringResource(R.string.rssi_chart_empty), style = MaterialTheme.typography.bodySmall)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(devices, key = { it.address }) { dev ->
                    val isSelected = dev.address == selectedAddress
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onSelectDevice(dev.address) },
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("${dev.name} (${dev.address}) ${if (isSelected) "[SELECTED]" else ""}", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "BLE RSSI: ${dev.bleRssiDbm} dBm (Fresh=${dev.rssiFresh}) | Battery: ${dev.batteryStatus.name} | 0xFE2C: ${dev.fastPair?.rawHex ?: "N/A"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}
