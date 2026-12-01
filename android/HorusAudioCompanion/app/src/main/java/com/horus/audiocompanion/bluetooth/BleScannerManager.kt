package com.horus.audiocompanion.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class BleDeviceTelemetry(
    val address: String,
    val name: String,
    val bleRssiDbm: Int,
    val lastUpdatedMs: Long,
    val fastPair: FastPairPayload?,
)

class BleScannerManager(context: Context) {
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = btManager?.adapter
    private val fastPairParcelUuid = ParcelUuid(UUID.fromString(FastPairDecoder.FAST_PAIR_SERVICE_UUID))

    private val _devices = MutableStateFlow<Map<String, BleDeviceTelemetry>>(emptyMap())
    val devices: StateFlow<Map<String, BleDeviceTelemetry>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    private val callback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val addr = dev.address ?: return
            val name = result.scanRecord?.deviceName ?: dev.name ?: "Unknown"
            val svcBytes = result.scanRecord?.getServiceData(fastPairParcelUuid)
            val decoded = svcBytes?.let { FastPairDecoder.decode(it) }

            val current = _devices.value.toMutableMap()
            current[addr] = BleDeviceTelemetry(
                address = addr,
                name = name,
                bleRssiDbm = result.rssi,
                lastUpdatedMs = System.currentTimeMillis(),
                fastPair = decoded ?: current[addr]?.fastPair,
            )
            _devices.value = current
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan() {
        val scanner = adapter?.bluetoothLeScanner ?: return
        if (_isScanning.value) return
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .build()
        scanner.startScan(null, settings, callback)
        _isScanning.value = true
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        if (!_isScanning.value) return
        adapter?.bluetoothLeScanner?.stopScan(callback)
        _isScanning.value = false
    }
}
