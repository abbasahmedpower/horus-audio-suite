package com.horus.audiocompanion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.audio.AndroidAudioInspector
import com.horus.audiocompanion.audio.HorusDspEngine
import com.horus.audiocompanion.audio.HorusPcmPlayer
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.multipoint.AndroidMultipointRepository
import com.horus.audiocompanion.multipoint.MultipointStatusManager
import com.horus.audiocompanion.service.HorusAudioService
import com.horus.audiocompanion.ui.HorusApp
import com.horus.audiocompanion.ui.theme.HorusAudioTheme

class MainActivity : ComponentActivity() {
    private lateinit var scanner: BleScannerManager
    private lateinit var pcmPlayer: HorusPcmPlayer
    private lateinit var dspEngine: HorusDspEngine
    private lateinit var multipointManager: MultipointStatusManager
    private lateinit var multipointRepo: AndroidMultipointRepository
    private var hasBluetoothPermissions by mutableStateOf(false)
    private var backgroundMonitoringActive by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasBluetoothPermissions = checkBluetoothPermissionsGranted()
        if (hasBluetoothPermissions) multipointRepo.refreshObservedState(hasConnectPermission = true)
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

    private fun checkBluetoothPermissionsGranted(): Boolean {
        val btPerms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return btPerms.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun setBackgroundMonitoring(enabled: Boolean) {
        val intent = Intent(this, HorusAudioService::class.java)
        if (enabled) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } else {
            stopService(intent)
        }
        backgroundMonitoringActive = enabled
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scanner = BleScannerManager(this)
        pcmPlayer = HorusPcmPlayer()
        dspEngine = HorusDspEngine(audioSessionId = 0)
        multipointManager = MultipointStatusManager()
        multipointRepo = AndroidMultipointRepository(this, multipointManager)

        val audioSnapshot = AndroidAudioInspector(this).inspect()
        hasBluetoothPermissions = checkBluetoothPermissionsGranted()
        if (hasBluetoothPermissions) multipointRepo.refreshObservedState(hasConnectPermission = true)

        setContent {
            HorusAudioTheme {
                HorusApp(
                    scanner = scanner,
                    pcmPlayer = pcmPlayer,
                    dspEngine = dspEngine,
                    audioSnapshot = audioSnapshot,
                    multipointManager = multipointManager,
                    multipointRepo = multipointRepo,
                    hasBluetoothPermissions = hasBluetoothPermissions,
                    backgroundMonitoringActive = backgroundMonitoringActive,
                    onToggleBackgroundMonitoring = { setBackgroundMonitoring(it) },
                    onRequestPermissions = { permissionLauncher.launch(requiredPermissions()) },
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        pcmPlayer.stop()
        dspEngine.release()
    }
}
