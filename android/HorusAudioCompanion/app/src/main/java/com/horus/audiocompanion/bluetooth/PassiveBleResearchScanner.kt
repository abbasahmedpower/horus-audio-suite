package com.horus.audiocompanion.bluetooth

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.engine.HorusLog
import com.horus.earbudscore.AddressType
import com.horus.earbudscore.CanonicalCatalogDocument
import com.horus.earbudscore.DeviceIdentitySignals
import com.horus.earbudscore.IdentityMatchResult
import com.horus.earbudscore.PassiveBleAdvertisementRecord
import com.horus.earbudscore.PassiveResearchPrivacy
import com.horus.earbudscore.UnifiedDeviceIdentityEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class PassiveBleResearchScanner(
    private val context: Context,
    private val scope: CoroutineScope? = null,
    private val identifierSalt: String,
    private val onRecord: (PassiveBleAdvertisementRecord) -> Unit,
    private val onScanError: ((Int) -> Unit)? = null,
) {
    companion object {
        const val MAX_DURATION_MS = 15_000L
    }

    private val ownedScopeHolder = BleLifecycleScopeHolder(Dispatchers.Main.immediate)
    private val scanning = AtomicBoolean(false)
    @Volatile private var timeoutJob: Job? = null

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val record = result.scanRecord ?: return
            val address = try {
                result.device.address
            } catch (se: SecurityException) {
                HorusLog.log("PassiveBleScanner", "Address read rejected: ${se.message}")
                null
            } ?: return
            val services = record.serviceUuids.orEmpty().map { it.uuid.toString() }.sorted()
            val manufacturer = buildMap {
                for (i in 0 until record.manufacturerSpecificData.size()) {
                    put(record.manufacturerSpecificData.keyAt(i), record.manufacturerSpecificData.valueAt(i).clone())
                }
            }
            onRecord(
                PassiveBleAdvertisementRecord(
                    System.currentTimeMillis(),
                    PassiveResearchPrivacy.hashTransportIdentifier(address, identifierSalt),
                    result.rssi,
                    AddressType.UNKNOWN,
                    manufacturer,
                    services,
                    record.deviceName,
                ),
            )
        }

        override fun onScanFailed(errorCode: Int) {
            scanning.set(false)
            timeoutJob?.cancel()
            timeoutJob = null
            if (scope == null) ownedScopeHolder.stop()
            onScanError?.invoke(errorCode)
        }
    }

    fun isScanning(): Boolean = scanning.get()

    fun start(durationMs: Long = MAX_DURATION_MS): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return false
        val safeDuration = durationMs.coerceIn(1L, MAX_DURATION_MS)
        val activeScope = scope ?: ownedScopeHolder.startIfNeeded()

        if (!scanning.compareAndSet(false, true)) {
            timeoutJob?.cancel()
            timeoutJob = activeScope.launch {
                delay(safeDuration)
                stop()
            }
            return true
        }

        return try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            timeoutJob?.cancel()
            timeoutJob = activeScope.launch {
                delay(safeDuration)
                stop()
            }
            true
        } catch (se: SecurityException) {
            HorusLog.log("PassiveBleScanner", "startScan security failure: ${se.message}")
            scanning.set(false)
            if (scope == null) ownedScopeHolder.stop()
            false
        } catch (ise: IllegalStateException) {
            HorusLog.log("PassiveBleScanner", "startScan adapter state failure: ${ise.message}")
            scanning.set(false)
            if (scope == null) ownedScopeHolder.stop()
            false
        }
    }

    fun stop() {
        timeoutJob?.cancel()
        timeoutJob = null
        if (scanning.compareAndSet(true, false)) {
            try {
                context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(callback)
            } catch (se: SecurityException) {
                HorusLog.log("PassiveBleScanner", "stopScan permission revoked: ${se.message}")
            } catch (ise: IllegalStateException) {
                HorusLog.log("PassiveBleScanner", "stopScan adapter off: ${ise.message}")
            }
        }
        if (scope == null) {
            ownedScopeHolder.stop()
        }
    }

    fun release() {
        stop()
    }

    fun classify(record: PassiveBleAdvertisementRecord, catalog: CanonicalCatalogDocument): IdentityMatchResult =
        UnifiedDeviceIdentityEngine.match(
            DeviceIdentitySignals(
                advertisedName = record.localName,
                manufacturerIds = record.manufacturerData.keys,
            ),
            catalog,
        )
}
