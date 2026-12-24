package com.horus.audiocompanion.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.glance.appwidget.updateAll
import com.horus.audiocompanion.data.AuthoritativeDeviceRepository
import com.horus.audiocompanion.widget.HorusBudsWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

enum class BatteryFreshnessStatus {
    FRESH,
    STALE,
    UNAVAILABLE,
}

enum class ScanStartOutcome {
    STARTED,
    ALREADY_RUNNING,
    THROTTLED,
    PERMISSION_DENIED,
    BLUETOOTH_DISABLED,
    UNAVAILABLE,
}

@Immutable
data class BleDeviceTelemetry(
    val address: String,
    val name: String,
    val bleRssiDbm: Int,
    val smoothedRssiDbm: Float,
    val rssiFresh: Boolean,
    val lastAdvertisementElapsedMs: Long,
    val lastRssiUpdateElapsedMs: Long,
    val lastBatteryUpdateElapsedMs: Long?,
    val batteryStatus: BatteryFreshnessStatus,
    val batterySource: String,
    val batteryConfidence: String,
    val fastPair: FastPairPayload?,
    val identity: IdentityAssessment = IdentityAssessment(
        confidence = IdentityConfidence.UNKNOWN_BLUETOOTH_DEVICE,
        displayTitle = name,
        modelNumber = null,
        reasons = emptyList(),
    ),
)

object BleScannerPolicy {
    fun shouldThrottleScan(
        recentScanStartsMs: ArrayDeque<Long>,
        nowMs: Long,
        windowMs: Long = 30_000L,
        maxAllowedInWindow: Int = 4,
    ): Boolean {
        while (recentScanStartsMs.isNotEmpty() && (nowMs - recentScanStartsMs.first()) > windowMs) {
            recentScanStartsMs.removeFirst()
        }
        return recentScanStartsMs.size >= maxAllowedInWindow
    }

    fun evictOldestIfFull(
        devices: MutableMap<String, BleDeviceTelemetry>,
        incomingAddress: String,
        maxTrackedDevices: Int = 50,
    ): String? {
        if (devices.size >= maxTrackedDevices && !devices.containsKey(incomingAddress)) {
            val oldestKey = devices.entries.minByOrNull { it.value.lastAdvertisementElapsedMs }?.key
            if (oldestKey != null) {
                devices.remove(oldestKey)
                return oldestKey
            }
        }
        return null
    }

    fun computeEmaRssi(prevSmoothed: Float?, newRssi: Int, alpha: Float = 0.3f): Float {
        return if (prevSmoothed != null) {
            alpha * newRssi + (1f - alpha) * prevSmoothed
        } else {
            newRssi.toFloat()
        }
    }

    fun computeBatteryFreshness(
        batteryTsElapsedMs: Long?,
        nowElapsedMs: Long,
        staleThresholdMs: Long,
    ): BatteryFreshnessStatus = when {
        batteryTsElapsedMs == null -> BatteryFreshnessStatus.UNAVAILABLE
        (nowElapsedMs - batteryTsElapsedMs) > staleThresholdMs -> BatteryFreshnessStatus.STALE
        else -> BatteryFreshnessStatus.FRESH
    }
}

/**
 * Thread-safe passive BLE scanner with:
 * - Android 5-scans/30s throttle guard
 * - Structured Coroutine timeout (no raw Handler leaks)
 * - BluetoothAdapter ACTION_STATE_CHANGED receiver
 * - Bounded LRU eviction + EMA RSSI smoothing
 */
class BleScannerManager(
    private val context: Context,
    private val authoritativeRepo: AuthoritativeDeviceRepository? = null,
) {
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = btManager?.adapter
    private val fastPairParcelUuid = ParcelUuid(UUID.fromString(FastPairDecoder.FAST_PAIR_SERVICE_UUID))
    @Volatile
    private var lastWidgetUpdateElapsedMs: Long = 0L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateMutex = Mutex()
    private var timeoutJob: Job? = null
    private val recentScanStartsMs = ArrayDeque<Long>()

    private val _devices = MutableStateFlow<Map<String, BleDeviceTelemetry>>(emptyMap())
    val devices: StateFlow<Map<String, BleDeviceTelemetry>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _scanError = MutableStateFlow<String?>(null)
    val scanError: StateFlow<String?> = _scanError.asStateFlow()

    private val maxTrackedDevices = 50
    private var currentScanMode = ScanSettings.SCAN_MODE_LOW_POWER
    private var receiverRegistered = false

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                    stopScan()
                    _scanError.value = "Bluetooth adapter turned off"
                }
            }
        }
    }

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
        scope.launch {
            stateMutex.withLock {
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
            val mfgData = result.scanRecord?.manufacturerSpecificData
            val mfgIds = mutableSetOf<Int>()
            var appleBytes: ByteArray? = null
            if (mfgData != null) {
                for (i in 0 until mfgData.size()) {
                    val key = mfgData.keyAt(i)
                    mfgIds.add(key)
                    if (key == AppleContinuityDecoder.APPLE_MANUFACTURER_ID) {
                        appleBytes = mfgData.valueAt(i)
                    }
                }
            }
            val appleDecoded = appleBytes?.let { AppleContinuityDecoder.decode(it) }
                ?.takeIf { it.status == AppleContinuityStatus.SUCCESS }
            val identity = DeviceIdentityEvaluator.assess(
                deviceName = result.scanRecord?.deviceName ?: appleDecoded?.modelName,
                hasFastPairServiceUuid = svcBytes != null,
                fastPairModelIdHex = decoded?.modelIdHex,
                manufacturerIds = mfgIds,
            )

            scope.launch {
                stateMutex.withLock {
                    val current = _devices.value.toMutableMap()
                    BleScannerPolicy.evictOldestIfFull(current, addr, maxTrackedDevices)

                    val prev = current[addr]
                    val smoothed = BleScannerPolicy.computeEmaRssi(prev?.smoothedRssiDbm, result.rssi)

                    val fastPairValid = decoded?.status == FastPairParseStatus.SUCCESS &&
                        (
                            decoded.left?.isAvailable == true ||
                                decoded.right?.isAvailable == true ||
                                decoded.caseSlot?.isAvailable == true
                            )
                    val appleValid = appleDecoded != null &&
                        (
                            appleDecoded.left?.isAvailable == true ||
                                appleDecoded.right?.isAvailable == true ||
                                appleDecoded.caseSlot?.isAvailable == true
                            )
                    val hasValidBattery = fastPairValid || appleValid

                    val batteryTs = if (hasValidBattery) nowElapsed else prev?.lastBatteryUpdateElapsedMs
                    val freshness = BleScannerPolicy.computeBatteryFreshness(
                        batteryTs,
                        nowElapsed,
                        batteryStaleThresholdMs(),
                    )
                    val resolvedSource = when {
                        fastPairValid -> "Fast Pair 0xFE2C"
                        appleValid -> "Apple Continuity 0x004C"
                        else -> prev?.batterySource ?: "None"
                    }
                    val resolvedLeft = when {
                        fastPairValid -> decoded?.left
                        appleValid -> appleDecoded?.left
                        else -> null
                    }
                    val resolvedRight = when {
                        fastPairValid -> decoded?.right
                        appleValid -> appleDecoded?.right
                        else -> null
                    }
                    val resolvedCase = when {
                        fastPairValid -> decoded?.caseSlot
                        appleValid -> appleDecoded?.caseSlot
                        else -> null
                    }
                    val resolvedLid = when {
                        fastPairValid -> decoded?.lidEvent ?: LidEventState.UNKNOWN
                        appleValid -> appleDecoded?.lidEvent ?: LidEventState.UNKNOWN
                        else -> LidEventState.UNKNOWN
                    }

                    current[addr] = BleDeviceTelemetry(
                        address = addr,
                        name = appleDecoded?.modelName ?: name,
                        bleRssiDbm = result.rssi,
                        smoothedRssiDbm = smoothed,
                        rssiFresh = true,
                        lastAdvertisementElapsedMs = nowElapsed,
                        lastRssiUpdateElapsedMs = nowElapsed,
                        lastBatteryUpdateElapsedMs = batteryTs,
                        batteryStatus = freshness,
                        batterySource = resolvedSource,
                        batteryConfidence = if (hasValidBattery) "Observed" else "Not Verified",
                        fastPair = if (fastPairValid) decoded else prev?.fastPair,
                        identity = identity,
                    )
                    _devices.value = current

                    val isRedmi = identity.confidence == IdentityConfidence.CONFIRMED_REDMI_BUDS_4_LITE ||
                        identity.confidence == IdentityConfidence.PROBABLE_REDMI_BUDS_4_LITE
                    if (hasValidBattery || isRedmi) {
                        val nowWallMs = System.currentTimeMillis()
                        authoritativeRepo?.updateSnapshot { snap ->
                            val sameOrUnbound = snap.deviceAddress == null || snap.deviceAddress == addr
                            if (!sameOrUnbound && !isRedmi) {
                                // Never let an unknown/unrelated device overwrite a confirmed device's stored battery
                                snap
                            } else {
                                val nextConn = if (isRedmi) HorusConnectionState.IDENTIFIED else HorusConnectionState.DISCOVERED
                                snap.copy(
                                    deviceAddress = addr,
                                    deviceName = appleDecoded?.modelName ?: identity.displayTitle,
                                    modelNumber = identity.modelNumber ?: appleDecoded?.modelIdHex ?: if (sameOrUnbound) snap.modelNumber else null,
                                    fastPairModelIdHex = decoded?.modelIdHex ?: if (sameOrUnbound) snap.fastPairModelIdHex else null,
                                    identityConfidence = identity.confidence,
                                    connectionState = nextConn,
                                    leftPercent = resolvedLeft?.levelPercent ?: if (sameOrUnbound) snap.leftPercent else null,
                                    leftCharging = resolvedLeft?.charging ?: if (sameOrUnbound) snap.leftCharging else false,
                                    rightPercent = resolvedRight?.levelPercent ?: if (sameOrUnbound) snap.rightPercent else null,
                                    rightCharging = resolvedRight?.charging ?: if (sameOrUnbound) snap.rightCharging else false,
                                    casePercent = resolvedCase?.levelPercent ?: if (sameOrUnbound) snap.casePercent else null,
                                    caseCharging = resolvedCase?.charging ?: if (sameOrUnbound) snap.caseCharging else false,
                                    lidEvent = if (hasValidBattery) resolvedLid else if (sameOrUnbound) snap.lidEvent else LidEventState.UNKNOWN,
                                    freshness = freshness,
                                    batterySource = if (hasValidBattery) resolvedSource else snap.batterySource,
                                    batteryTelemetrySource = when {
                                        fastPairValid -> TelemetrySource.FAST_PAIR_ADVERTISEMENT
                                        appleValid -> TelemetrySource.VENDOR_PROTOCOL
                                        else -> snap.batteryTelemetrySource
                                    },
                                    lastUpdatedEpochMs = if (hasValidBattery) nowWallMs else snap.lastUpdatedEpochMs,
                                    lastError = null,
                                )
                            }
                        }
                        if (nowElapsed - lastWidgetUpdateElapsedMs > 15_000L) {
                            lastWidgetUpdateElapsedMs = nowElapsed
                            runCatching { HorusBudsWidget().updateAll(context) }
                        }
                    }
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            _isScanning.value = false
            _scanError.value = "BLE Scan failed (code $errorCode); backing off."
        }
    }

    fun startScan(timeoutMs: Long = 30_000L, scanMode: Int = ScanSettings.SCAN_MODE_LOW_POWER) {
        startScanWithOutcome(timeoutMs, scanMode)
    }

    @SuppressLint("MissingPermission")
    fun startScanWithOutcome(
        timeoutMs: Long = 30_000L,
        scanMode: Int = ScanSettings.SCAN_MODE_LOW_POWER,
    ): ScanStartOutcome {
        if (!hasScanPermission()) {
            _scanError.value = "Missing Bluetooth scan permission"
            authoritativeRepo?.updateSnapshot {
                it.copy(
                    connectionState = HorusConnectionState.PERMISSION_REQUIRED,
                    lastError = "Bluetooth permission required",
                )
            }
            return ScanStartOutcome.PERMISSION_DENIED
        }
        if (!isBluetoothEnabled()) {
            _scanError.value = "Bluetooth adapter is disabled"
            authoritativeRepo?.updateSnapshot {
                it.copy(
                    connectionState = HorusConnectionState.BLUETOOTH_DISABLED,
                    lastError = "Bluetooth is turned off",
                )
            }
            return ScanStartOutcome.BLUETOOTH_DISABLED
        }
        val scanner = adapter?.bluetoothLeScanner ?: run {
            _scanError.value = "BLE Scanner unavailable"
            return ScanStartOutcome.UNAVAILABLE
        }
        if (_isScanning.value) return ScanStartOutcome.ALREADY_RUNNING

        // Android 5-scans-per-30-seconds throttle guard
        val now = SystemClock.elapsedRealtime()
        if (BleScannerPolicy.shouldThrottleScan(recentScanStartsMs, now)) {
            _scanError.value = "BLE scan throttled to protect Android 5-per-30s quota; retry shortly."
            return ScanStartOutcome.THROTTLED
        }

        return try {
            if (!receiverRegistered) {
                context.registerReceiver(btStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
                receiverRegistered = true
            }
            currentScanMode = scanMode
            val fastPairFilter = ScanFilter.Builder()
                .setServiceData(fastPairParcelUuid, byteArrayOf(), byteArrayOf())
                .build()
            val appleContinuityFilter = ScanFilter.Builder()
                .setManufacturerData(AppleContinuityDecoder.APPLE_MANUFACTURER_ID, byteArrayOf())
                .build()
            val settings = ScanSettings.Builder().setScanMode(scanMode).build()
            _scanError.value = null
            scanner.startScan(listOf(fastPairFilter, appleContinuityFilter), settings, callback)
            recentScanStartsMs.addLast(now)
            _isScanning.value = true

            timeoutJob?.cancel()
            timeoutJob = scope.launch {
                delay(timeoutMs)
                stopScan()
            }
            ScanStartOutcome.STARTED
        } catch (se: SecurityException) {
            _isScanning.value = false
            _scanError.value = "SecurityException: ${se.message}"
            ScanStartOutcome.PERMISSION_DENIED
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        timeoutJob?.cancel()
        timeoutJob = null
        if (_isScanning.value) {
            try {
                adapter?.bluetoothLeScanner?.stopScan(callback)
            } catch (_: SecurityException) {
            }
            _isScanning.value = false
        }
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(btStateReceiver)
            } catch (_: IllegalArgumentException) {
            }
            receiverRegistered = false
        }
    }
}
