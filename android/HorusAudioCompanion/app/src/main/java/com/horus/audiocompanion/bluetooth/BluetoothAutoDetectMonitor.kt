package com.horus.audiocompanion.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.data.AuthoritativeDeviceRepository
import com.horus.audiocompanion.engine.HorusLog
import kotlinx.coroutines.Dispatchers

/**
 * Masks Bluetooth MAC addresses before writing to diagnostics/logs (`XX:XX:XX:XX:6B:DE`).
 */
object BluetoothMacMasker {
    fun mask(mac: String?): String {
        if (mac.isNullOrBlank()) return "NONE"
        val parts = mac.trim().uppercase().replace('-', ':').split(':')
        if (parts.size != 6 || parts.any { it.length != 2 }) return "REDACTED_MAC"
        return "XX:XX:XX:XX:${parts[4]}:${parts[5]}"
    }
}

/**
 * WP4.1 Auto-Detect Monitor:
 * Listens for Bluetooth ACL/profile connection events (A2DP, Headset/HFP) and Android
 * AudioManager route changes, resolves device identity via [EarbudsIdentityResolver],
 * refreshes active codec, and triggers a passive Fast Pair BLE scan when permitted.
 */
class BluetoothAutoDetectMonitor(
    private val context: Context,
    private val authoritativeRepo: AuthoritativeDeviceRepository,
    private val scanner: BleScannerManager,
    private val onRefreshCodec: () -> Unit,
) {
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = btManager?.adapter
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val catalogEntries by lazy { EarbudsCatalogParser.loadFromAssets(context).entries }
    private val resolver by lazy { EarbudsIdentityResolver(catalogEntries) }

    private val lifecycleLock = Any()
    private val scopeHolder = BleLifecycleScopeHolder(Dispatchers.IO)
    @Volatile private var started = false
    private var receiverRegistered = false
    private var audioCallbackRegistered = false
    @Volatile private var a2dpProxy: BluetoothA2dp? = null

    private val a2dpProfileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile == BluetoothProfile.A2DP) {
                if (!started) {
                    if (proxy != null) {
                        try {
                            adapter?.closeProfileProxy(BluetoothProfile.A2DP, proxy)
                        } catch (se: SecurityException) {
                            HorusLog.log("BluetoothAutoDetect", "Late A2DP proxy close rejected: ${se.message}")
                        }
                    }
                    return
                }
                a2dpProxy = proxy as? BluetoothA2dp
                inspectConnectedAudioRoutes(reason = "A2DP_PROXY_CONNECTED")
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.A2DP) {
                a2dpProxy = null
            }
        }
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }
            when (action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    onBluetoothAudioDeviceObserved(device, reason = "ACL_CONNECTED")
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    onBluetoothAudioDisconnected(device, reason = "ACL_DISCONNECTED")
                }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        onBluetoothAudioDeviceObserved(device, reason = action.substringAfterLast('.'))
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        onBluetoothAudioDisconnected(device, reason = action.substringAfterLast('.'))
                    }
                }
            }
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (addedDevices.any { isBluetoothAudioDevice(it) }) {
                inspectConnectedAudioRoutes(reason = "AudioDeviceCallback_ADDED")
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (removedDevices.any { isBluetoothAudioDevice(it) }) {
                inspectConnectedAudioRoutes(reason = "AudioDeviceCallback_REMOVED")
            }
        }
    }

    fun start() {
        synchronized(lifecycleLock) {
            if (started) return
            started = true
            scopeHolder.startIfNeeded()
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(btReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    context.registerReceiver(btReceiver, filter)
                }
                receiverRegistered = true
            } catch (se: SecurityException) {
                HorusLog.log("BluetoothAutoDetect", "registerReceiver security failure: ${se.message}")
                receiverRegistered = false
            } catch (iae: IllegalArgumentException) {
                HorusLog.log("BluetoothAutoDetect", "registerReceiver argument failure: ${iae.message}")
                receiverRegistered = false
            }
            try {
                audioManager?.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
                audioCallbackRegistered = true
            } catch (se: SecurityException) {
                HorusLog.log("BluetoothAutoDetect", "registerAudioDeviceCallback security failure: ${se.message}")
                audioCallbackRegistered = false
            }
            try {
                adapter?.getProfileProxy(context, a2dpProfileListener, BluetoothProfile.A2DP)
            } catch (se: SecurityException) {
                HorusLog.log("BluetoothAutoDetect", "getProfileProxy A2DP unavailable: ${se.message}")
            }
        }
        inspectConnectedAudioRoutes(reason = "STARTUP")
    }

    fun stop() {
        synchronized(lifecycleLock) {
            if (!started) return
            started = false
            if (receiverRegistered) {
                try {
                    context.unregisterReceiver(btReceiver)
                } catch (iae: IllegalArgumentException) {
                    HorusLog.log("BluetoothAutoDetect", "unregisterReceiver skipped: ${iae.message}")
                }
                receiverRegistered = false
            }
            if (audioCallbackRegistered) {
                try {
                    audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback)
                } catch (iae: IllegalArgumentException) {
                    HorusLog.log("BluetoothAutoDetect", "unregisterAudioDeviceCallback skipped: ${iae.message}")
                }
                audioCallbackRegistered = false
            }
            a2dpProxy?.let { proxy ->
                try {
                    adapter?.closeProfileProxy(BluetoothProfile.A2DP, proxy)
                } catch (se: SecurityException) {
                    HorusLog.log("BluetoothAutoDetect", "closeProfileProxy rejected: ${se.message}")
                }
                a2dpProxy = null
            }
            scopeHolder.stop()
        }
    }

    @SuppressLint("MissingPermission")
    fun inspectConnectedAudioRoutes(reason: String) {
        val btOutputs = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.filter { isBluetoothAudioDevice(it) }
            .orEmpty()
        val connectedA2dp = if (hasConnectPermission()) {
            runCatching { a2dpProxy?.connectedDevices }.getOrNull().orEmpty()
                .filter { isAudioVideoBluetoothClass(it) }
        } else {
            emptyList()
        }
        if (btOutputs.isEmpty() && connectedA2dp.isEmpty()) {
            authoritativeRepo.updateSnapshot { snap ->
                if (snap.connectionState == HorusConnectionState.CONNECTED) {
                    snap.copy(connectionState = HorusConnectionState.DISCONNECTED)
                } else {
                    snap
                }
            }
            onRefreshCodec()
            return
        }

        val activeRoute = btOutputs.firstOrNull()
        val routeName = activeRoute?.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val routeAddr = if (activeRoute != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            activeRoute.address?.takeIf { it.isNotBlank() && it != "00:00:00:00:00:00" }
        } else {
            null
        }
        val matchedA2dp = connectedA2dp.firstOrNull { d ->
            (routeAddr != null && d.address.equals(routeAddr, ignoreCase = true)) ||
                (routeName != null && safeDeviceName(d)?.equals(routeName, ignoreCase = true) == true)
        } ?: connectedA2dp.firstOrNull()
        val devName = matchedA2dp?.let { safeDeviceName(it) } ?: routeName
        val devAddr = matchedA2dp?.address ?: routeAddr
        applyResolvedDevice(devName = devName, devAddr = devAddr, reason = reason)
    }

    @SuppressLint("MissingPermission")
    private fun onBluetoothAudioDeviceObserved(device: BluetoothDevice?, reason: String) {
        val name = device?.let { safeDeviceName(it) }
        val addr = device?.address
        applyResolvedDevice(devName = name, devAddr = addr, reason = reason)
    }

    private fun onBluetoothAudioDisconnected(device: BluetoothDevice?, reason: String) {
        HorusLog.log("BluetoothAutoDetect", "BT disconnect ($reason) addr=${BluetoothMacMasker.mask(device?.address)}")
        inspectConnectedAudioRoutes(reason = reason)
    }

    private fun applyResolvedDevice(devName: String?, devAddr: String?, reason: String) {
        val currentFpId = authoritativeRepo.snapshot.value.fastPairModelIdHex
        val resolved = resolver.resolve(
            bluetoothName = devName,
            fastPairModelIdHex = currentFpId,
            macAddress = devAddr,
        )
        HorusLog.log(
            "BluetoothAutoDetect",
            "Auto-detected ($reason) name=${resolved.displayName} stage=${resolved.stage} conf=${"%.2f".format(resolved.confidenceScore)} mac=${BluetoothMacMasker.mask(devAddr)}",
        )
        authoritativeRepo.updateSnapshot { snap ->
            val addrChanged = devAddr != null && snap.deviceAddress != null && snap.deviceAddress != devAddr
            snap.copy(
                deviceAddress = devAddr ?: snap.deviceAddress,
                deviceName = if (snap.manualCatalogOverrideModelId != null) snap.deviceName else resolved.displayName,
                modelNumber = if (snap.manualCatalogOverrideModelId != null) snap.modelNumber else (resolved.modelId ?: snap.modelNumber),
                identityConfidence = if (resolved.stage == IdentificationStage.FAST_PAIR_MODEL_ID || resolved.stage == IdentificationStage.CATALOG_EXACT_NAME) {
                    if (resolved.modelId == "M2231E1") IdentityConfidence.CONFIRMED_REDMI_BUDS_4_LITE else IdentityConfidence.UNKNOWN_BLUETOOTH_DEVICE
                } else {
                    snap.identityConfidence
                },
                connectionState = HorusConnectionState.CONNECTED,
                leftPercent = if (addrChanged) null else snap.leftPercent,
                rightPercent = if (addrChanged) null else snap.rightPercent,
                casePercent = if (addrChanged) null else snap.casePercent,
                lastError = null,
            )
        }
        onRefreshCodec()
        if (scanner.hasScanPermission() && scanner.isBluetoothEnabled()) {
            scanner.startScan(timeoutMs = 8_000L)
        }
    }

    @SuppressLint("MissingPermission")
    private fun isAudioVideoBluetoothClass(device: BluetoothDevice): Boolean {
        if (!hasConnectPermission()) return true
        val major = runCatching { device.bluetoothClass?.majorDeviceClass }.getOrNull() ?: return true
        return major == BluetoothClass.Device.Major.AUDIO_VIDEO || major == BluetoothClass.Device.Major.UNCATEGORIZED
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice): String? =
        if (hasConnectPermission()) runCatching { device.name }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() } else null

    private fun hasConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun isBluetoothAudioDevice(info: AudioDeviceInfo): Boolean {
        return info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.type == AudioDeviceInfo.TYPE_BLE_HEADSET) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
    }
}
