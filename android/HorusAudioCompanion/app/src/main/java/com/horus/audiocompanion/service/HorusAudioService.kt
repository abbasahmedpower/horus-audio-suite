package com.horus.audiocompanion.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.BleScannerManager

/**
 * ForegroundService started ONLY when the user explicitly enables Background Monitoring.
 * Owns its BleScannerManager instance and stops scanning cleanly onDestroy().
 */
class HorusAudioService : Service() {
    companion object {
        const val CHANNEL_ID = "horus_audio_fg_channel"
        const val NOTIFICATION_ID = 4041
    }

    private var scanner: BleScannerManager? = null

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
        scanner = BleScannerManager(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val active = scanner?.let {
            if (it.hasScanPermission() && it.isBluetoothEnabled()) {
                it.startScan(timeoutMs = 120_000L)
                true
            } else {
                false
            }
        } ?: false

        val statusText = if (active) {
            "Passive BLE 0xFE2C Monitoring Active"
        } else {
            "Waiting for Bluetooth / Scan Permission"
        }

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scanner?.stopScan()
        scanner = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
