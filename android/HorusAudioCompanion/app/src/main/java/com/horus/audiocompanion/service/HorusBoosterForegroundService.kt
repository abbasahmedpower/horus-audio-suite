package com.horus.audiocompanion.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.horus.audiocompanion.MainActivity
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.HorusSessionBrain
import com.horus.audiocompanion.audio.MaxBoostController
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Legitimate Android mediaPlayback Foreground Service for HORUS Booster controls.
 * Never uses one-pixel-activity keep-alive hacks.
 */
@AndroidEntryPoint
class HorusBoosterForegroundService : Service() {
    @Inject
    lateinit var maxBoostController: MaxBoostController

    @Inject
    lateinit var sessionBrain: HorusSessionBrain

    companion object {
        const val CHANNEL_ID = "horus_booster_playback"
        const val NOTIFICATION_ID = 4077
        const val ACTION_TOGGLE_BOOST = "com.horus.audiocompanion.ACTION_TOGGLE_BOOST"
        const val ACTION_STOP_SERVICE = "com.horus.audiocompanion.ACTION_STOP_BOOSTER"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        // WP1.1 & WP1.7: Re-register AudioEffect & route-safety receivers and trigger route calibration
        sessionBrain.ensureReceiversRegistered()
        sessionBrain.ensureRouteCalibrated(debounceMs = 0L, reason = "fgs_onCreate")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // WP1.7: Re-verify dynamic receivers and verified Session-0 on every start / START_STICKY OEM restart
        sessionBrain.ensureReceiversRegistered()
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_BOOST -> {
                val cur = maxBoostController.state.value.volumeBoostEnabled
                maxBoostController.setVolumeBoostEnabled(!cur)
                val updated = maxBoostController.state.value
                sessionBrain.syncBoostParameters(updated.volumeBoostEnabled, updated.volumeBoostPercent)
                if (updated.volumeBoostEnabled) {
                    sessionBrain.onAudioFocusOrServiceRestored("fgs_toggle_on")
                }
            }
            null -> {
                // START_STICKY restart after OEM kill: restore safe boost state (never auto-escalate high gain)
                val restored = maxBoostController.state.value
                sessionBrain.syncBoostParameters(restored.volumeBoostEnabled, restored.volumeBoostPercent)
                sessionBrain.onAudioFocusOrServiceRestored("fgs_sticky_restart")
            }
            else -> {
                sessionBrain.onAudioFocusOrServiceRestored("fgs_start")
            }
        }

        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
        return START_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                "HORUS MaxBoost Controls",
                NotificationManager.IMPORTANCE_LOW,
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val s = maxBoostController.state.value
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggleIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, HorusBoosterForegroundService::class.java).setAction(ACTION_TOGGLE_BOOST),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, HorusBoosterForegroundService::class.java).setAction(ACTION_STOP_SERVICE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val statusLine = if (s.volumeBoostEnabled) {
            "Boost ON (${s.volumeBoostPercent}% • +${"%.1f".format(s.appliedGainDb)} dB)"
        } else {
            "Boost OFF (+0.0 dB)"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.horus_logo)
            .setContentTitle("HORUS MaxBoost")
            .setContentText("$statusLine • ${s.activeRouteLabel}")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, if (s.volumeBoostEnabled) "Turn OFF" else "Turn ON", toggleIntent)
            .addAction(0, "Close", stopIntent)
            .build()
    }
}
