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
import android.os.Build
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.engine.HorusLog
import com.horus.earbudscore.BatteryComponent
import com.horus.earbudscore.DiscoveredGattProfile
import com.horus.earbudscore.GattCharacteristicObservation
import com.horus.earbudscore.StandardGattBatteryParser
import com.horus.earbudscore.StandardGattPnpParser
import com.horus.earbudscore.StandardGattReadStatus
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Pure-JVM single-shot gate ensuring a GATT continuation or close operation fires at most once,
 * preventing `IllegalStateException: Already resumed` when disconnect and discovery race.
 */
internal class SingleShotGattGate {
    private val claimed = AtomicBoolean(false)

    fun tryClaim(action: () -> Unit): Boolean {
        if (!claimed.compareAndSet(false, true)) return false
        action()
        return true
    }
}

/**
 * Pure-JVM serialized BLE characteristic read coordinator.
 * - Serializes concurrent reads via [Mutex] so `pendingRead` can never be clobbered.
 * - Atomically swaps the pending continuation on callback completion or cancellation.
 * - Safely ignores duplicate callbacks (e.g., OEM Android 13+ edge cases).
 */
internal class BleCharacteristicReadSerializer {
    private val mutex = Mutex()
    private val pending = AtomicReference<CancellableContinuation<ByteArray>?>(null)

    fun hasPendingRead(): Boolean = pending.get() != null

    suspend fun executeRead(initiateRead: () -> Boolean): ByteArray = mutex.withLock {
        suspendCancellableCoroutine { cont ->
            pending.set(cont)
            cont.invokeOnCancellation {
                pending.compareAndSet(cont, null)
            }
            val started = try {
                initiateRead()
            } catch (se: SecurityException) {
                if (pending.compareAndSet(cont, null) && cont.isActive) {
                    cont.resumeWithException(se)
                }
                return@suspendCancellableCoroutine
            } catch (ise: IllegalStateException) {
                if (pending.compareAndSet(cont, null) && cont.isActive) {
                    cont.resumeWithException(ise)
                }
                return@suspendCancellableCoroutine
            }
            if (!started) {
                if (pending.compareAndSet(cont, null) && cont.isActive) {
                    cont.resumeWithException(IllegalStateException("readCharacteristic rejected"))
                }
            }
        }
    }

    fun complete(status: Int, value: ByteArray?) {
        val cont = pending.getAndSet(null) ?: return
        if (!cont.isActive) return
        if (status == BluetoothGatt.GATT_SUCCESS && value != null) {
            cont.resume(value)
        } else {
            cont.resumeWithException(IllegalStateException("GATT characteristic read failed: $status"))
        }
    }

    fun cancelPending(reason: String = "GATT session closed") {
        val cont = pending.getAndSet(null) ?: return
        if (cont.isActive) {
            cont.resumeWithException(IllegalStateException(reason))
        }
    }
}

/**
 * Pure-JVM idempotent CoroutineScope lifecycle holder supporting clean `start -> stop -> start`
 * cycles without leaking cancelled scopes or jobs.
 */
internal class BleLifecycleScopeHolder(
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val lock = Any()
    private var scope: CoroutineScope? = null

    fun isActive(): Boolean = synchronized(lock) {
        scope?.isActive == true
    }

    fun startIfNeeded(): CoroutineScope = synchronized(lock) {
        val current = scope
        if (current != null && current.isActive) {
            current
        } else {
            CoroutineScope(SupervisorJob() + dispatcher).also { scope = it }
        }
    }

    fun stop() {
        val toCancel = synchronized(lock) {
            val current = scope
            scope = null
            current
        }
        toCancel?.cancel()
    }
}

class AndroidReadOnlyBlePort(
    private val context: Context,
    private val address: String,
    private val timeoutMs: Long = 8_000L,
) : com.horus.audiocompanion.bluetooth.ReadOnlyBlePort {
    companion object {
        fun unavailable(reason: String): ReadOnlyBlePort = object : ReadOnlyBlePort {
            override suspend fun readCharacteristic(serviceUuid: UUID, characteristicUuid: UUID): Result<ByteArray> =
                Result.failure(IllegalStateException(reason))
        }
        val DEVICE_INFO: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
        val BATTERY: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val PNP_ID: UUID = UUID.fromString("00002a50-0000-1000-8000-00805f9b34fb")
        val BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    }

    private fun requireConnectPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("BLUETOOTH_CONNECT permission is required for read-only GATT discovery")
        }
    }

    private fun safeCloseGatt(gatt: BluetoothGatt?, closedGate: SingleShotGattGate) {
        if (gatt == null) return
        closedGate.tryClaim {
            try {
                gatt.disconnect()
            } catch (se: SecurityException) {
                HorusLog.log("AndroidReadOnlyBlePort", "GATT disconnect rejected: ${se.message}")
            }
            try {
                gatt.close()
            } catch (se: SecurityException) {
                HorusLog.log("AndroidReadOnlyBlePort", "GATT close rejected: ${se.message}")
            }
        }
    }

    private suspend fun <T> runReadOnlySession(block: suspend (BluetoothGatt, BleCharacteristicReadSerializer) -> T): Result<T> {
        return try {
            requireConnectPermission()
            val serializer = BleCharacteristicReadSerializer()
            val closedGate = SingleShotGattGate()
            val gattRef = AtomicReference<BluetoothGatt?>(null)
            var timedOut = false
            val value: T? = withContext(Dispatchers.Main.immediate) {
                try {
                    val timed = withTimeoutOrNull(timeoutMs) {
                        val gatt = connectAndDiscoverServices(serializer, closedGate, gattRef)
                        block(gatt, serializer)
                    }
                    if (timed == null) {
                        timedOut = true
                    }
                    timed
                } finally {
                    serializer.cancelPending("Read-only GATT session finished")
                    safeCloseGatt(gattRef.get(), closedGate)
                }
            }
            if (timedOut || value == null) {
                Result.failure(IllegalStateException("Read-only GATT session timed out after ${timeoutMs}ms"))
            } else {
                Result.success(value)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            Result.failure(se)
        } catch (ise: IllegalStateException) {
            Result.failure(ise)
        } catch (nsee: NoSuchElementException) {
            Result.failure(nsee)
        } catch (iae: IllegalArgumentException) {
            Result.failure(iae)
        }
    }

    override suspend fun readCharacteristic(serviceUuid: UUID, characteristicUuid: UUID): Result<ByteArray> =
        runReadOnlySession { gatt, serializer ->
            val characteristic = gatt.getService(serviceUuid)?.getCharacteristic(characteristicUuid)
                ?: throw NoSuchElementException("Characteristic $characteristicUuid unavailable")
            serializer.executeRead { gatt.readCharacteristic(characteristic) }.also { bytes ->
                when (characteristicUuid) {
                    PNP_ID -> StandardGattPnpParser.parse(bytes)
                    BATTERY_LEVEL -> StandardGattBatteryParser.parse(
                        bytes,
                        BatteryComponent.UNKNOWN_COMPONENT,
                        System.currentTimeMillis(),
                    )
                }
            }
        }

    suspend fun discoverProfile(): Result<DiscoveredGattProfile> =
        runReadOnlySession { gatt, serializer ->
            val services = gatt.services
            val observations = services.flatMap { service ->
                service.characteristics.map { c ->
                    GattCharacteristicObservation(
                        service.uuid.toString(),
                        c.uuid.toString(),
                        c.properties,
                        c.descriptors.map(BluetoothGattDescriptor::getUuid).map(UUID::toString),
                    )
                }
            }
            val pnpChar = services.firstOrNull { it.uuid == DEVICE_INFO }?.getCharacteristic(PNP_ID)
            val batteryChar = services.firstOrNull { it.uuid == BATTERY }?.getCharacteristic(BATTERY_LEVEL)
            val pnpBytes = pnpChar?.let { ch -> serializer.executeRead { gatt.readCharacteristic(ch) } }
            val batteryBytes = batteryChar?.let { ch -> serializer.executeRead { gatt.readCharacteristic(ch) } }
            val pnp = StandardGattPnpParser.parse(pnpBytes)
            val battery = StandardGattBatteryParser.parse(
                batteryBytes,
                BatteryComponent.UNKNOWN_COMPONENT,
                System.currentTimeMillis(),
            )
            DiscoveredGattProfile(
                services.map(BluetoothGattService::getUuid).map(UUID::toString).sorted(),
                observations.sortedBy { it.characteristicUuid },
                pnp,
                when {
                    pnpChar == null -> StandardGattReadStatus.UNSUPPORTED
                    pnp == null -> StandardGattReadStatus.READ_FAILED
                    else -> StandardGattReadStatus.PRESENT
                },
                battery,
                when {
                    batteryChar == null -> StandardGattReadStatus.UNSUPPORTED
                    battery.isNumericAvailable -> StandardGattReadStatus.PRESENT
                    else -> StandardGattReadStatus.READ_FAILED
                },
            )
        }

    private suspend fun connectAndDiscoverServices(
        serializer: BleCharacteristicReadSerializer,
        closedGate: SingleShotGattGate,
        gattRef: AtomicReference<BluetoothGatt?>,
    ): BluetoothGatt = suspendCancellableCoroutine { continuation ->
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: run {
            continuation.resumeWithException(IllegalStateException("Bluetooth unavailable"))
            return@suspendCancellableCoroutine
        }
        val device = adapter.getRemoteDevice(address)
        val resumeGate = SingleShotGattGate()

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                gattRef.compareAndSet(null, g)
                if (newState == BluetoothGatt.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    val discoverOk = try {
                        g.discoverServices()
                    } catch (se: SecurityException) {
                        safeCloseGatt(g, closedGate)
                        resumeGate.tryClaim {
                            if (continuation.isActive) continuation.resumeWithException(se)
                        }
                        return
                    }
                    if (!discoverOk) {
                        safeCloseGatt(g, closedGate)
                        resumeGate.tryClaim {
                            if (continuation.isActive) {
                                continuation.resumeWithException(IllegalStateException("discoverServices rejected"))
                            }
                        }
                    }
                } else if (newState == BluetoothGatt.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    serializer.cancelPending("GATT disconnected during read (status=$status)")
                    safeCloseGatt(g, closedGate)
                    resumeGate.tryClaim {
                        if (continuation.isActive) {
                            continuation.resumeWithException(IllegalStateException("GATT connection failed: $status"))
                        }
                    }
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    safeCloseGatt(g, closedGate)
                    resumeGate.tryClaim {
                        if (continuation.isActive) {
                            continuation.resumeWithException(IllegalStateException("Service discovery failed: $status"))
                        }
                    }
                } else {
                    resumeGate.tryClaim {
                        if (continuation.isActive) {
                            continuation.resume(g)
                        } else {
                            safeCloseGatt(g, closedGate)
                        }
                    }
                }
            }

            override fun onCharacteristicRead(
                g: BluetoothGatt,
                c: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int,
            ) {
                // Intentionally do NOT call super.onCharacteristicRead(...) to prevent double callback on Android 13+.
                serializer.complete(status, value)
            }

            @Deprecated("Deprecated in Android API 33")
            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(
                g: BluetoothGatt,
                c: BluetoothGattCharacteristic,
                status: Int,
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    serializer.complete(status, c.value)
                }
            }
        }

        val connected = try {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (se: SecurityException) {
            resumeGate.tryClaim {
                if (continuation.isActive) continuation.resumeWithException(se)
            }
            return@suspendCancellableCoroutine
        }
        if (connected == null) {
            resumeGate.tryClaim {
                if (continuation.isActive) {
                    continuation.resumeWithException(IllegalStateException("connectGatt returned null"))
                }
            }
            return@suspendCancellableCoroutine
        }
        gattRef.set(connected)

        continuation.invokeOnCancellation {
            serializer.cancelPending("GATT connection cancelled")
            safeCloseGatt(gattRef.get(), closedGate)
        }
    }
}
