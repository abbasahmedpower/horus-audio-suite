package com.horus.audiocompanion.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.horus.audiocompanion.R

/**
 * ForegroundService protecting HORUS Audio Suite from background termination
 * on Xiaomi HyperOS and Vivo Funtouch OS.
 */
class HorusAudioService : Service() {
    companion object {
        const val CHANNEL_ID = "horus_audio_fg_channel"
        const val NOTIFICATION_ID = 4041
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "HORUS Audio Suite Telemetry",
                NotificationManager.IMPORTANCE_LOW,
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Host-Side Virtual Firmware & Passive BLE Telemetry Active")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
