package com.horus.audiocompanion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.audio.AndroidAudioInspector
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.multipoint.AudioRouteMonitor
import com.horus.audiocompanion.multipoint.AudioSourceCoordinator
import com.horus.audiocompanion.multipoint.BluetoothConnectionObserver
import com.horus.audiocompanion.multipoint.CallStateObserver
import com.horus.audiocompanion.ui.HorusApp

class MainActivity : ComponentActivity() {
    private lateinit var scanner: BleScannerManager
    private val coordinator = AudioSourceCoordinator()
    private var hasPermissions by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasPermissions = results.values.all { it }
    }

    private fun requiredPermissions(): Array<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    private fun checkAllGranted(): Boolean = requiredPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scanner = BleScannerManager(this)
        hasPermissions = checkAllGranted()

        val audioSnapshot = AndroidAudioInspector(this).inspect()
        val btSnapshot = BluetoothConnectionObserver(this).inspect(hasPermissions)
        val audioRouteLabel = AudioRouteMonitor(this).currentRouteLabel()
        val callModeLabel = CallStateObserver(this).modeLabel()

        setContent {
            MaterialTheme {
                HorusApp(
                    scanner = scanner,
                    audioSnapshot = audioSnapshot,
                    btProfileSnapshot = btSnapshot,
                    audioRouteLabel = audioRouteLabel,
                    callModeLabel = callModeLabel,
                    coordinator = coordinator,
                    hasPermissions = hasPermissions,
                    onRequestPermissions = { permissionLauncher.launch(requiredPermissions()) },
                    onOpenBluetoothSettings = {
                        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    },
                )
            }
        }
    }

    override fun onStop() {
        super.onStop()
        scanner.stopScan()
    }
}
