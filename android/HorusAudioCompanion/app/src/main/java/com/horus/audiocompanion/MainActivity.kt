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
import com.horus.audiocompanion.multipoint.MultipointStatusManager
import com.horus.audiocompanion.service.HorusAudioService
import com.horus.audiocompanion.ui.HorusApp
import com.horus.audiocompanion.ui.theme.HorusAudioTheme

class MainActivity : ComponentActivity() {
    private lateinit var scanner: BleScannerManager
    private lateinit var pcmPlayer: HorusPcmPlayer
    private lateinit var dspEngine: HorusDspEngine
    private lateinit var multipointManager: MultipointStatusManager
    private var hasPermissions by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        hasPermissions = results.values.all { it }
        if (hasPermissions) startProtectionService()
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

    private fun startProtectionService() {
        val intent = Intent(this, HorusAudioService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scanner = BleScannerManager(this)
        pcmPlayer = HorusPcmPlayer()
        dspEngine = HorusDspEngine(audioSessionId = 0)
        multipointManager = MultipointStatusManager()
        val audioSnapshot = AndroidAudioInspector(this).inspect()
        hasPermissions = checkAllGranted()
        if (hasPermissions) startProtectionService()

        setContent {
            HorusAudioTheme {
                HorusApp(
                    scanner = scanner,
                    pcmPlayer = pcmPlayer,
                    dspEngine = dspEngine,
                    audioSnapshot = audioSnapshot,
                    multipointManager = multipointManager,
                    hasPermissions = hasPermissions,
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
