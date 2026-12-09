package com.horus.audiocompanion.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.bluetooth.MonitoringStatus
import com.horus.audiocompanion.data.AuthoritativeDeviceRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ForegroundService started ONLY when the user explicitly enables Background Monitoring.
 * Reflects actual bounded scan state honestly in both notification and AuthoritativeDeviceRepository.
 */
@AndroidEntryPoint
class HorusAudioService : Service() {
    companion object {
        const val CHANNEL_ID = "horus_audio_fg_channel"
        const val NOTIFICATION_ID = 4041
    }

    @Inject lateinit var scanner: BleScannerManager
    @Inject lateinit var authoritativeRepo: AuthoritativeDeviceRepository

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "HORUS Background BLE Monitoring",
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val started = when {
            !scanner.hasScanPermission() -> {
                authoritativeRepo.updateSnapshot { it.copy(monitoringStatus = MonitoringStatus.PERMISSION_REQUIRED) }
                false
            }
            !scanner.isBluetoothEnabled() -> {
                authoritativeRepo.updateSnapshot { it.copy(monitoringStatus = MonitoringStatus.MONITORING_UNAVAILABLE) }
                false
            }
            else -> {
                authoritativeRepo.updateSnapshot { it.copy(monitoringStatus = MonitoringStatus.MONITORING_TEMPORARILY_ACTIVE) }
                scanner.startScan(timeoutMs = 30_000L)
                true
            }
        }

        val initialText = if (started) {
            "Scanning passively for Fast Pair 0xFE2C (30s window)"
        } else {
            "Monitoring paused — Bluetooth or permission unavailable"
        }
        val notif = buildNotification(initialText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }

        observerJob?.cancel()
        observerJob = serviceScope.launch {
            combine(scanner.isScanning, authoritativeRepo.snapshot) { isScanning, snap ->
                val text = when {
                    isScanning -> "Passive BLE 0xFE2C scan active (bounded)"
                    snap.leftPercent != null || snap.rightPercent != null ->
                        "Idle (last reading L:${snap.leftPercent ?: "--"}% R:${snap.rightPercent ?: "--"}%). Tap Refresh in app."
                    else -> "Waiting for manual refresh (no continuous polling)"
                }
                val newMon = when {
                    isScanning -> MonitoringStatus.MONITORING_TEMPORARILY_ACTIVE
                    !scanner.hasScanPermission() -> MonitoringStatus.PERMISSION_REQUIRED
                    !scanner.isBluetoothEnabled() -> MonitoringStatus.MONITORING_UNAVAILABLE
                    snap.lastUpdatedEpochMs != null -> MonitoringStatus.LAST_OBSERVATION_RECEIVED
                    else -> MonitoringStatus.WAITING_FOR_ADVERTISEMENT
                }
                if (snap.monitoringStatus != newMon) {
                    authoritativeRepo.updateSnapshot { it.copy(monitoringStatus = newMon) }
                }
                text
            }.collect { msg ->
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(msg))
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(statusText: String): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()

    override fun onDestroy() {
        observerJob?.cancel()
        scanner.stopScan()
        authoritativeRepo.updateSnapshot { it.copy(monitoringStatus = MonitoringStatus.MONITORING_STOPPED) }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
