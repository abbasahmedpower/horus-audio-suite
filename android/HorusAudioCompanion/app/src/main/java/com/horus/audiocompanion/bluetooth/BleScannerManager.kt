package com.horus.audiocompanion.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

enum class BatteryFreshnessStatus {
    FRESH,
    STALE,
    UNAVAILABLE,
}

data class BleDeviceTelemetry(
    val address: String,
    val name: String,
    val bleRssiDbm: Int,
    val rssiFresh: Boolean,
    val lastAdvertisementElapsedMs: Long,
    val lastRssiUpdateElapsedMs: Long,
    val lastBatteryUpdateElapsedMs: Long?,
    val batteryStatus: BatteryFreshnessStatus,
    val batterySource: String,
    val batteryConfidence: String,
    val fastPair: FastPairPayload?,
)

class BleScannerManager(private val context: Context) {
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = btManager?.adapter
    private val fastPairParcelUuid = ParcelUuid(UUID.fromString(FastPairDecoder.FAST_PAIR_SERVICE_UUID))
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeoutRunnable = Runnable { stopScan() }

    private val _devices = MutableStateFlow<Map<String, BleDeviceTelemetry>>(emptyMap())
    val devices: StateFlow<Map<String, BleDeviceTelemetry>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _scanError = MutableStateFlow<String?>(null)
    val scanError: StateFlow<String?> = _scanError.asStateFlow()

    private val maxTrackedDevices = 50
    private var currentScanMode = ScanSettings.SCAN_MODE_LOW_POWER

    /** Battery staleness threshold coupled to active scan mode (LOW_POWER beacons arrive less often). */
    private fun batteryStaleThresholdMs(): Long = when (currentScanMode) {
        ScanSettings.SCAN_MODE_LOW_POWER -> 180_000L
        else -> 60_000L
    }

    private fun rssiStaleThresholdMs(): Long = 30_000L

    fun hasScanPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Manifest.permission.BLUETOOTH_SCAN
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    fun refreshFreshness(nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        val batThresh = batteryStaleThresholdMs()
        val rssiThresh = rssiStaleThresholdMs()
        _devices.update { map ->
            map.mapValues { (_, dev) ->
                val batTs = dev.lastBatteryUpdateElapsedMs
                val batStatus = when {
                    batTs == null -> BatteryFreshnessStatus.UNAVAILABLE
                    (nowElapsedMs - batTs) > batThresh -> BatteryFreshnessStatus.STALE
                    else -> BatteryFreshnessStatus.FRESH
                }
                val rssiFresh = (nowElapsedMs - dev.lastRssiUpdateElapsedMs) <= rssiThresh
                dev.copy(batteryStatus = batStatus, rssiFresh = rssiFresh)
            }
        }
    }

    private val callback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val addr = dev.address ?: return
            val nowElapsed = SystemClock.elapsedRealtime()
            val name = result.scanRecord?.deviceName ?: "Unknown ($addr)"
            val svcBytes = result.scanRecord?.getServiceData(fastPairParcelUuid)
            val decoded = svcBytes?.let { FastPairDecoder.decode(it) }

            val current = _devices.value.toMutableMap()
            // Evict oldest stale advertiser when map reaches capacity
            if (current.size >= maxTrackedDevices && !current.containsKey(addr)) {
                val oldestKey = current.entries.minByOrNull { it.value.lastAdvertisementElapsedMs }?.key
                if (oldestKey != null) current.remove(oldestKey)
            }

            val prev = current[addr]
            val hasValidBattery = decoded?.status == FastPairParseStatus.SUCCESS &&
                (decoded.left?.isAvailable == true || decoded.right?.isAvailable == true)

            val batteryTs = if (hasValidBattery) nowElapsed else prev?.lastBatteryUpdateElapsedMs
            val freshness = when {
                batteryTs == null -> BatteryFreshnessStatus.UNAVAILABLE
                (nowElapsed - batteryTs) > batteryStaleThresholdMs() -> BatteryFreshnessStatus.STALE
                else -> BatteryFreshnessStatus.FRESH
            }

            current[addr] = BleDeviceTelemetry(
                address = addr,
                name = name,
                bleRssiDbm = result.rssi,
                rssiFresh = true,
                lastAdvertisementElapsedMs = nowElapsed,
                lastRssiUpdateElapsedMs = nowElapsed,
                lastBatteryUpdateElapsedMs = batteryTs,
                batteryStatus = freshness,
                batterySource = if (hasValidBattery) "Fast Pair 0xFE2C" else prev?.batterySource ?: "None",
                batteryConfidence = if (hasValidBattery) "Observed" else "Not Verified",
                fastPair = if (hasValidBattery) decoded else prev?.fastPair,
            )
            _devices.value = current
        }

        override fun onScanFailed(errorCode: Int) {
            _isScanning.value = false
            _scanError.value = "BLE Scan failed with error code $errorCode"
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan(timeoutMs: Long = 30_000L, scanMode: Int = ScanSettings.SCAN_MODE_LOW_POWER) {
        if (!hasScanPermission()) {
            _scanError.value = "Missing Bluetooth scan permission"
            return
        }
        if (!isBluetoothEnabled()) {
            _scanError.value = "Bluetooth adapter is disabled"
            return
        }
        val scanner = adapter?.bluetoothLeScanner ?: run {
            _scanError.value = "BLE Scanner unavailable"
            return
        }
        if (_isScanning.value) return

        try {
            currentScanMode = scanMode
            // Explicit UUID + zero mask so Android matches any 0xFE2C Fast Pair service data payload
            val filter = ScanFilter.Builder()
                .setServiceData(fastPairParcelUuid, byteArrayOf(), byteArrayOf())
                .build()
            val settings = ScanSettings.Builder().setScanMode(scanMode).build()
            _scanError.value = null
            scanner.startScan(listOf(filter), settings, callback)
            _isScanning.value = true
            mainHandler.removeCallbacks(timeoutRunnable)
            mainHandler.postDelayed(timeoutRunnable, timeoutMs)
        } catch (se: SecurityException) {
            _isScanning.value = false
            _scanError.value = "SecurityException: ${se.message}"
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        mainHandler.removeCallbacks(timeoutRunnable)
        if (!_isScanning.value) return
        try {
            adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (_: SecurityException) {
        }
        _isScanning.value = false
    }
}
