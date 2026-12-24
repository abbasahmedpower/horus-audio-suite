package com.horus.audiocompanion.bluetooth

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.horus.earbudscore.BatteryComponent
import com.horus.earbudscore.BatteryReading
import com.horus.earbudscore.DiscoveredGattProfile
import com.horus.earbudscore.GattCharacteristicObservation
import com.horus.earbudscore.StandardGattBatteryParser
import com.horus.earbudscore.StandardGattPnpParser
import com.horus.earbudscore.StandardGattReadStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AndroidReadOnlyBlePort(
    private val context: Context,
    private val address: String,
    private val timeoutMs: Long = 8_000L,
) : com.horus.audiocompanion.bluetooth.ReadOnlyBlePort {
    companion object {
        fun unavailable(reason: String): ReadOnlyBlePort = object : ReadOnlyBlePort {
            override suspend fun readCharacteristic(serviceUuid: UUID, characteristicUuid: UUID): Result<ByteArray> = Result.failure(IllegalStateException(reason))
        }
        val DEVICE_INFO = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
        val BATTERY = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val PNP_ID = UUID.fromString("00002a50-0000-1000-8000-00805f9b34fb")
        val BATTERY_LEVEL = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    }

    private fun requireConnectPermission() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("BLUETOOTH_CONNECT permission is required for read-only GATT discovery")
        }
    }

    override suspend fun readCharacteristic(serviceUuid: UUID, characteristicUuid: UUID): Result<ByteArray> = runCatching {
        requireConnectPermission()
        withContext(Dispatchers.Main.immediate) { withTimeout(timeoutMs) { session { gatt ->
            val characteristic = gatt.getService(serviceUuid)?.getCharacteristic(characteristicUuid)
                ?: throw NoSuchElementException("Characteristic $characteristicUuid unavailable")
            read(gatt, characteristic).also { bytes ->
                when (characteristicUuid) {
                    PNP_ID -> StandardGattPnpParser.parse(bytes)
                    BATTERY_LEVEL -> StandardGattBatteryParser.parse(bytes, BatteryComponent.UNKNOWN_COMPONENT, System.currentTimeMillis())
                }
            }
        } } }
    }.onFailure { if (it is SecurityException) Unit }

    suspend fun discoverProfile(): Result<DiscoveredGattProfile> = runCatching {
        requireConnectPermission()
        withContext(Dispatchers.Main.immediate) { withTimeout(timeoutMs) { session { gatt ->
            val services = gatt.services
            val observations = services.flatMap { service -> service.characteristics.map { c ->
                GattCharacteristicObservation(service.uuid.toString(), c.uuid.toString(), c.properties, c.descriptors.map(BluetoothGattDescriptor::getUuid).map(UUID::toString))
            } }
            val pnpChar = services.firstOrNull { it.uuid == DEVICE_INFO }?.getCharacteristic(PNP_ID)
            val batteryChar = services.firstOrNull { it.uuid == BATTERY }?.getCharacteristic(BATTERY_LEVEL)
            val pnpBytes = pnpChar?.let { read(gatt, it) }
            val batteryBytes = batteryChar?.let { read(gatt, it) }
            val pnp = StandardGattPnpParser.parse(pnpBytes)
            val battery = StandardGattBatteryParser.parse(batteryBytes, BatteryComponent.UNKNOWN_COMPONENT, System.currentTimeMillis())
            DiscoveredGattProfile(services.map(BluetoothGattService::getUuid).map(UUID::toString).sorted(), observations.sortedBy { it.characteristicUuid }, pnp, when { pnpChar == null -> StandardGattReadStatus.UNSUPPORTED; pnp == null -> StandardGattReadStatus.READ_FAILED; else -> StandardGattReadStatus.PRESENT }, battery, when { batteryChar == null -> StandardGattReadStatus.UNSUPPORTED; battery.isNumericAvailable -> StandardGattReadStatus.PRESENT; else -> StandardGattReadStatus.READ_FAILED })
        } } }
    }.onFailure { if (it is SecurityException) Unit }

    private suspend fun <T> session(block: suspend (BluetoothGatt) -> T): T = suspendCancellableCoroutine { continuation ->
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: run { continuation.resumeWithException(IllegalStateException("Bluetooth unavailable")); return@suspendCancellableCoroutine }
        val device = adapter.getRemoteDevice(address)
        var gatt: BluetoothGatt? = null
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothGatt.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    runCatching { if (!g.discoverServices()) throw IllegalStateException("discoverServices rejected") }.onFailure { continuation.resumeWithException(it) }
                } else if (newState == BluetoothGatt.STATE_DISCONNECTED) continuation.resumeWithException(IllegalStateException("GATT connection failed: $status"))
            }
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { if (status != BluetoothGatt.GATT_SUCCESS) continuation.resumeWithException(IllegalStateException("Service discovery failed: $status")) else scopeBlock(g, block, continuation) }
            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { pendingRead?.resume(status, c.value) }
        }
        try { gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) } catch (e: SecurityException) { continuation.resumeWithException(e) }
        continuation.invokeOnCancellation { runCatching { gatt?.disconnect(); gatt?.close() } }
    }

    private var pendingRead: ReadContinuation? = null
    private suspend fun read(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic): ByteArray = suspendCancellableCoroutine { cont ->
        pendingRead = ReadContinuation(cont)
        try { if (!gatt.readCharacteristic(characteristic)) cont.resumeWithException(IllegalStateException("readCharacteristic rejected")) }
        catch (e: SecurityException) { cont.resumeWithException(e) }
    }.also { pendingRead = null }

    private fun <T> scopeBlock(gatt: BluetoothGatt, block: suspend (BluetoothGatt) -> T, continuation: kotlin.coroutines.Continuation<T>) {
        kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate).launch {
            try { runCatching { block(gatt) }.onSuccess { continuation.resume(it) }.onFailure { continuation.resumeWithException(it) } }
            finally { runCatching { gatt.disconnect(); gatt.close() } }
        }
    }
    private class ReadContinuation(private val c: kotlin.coroutines.Continuation<ByteArray>) { fun resume(status: Int, value: ByteArray?) { if (status == BluetoothGatt.GATT_SUCCESS && value != null) c.resume(value) else c.resumeWithException(IllegalStateException("GATT characteristic read failed: $status")) } }
}
