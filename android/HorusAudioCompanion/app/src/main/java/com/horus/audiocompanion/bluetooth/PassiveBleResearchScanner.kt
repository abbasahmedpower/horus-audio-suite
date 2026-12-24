package com.horus.audiocompanion.bluetooth

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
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

class PassiveBleResearchScanner(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Main.immediate),
    private val identifierSalt: String,
    private val onRecord: (PassiveBleAdvertisementRecord) -> Unit,
) {
    companion object { const val MAX_DURATION_MS = 15_000L }
    private var timeoutJob: Job? = null
    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val record = result.scanRecord ?: return
            val address = runCatching { result.device.address }.getOrNull() ?: return
            val services = record.serviceUuids.orEmpty().map { it.uuid.toString() }.sorted()
            val manufacturer = buildMap {
                for (i in 0 until record.manufacturerSpecificData.size()) {
                    put(record.manufacturerSpecificData.keyAt(i), record.manufacturerSpecificData.valueAt(i).clone())
                }
            }
            onRecord(PassiveBleAdvertisementRecord(System.currentTimeMillis(), PassiveResearchPrivacy.hashTransportIdentifier(address, identifierSalt), result.rssi, AddressType.UNKNOWN, manufacturer, services, record.deviceName))
        }
    }

    fun start(durationMs: Long = MAX_DURATION_MS): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) return false
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return false
        return try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            timeoutJob?.cancel()
            timeoutJob = scope.launch { delay(durationMs.coerceIn(1L, MAX_DURATION_MS)); stop() }
            true
        } catch (_: SecurityException) { false }
    }

    fun stop() {
        timeoutJob?.cancel()
        timeoutJob = null
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(callback) }
    }

    fun classify(record: PassiveBleAdvertisementRecord, catalog: CanonicalCatalogDocument): IdentityMatchResult =
        UnifiedDeviceIdentityEngine.match(DeviceIdentitySignals(advertisedName = record.localName, manufacturerIds = record.manufacturerData.keys), catalog)
}
