package com.horus.audiocompanion.multipoint

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context

data class BluetoothProfileSnapshot(
    val pairedDeviceNames: List<String>,
    val a2dpConnected: Boolean,
    val hfpConnected: Boolean,
)

class BluetoothConnectionObserver(context: Context) {
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = btManager?.adapter

    @SuppressLint("MissingPermission")
    fun inspect(hasConnectPermission: Boolean): BluetoothProfileSnapshot {
        if (!hasConnectPermission || adapter == null) {
            return BluetoothProfileSnapshot(emptyList(), a2dpConnected = false, hfpConnected = false)
        }
        val paired = adapter.bondedDevices?.mapNotNull { it.name } ?: emptyList()
        val a2dp = adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothAdapter.STATE_CONNECTED
        val hfp = adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothAdapter.STATE_CONNECTED
        return BluetoothProfileSnapshot(paired, a2dp, hfp)
    }
}
