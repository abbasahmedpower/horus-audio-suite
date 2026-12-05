package com.horus.audiocompanion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.horus.audiocompanion.service.HorusAudioService
import com.horus.audiocompanion.ui.HorusApp
import com.horus.audiocompanion.ui.theme.HorusAudioTheme
import com.horus.audiocompanion.viewmodel.DspViewModel
import com.horus.audiocompanion.viewmodel.HorusViewModel
import com.horus.audiocompanion.viewmodel.MultipointViewModel
import com.horus.audiocompanion.viewmodel.PlayerViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val horusVm: HorusViewModel by viewModels()
    private val dspVm: DspViewModel by viewModels()
    private val multipointVm: MultipointViewModel by viewModels()
    private val playerVm: PlayerViewModel by viewModels()

    private var hasBluetoothPermissions by mutableStateOf(false)
    private var pendingBenchmarkJson: String? = null

    private val safMusicLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            playerVm.importMusicUris(uris)
        }
    }

    private val safExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val json = pendingBenchmarkJson ?: return@registerForActivityResult
        if (uri != null) {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            }
        }
        pendingBenchmarkJson = null
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasBluetoothPermissions = checkBluetoothPermissionsGranted()
        if (hasBluetoothPermissions) {
            multipointVm.refreshObservedLink(true)
            horusVm.onLifecycleStart(true)
        }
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        } else {
            stopService(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasBluetoothPermissions = checkBluetoothPermissionsGranted()
        if (hasBluetoothPermissions) multipointVm.refreshObservedLink(true)

        lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> horusVm.onLifecycleStart(checkBluetoothPermissionsGranted())
                    Lifecycle.Event.ON_STOP -> horusVm.onLifecycleStop()
                    else -> Unit
                }
            },
        )

        setContent {
            HorusAudioTheme {
                HorusApp(
                    horusVm = horusVm,
                    dspVm = dspVm,
                    multipointVm = multipointVm,
                    playerVm = playerVm,
                    hasBluetoothPermissions = hasBluetoothPermissions,
                    onToggleBackgroundMonitoring = ::setBackgroundMonitoring,
                    onRequestPermissions = { permissionLauncher.launch(requiredPermissions()) },
                    onImportMusic = { safMusicLauncher.launch(arrayOf("audio/*")) },
                    onExportBenchmarkSaf = { json ->
                        pendingBenchmarkJson = json
                        safExportLauncher.launch("horus_benchmark_report.json")
                    },
                )
            }
        }
    }
}
