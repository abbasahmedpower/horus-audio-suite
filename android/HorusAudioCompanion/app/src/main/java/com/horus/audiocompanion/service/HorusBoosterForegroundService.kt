package com.horus.audiocompanion.service

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.util.Log
import androidx.core.app.NotificationCompat
import com.horus.audiocompanion.MainActivity
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.ActiveMicCoordinator
import com.horus.audiocompanion.audio.ActiveMicMode
import com.horus.audiocompanion.audio.HorusMusicPlayer
import com.horus.audiocompanion.audio.HorusNoiseCompensationEngine
import com.horus.audiocompanion.audio.HorusSessionBrain
import com.horus.audiocompanion.audio.MaxBoostController
import com.horus.audiocompanion.audio.MaxBoostDspState
import com.horus.audiocompanion.audio.MaxBoostUiState
import com.horus.audiocompanion.audio.NoiseCompensationUiState
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.audio.TransparencyMonitorEngine
import com.horus.audiocompanion.audio.TransparencyUiState
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.HorusBoostStatusMapper
import com.horus.audiocompanion.audio.boost.PerAppBoostOutcome
import com.horus.audiocompanion.touch.HorusTouchGuardController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ActiveMicOwner {
    NONE,
    TRANSPARENCY,
    VIRTUAL_NOISE_SHIELD,
}

/**
 * Synchronized exclusive microphone ownership controller.
 * Ensures starting Transparency stops and releases Virtual Noise Shield first, and vice versa.
 */
class ExclusiveMicOwnerController(
    private val stopTransparency: (String) -> Unit,
    private val startTransparency: () -> Boolean,
    private val stopVirtualNoiseShield: () -> Unit,
    private val startVirtualNoiseShield: () -> Boolean,
) {
    private val lock = Any()

    @Volatile
    var currentOwner: ActiveMicOwner = ActiveMicOwner.NONE
        private set

    fun switchOwner(target: ActiveMicOwner, reason: String = "Mic owner switched"): ActiveMicOwner =
        synchronized(lock) {
            when (target) {
                ActiveMicOwner.NONE -> {
                    stopTransparency(reason)
                    stopVirtualNoiseShield()
                    currentOwner = ActiveMicOwner.NONE
                }
                ActiveMicOwner.TRANSPARENCY -> {
                    stopVirtualNoiseShield()
                    val started = startTransparency()
                    currentOwner = if (started) ActiveMicOwner.TRANSPARENCY else ActiveMicOwner.NONE
                }
                ActiveMicOwner.VIRTUAL_NOISE_SHIELD -> {
                    stopTransparency("Switched to HORUS Virtual Noise Shield")
                    val started = startVirtualNoiseShield()
                    currentOwner = if (started) ActiveMicOwner.VIRTUAL_NOISE_SHIELD else ActiveMicOwner.NONE
                }
            }
            currentOwner
        }
}

/**
 * Legitimate Android mediaPlayback|microphone Foreground Service for HORUS Booster & Transparency controls.
 * Never uses one-pixel-activity keep-alive hacks.
 */
@AndroidEntryPoint
class HorusBoosterForegroundService : Service() {
    @Inject
    lateinit var maxBoostController: MaxBoostController

    @Inject
    lateinit var sessionBrain: HorusSessionBrain

    @Inject
    lateinit var transparencyMonitor: TransparencyMonitorEngine

    @Inject
    lateinit var musicPlayer: HorusMusicPlayer

    @Inject
    lateinit var noiseCompensation: HorusNoiseCompensationEngine

    @Inject
    lateinit var touchGuardController: HorusTouchGuardController

    @Inject
    lateinit var activeMicCoordinator: ActiveMicCoordinator

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notificationObserverJob: Job? = null
    private var lastForegroundMicActive: Boolean? = null
    private var isForegroundStarted = false
    @Volatile
    private var micTransitionInProgress = false

    companion object {
        private const val TAG = "HorusBoosterFGS"
        const val CHANNEL_ID = "horus_booster_playback"
        const val NOTIFICATION_ID = 4077
        const val ACTION_START_BOOSTER = "com.horus.audiocompanion.ACTION_START_BOOSTER"
        const val ACTION_TOGGLE_BOOST = "com.horus.audiocompanion.ACTION_TOGGLE_BOOST"
        const val ACTION_TOGGLE_TRANSPARENCY = "com.horus.audiocompanion.ACTION_TOGGLE_TRANSPARENCY"
        const val ACTION_START_TRANSPARENCY = "com.horus.audiocompanion.ACTION_START_TRANSPARENCY"
        const val ACTION_STOP_TRANSPARENCY = "com.horus.audiocompanion.ACTION_STOP_TRANSPARENCY"
        const val ACTION_START_VIRTUAL_ANC = "com.horus.audiocompanion.ACTION_START_VIRTUAL_ANC"
        const val ACTION_STOP_VIRTUAL_ANC = "com.horus.audiocompanion.ACTION_STOP_VIRTUAL_ANC"
        const val ACTION_TOGGLE_MUTE = "com.horus.audiocompanion.ACTION_TOGGLE_MUTE"
        const val ACTION_STOP_SERVICE = "com.horus.audiocompanion.ACTION_STOP_BOOSTER"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        sessionBrain.ensureReceiversRegistered()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // WP1.7: Re-verify dynamic receivers and verified Session-0 on every start / START_STICKY OEM restart
        sessionBrain.ensureReceiversRegistered()
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                activeMicCoordinator.switchToAsync(ActiveMicMode.OFF, "Service stopped")
                sessionBrain.setNightModeEnabled(false)
                sessionBrain.setSystemMuted(false)
                maxBoostController.setVolumeBoostEnabled(false)
                sessionBrain.syncBoostParameters(
                    enabled = false,
                    percent = maxBoostController.state.value.volumeBoostPercent,
                    tier = maxBoostController.state.value.policyTier,
                )
                musicPlayer.setStudioToneControls(nightModeEnabled = false, systemMuted = false)
                stopServiceCleanly()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_BOOST -> {
                val cur = maxBoostController.state.value.volumeBoostEnabled
                maxBoostController.setVolumeBoostEnabled(!cur)
                val updated = maxBoostController.state.value
                sessionBrain.syncBoostParameters(
                    enabled = updated.volumeBoostEnabled,
                    percent = updated.volumeBoostPercent,
                    tier = updated.policyTier,
                )
                if (!hasAnyActiveFeature()) {
                    stopServiceCleanly()
                    return START_NOT_STICKY
                }
                if (updated.volumeBoostEnabled) {
                    sessionBrain.onAudioFocusOrServiceRestored("fgs_toggle_on")
                }
            }
            ACTION_START_TRANSPARENCY -> {
                startTransparencyFromService()
            }
            ACTION_STOP_TRANSPARENCY -> {
                stopMicOwnerAsync("Transparency Monitor stopped")
            }
            ACTION_TOGGLE_TRANSPARENCY -> {
                val tState = transparencyMonitor.state.value
                if (tState.isEnabled || tState.isSuspendedForInterruption) {
                    stopMicOwnerAsync("Transparency Monitor stopped")
                } else {
                    startTransparencyFromService()
                }
            }
            ACTION_START_VIRTUAL_ANC -> {
                startVirtualAncFromService()
            }
            ACTION_STOP_VIRTUAL_ANC -> {
                if (activeMicCoordinator.mode.value == ActiveMicMode.VIRTUAL_NOISE_SHIELD ||
                    noiseCompensation.state.value.isEnabled
                ) {
                    stopMicOwnerAsync("Virtual Noise Shield stopped")
                } else if (!hasAnyActiveFeature()) {
                    stopServiceCleanly()
                    return START_NOT_STICKY
                }
            }
            ACTION_TOGGLE_MUTE -> {
                val nextMuted = !sessionBrain.state.value.systemMuted
                sessionBrain.setSystemMuted(nextMuted)
                musicPlayer.setStudioToneControls(systemMuted = nextMuted)
            }
            ACTION_START_BOOSTER -> {
                val cur = maxBoostController.state.value
                sessionBrain.syncBoostParameters(cur.volumeBoostEnabled, cur.volumeBoostPercent, cur.policyTier)
                sessionBrain.onAudioFocusOrServiceRestored("fgs_start")
            }
            null -> {
                val restored = maxBoostController.state.value
                sessionBrain.syncBoostParameters(restored.volumeBoostEnabled, restored.volumeBoostPercent, restored.policyTier)
                sessionBrain.onAudioFocusOrServiceRestored("fgs_sticky_restart")
            }
            else -> {
                sessionBrain.onAudioFocusOrServiceRestored("fgs_start")
            }
        }

        val boostState = maxBoostController.state.value
        val brainState = sessionBrain.state.value
        val transpState = transparencyMonitor.state.value
        val noiseCompState = noiseCompensation.state.value
        val notif = buildNotification(boostState, brainState, transpState, noiseCompState)
        promoteForeground(notif, needsMicrophoneType(transpState, noiseCompState) || micTransitionInProgress)
        observeStateForNotification()
        return START_STICKY
    }

    private fun stopMicOwnerAsync(reason: String) {
        micTransitionInProgress = true
        activeMicCoordinator.switchToAsync(ActiveMicMode.OFF, reason) {
            serviceScope.launch {
                micTransitionInProgress = false
                if (!hasAnyActiveFeature()) {
                    stopServiceCleanly()
                } else {
                    refreshForegroundNotificationNow()
                }
            }
        }
    }

    private fun refreshForegroundNotificationNow() {
        val boost = maxBoostController.state.value
        val brain = sessionBrain.state.value
        val transp = transparencyMonitor.state.value
        val noiseComp = noiseCompensation.state.value
        val notif = buildNotification(boost, brain, transp, noiseComp)
        val needsMic = needsMicrophoneType(transp, noiseComp) || micTransitionInProgress
        if (lastForegroundMicActive != needsMic) {
            promoteForeground(notif, needsMic)
        } else {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notif)
        }
    }

    private fun startTransparencyFromService() {
        transparencyMonitor.refreshPermission()
        noiseCompensation.refreshPermission()
        if (!transparencyMonitor.hasMicPermission()) {
            transparencyMonitor.reportMicPermissionDenied()
            if (!hasAnyActiveFeature()) stopServiceCleanly()
            return
        }
        micTransitionInProgress = true
        val notif = buildNotification(
            maxBoostController.state.value,
            sessionBrain.state.value,
            transparencyMonitor.state.value,
            noiseCompensation.state.value,
        )
        // Promote with MICROPHONE FGS type synchronously on Main thread BEFORE background handover.
        promoteForeground(notif, includeMic = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && lastForegroundMicActive != true) {
            micTransitionInProgress = false
            transparencyMonitor.reportStartRefused(
                "Microphone foreground-service type unavailable — keep HORUS visible and retry",
            )
            runCatching { Log.e(TAG, "Refusing Transparency: mic FGS type not acquired (importance gate / OEM)") }
            if (!hasAnyActiveFeature()) stopServiceCleanly()
            return
        }
        activeMicCoordinator.switchToAsync(ActiveMicMode.TRANSPARENCY) {
            serviceScope.launch {
                micTransitionInProgress = false
                if (!hasAnyActiveFeature()) {
                    stopServiceCleanly()
                } else {
                    refreshForegroundNotificationNow()
                }
            }
        }
    }

    private fun startVirtualAncFromService() {
        noiseCompensation.refreshPermission()
        if (!noiseCompensation.hasMicPermission()) {
            noiseCompensation.stop()
            if (!hasAnyActiveFeature()) stopServiceCleanly()
            return
        }
        micTransitionInProgress = true
        val notif = buildNotification(
            maxBoostController.state.value,
            sessionBrain.state.value,
            transparencyMonitor.state.value,
            noiseCompensation.state.value,
        )
        promoteForeground(notif, includeMic = true)
        activeMicCoordinator.switchToAsync(ActiveMicMode.VIRTUAL_NOISE_SHIELD) {
            serviceScope.launch {
                micTransitionInProgress = false
                if (!hasAnyActiveFeature()) {
                    stopServiceCleanly()
                } else {
                    refreshForegroundNotificationNow()
                }
            }
        }
    }

    private fun stopServiceCleanly() {
        if (!isForegroundStarted) {
            val notif = buildNotification(
                maxBoostController.state.value,
                sessionBrain.state.value,
                transparencyMonitor.state.value,
                noiseCompensation.state.value,
            )
            promoteForeground(notif, includeMic = false)
        }
        notificationObserverJob?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        isForegroundStarted = false
        lastForegroundMicActive = null
        stopSelf()
    }

    private fun hasAnyActiveFeature(): Boolean {
        val boost = maxBoostController.state.value
        val brain = sessionBrain.state.value
        val transp = transparencyMonitor.state.value
        val noiseComp = noiseCompensation.state.value
        return boost.volumeBoostEnabled ||
            transp.isEnabled ||
            transp.isSuspendedForInterruption ||
            noiseComp.isEnabled ||
            brain.nightModeEnabled ||
            brain.systemMuted ||
            brain.bassStrength > 0 ||
            (!brain.eqBypass && (kotlin.math.abs(brain.preampDb) > 0.05f || brain.eqBandsDb.any { kotlin.math.abs(it) > 0.05f }))
    }

    private fun hasAnyMicPermission(): Boolean =
        transparencyMonitor.hasMicPermission() || noiseCompensation.hasMicPermission()

    private fun isAppInEligibleForegroundState(): Boolean {
        val am = getSystemService(ActivityManager::class.java) ?: return false
        val pid = Process.myPid()
        val proc = am.runningAppProcesses?.firstOrNull { it.pid == pid } ?: return false
        // IMPORTANCE_FOREGROUND(100) is too strict: visible UI / existing FGS are 125–200 and are
        // still eligible to start a microphone FGS while the user is interacting with the app.
        return proc.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    private fun needsMicrophoneType(transp: TransparencyUiState, noiseComp: NoiseCompensationUiState): Boolean =
        ((transp.isEnabled || transp.isSuspendedForInterruption) && transparencyMonitor.hasMicPermission()) ||
            (noiseComp.isEnabled && noiseCompensation.hasMicPermission())

    private fun promoteForeground(notif: Notification, includeMic: Boolean) {
        val canUseMicFgs = includeMic &&
            hasAnyMicPermission() &&
            (isAppInEligibleForegroundState() || lastForegroundMicActive == true)
        lastForegroundMicActive = canUseMicFgs
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val fgsType = if (canUseMicFgs) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                }
                startForeground(NOTIFICATION_ID, notif, fgsType)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notif)
            }
            isForegroundStarted = true
        } catch (t: Throwable) {
            runCatching { Log.w(TAG, "startForeground(includeMic=$canUseMicFgs) failed, falling back to mediaPlayback", t) }
            if (canUseMicFgs && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                lastForegroundMicActive = false
                runCatching {
                    startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                    isForegroundStarted = true
                }.onFailure {
                    getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notif)
                }
            } else {
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notif)
            }
        }
    }

    private fun observeStateForNotification() {
        notificationObserverJob?.cancel()
        notificationObserverJob = serviceScope.launch {
            combine(
                maxBoostController.state,
                sessionBrain.state,
                transparencyMonitor.state,
                noiseCompensation.state,
            ) { boost, brain, transp, noiseComp ->
                listOf(boost, brain, transp, noiseComp)
            }.collect { list ->
                val boost = list[0] as MaxBoostUiState
                val brain = list[1] as SessionBrainUiState
                val transp = list[2] as TransparencyUiState
                val noiseComp = list[3] as NoiseCompensationUiState
                if (noiseComp.isEnabled) {
                    sessionBrain.setVirtualNoiseCompensation(
                        speechBoostDb = noiseComp.speechBandBoostDb,
                        bassLiftDb = noiseComp.bassCompensationDb,
                    )
                } else {
                    sessionBrain.setVirtualNoiseCompensation(0.0f, 0.0f)
                }
                val notif = buildNotification(boost, brain, transp, noiseComp)
                val needsMic = needsMicrophoneType(transp, noiseComp) || micTransitionInProgress
                if (lastForegroundMicActive != needsMic) {
                    promoteForeground(notif, needsMic)
                } else {
                    getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notif)
                }
            }
        }
    }

    override fun onDestroy() {
        notificationObserverJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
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

    private fun buildNotification(
        s: MaxBoostUiState,
        brain: SessionBrainUiState,
        transp: TransparencyUiState,
        noiseComp: NoiseCompensationUiState,
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggleBoostIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, HorusBoosterForegroundService::class.java).setAction(ACTION_TOGGLE_BOOST),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val transparencyActiveOrPaused = transp.isEnabled || transp.isSuspendedForInterruption
        val transpActionIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, HorusBoosterForegroundService::class.java).setAction(
                if (transparencyActiveOrPaused) ACTION_STOP_TRANSPARENCY else ACTION_TOGGLE_TRANSPARENCY,
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggleMuteIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, HorusBoosterForegroundService::class.java).setAction(ACTION_TOGGLE_MUTE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            4,
            Intent(this, HorusBoosterForegroundService::class.java).setAction(ACTION_STOP_SERVICE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val effectStatus = when {
            brain.perAppResults.any { it.outcome == PerAppBoostOutcome.APPLIED } -> AudioEffectStatus.ENABLED
            brain.tier3GlobalMixEnabled && brain.engineActiveStatus == AudioEffectStatus.ENABLED -> AudioEffectStatus.ENABLED
            brain.engineActiveStatus != AudioEffectStatus.DISABLED && brain.engineActiveStatus != AudioEffectStatus.RELEASED ->
                brain.engineActiveStatus
            brain.perAppResults.any { it.outcome == PerAppBoostOutcome.REFUSED } -> AudioEffectStatus.CONTROL_NOT_GRANTED
            brain.perAppResults.any { it.outcome == PerAppBoostOutcome.UNSUPPORTED } -> AudioEffectStatus.UNSUPPORTED
            else -> AudioEffectStatus.DISABLED
        }
        val mapped = HorusBoostStatusMapper.map(
            boostEnabled = s.volumeBoostEnabled,
            requestedGainDb = s.requestedGainDb,
            horusPcmActive = s.dspState == MaxBoostDspState.HORUS_DSP_ACTIVE,
            effectStatus = effectStatus,
            hasActiveThirdPartySession = brain.perAppResults.any {
                it.outcome == PerAppBoostOutcome.APPLIED ||
                    it.outcome == PerAppBoostOutcome.PENDING ||
                    it.outcome == PerAppBoostOutcome.REFUSED ||
                    it.outcome == PerAppBoostOutcome.UNSUPPORTED
            },
            globalProbeActive = brain.tier3GlobalMixEnabled,
            probeFailureReason = brain.calibrationFailureReason,
            isCalibrating = brain.isCalibrating,
            measuredGlobalDeltaDb = brain.currentRouteProbe?.globalSessionZeroLoudness?.measuredDeltaDb,
        )
        val extras = buildList {
            if (brain.systemMuted) add("MUTED")
            if (brain.nightModeEnabled) add("Night")
            if (brain.bassStrength > 0) add("Bass ${(brain.bassStrength / 10)}%")
            if (transp.isEnabled) add("Transp +${"%.0f".format(transp.gainDb)}dB")
            else if (transp.isSuspendedForInterruption) add("Transp Paused")
            if (noiseComp.isEnabled) add("Virtual ANC +${"%.1f".format(noiseComp.smoothedLiftDb)}dB")
        }.joinToString(" • ")
        val baseLine = if (s.volumeBoostEnabled) {
            "Req +${"%.1f".format(s.requestedGainDb)} dB • ${mapped.headlineEn}"
        } else if (transp.isEnabled) {
            "Transparency Active"
        } else {
            "Boost OFF"
        }
        val statusLine = if (extras.isNotEmpty()) "$baseLine • $extras" else baseLine

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.horus_logo)
            .setContentTitle("HORUS Audio Engine")
            .setContentText("$statusLine • ${s.activeRouteLabel}")
            .setContentIntent(openIntent)
            .setOngoing(true)

        if (transparencyActiveOrPaused) {
            builder.addAction(0, getString(R.string.transparency_stop_action), transpActionIntent)
            builder.addAction(0, if (s.volumeBoostEnabled) "Boost OFF" else "Boost ON", toggleBoostIntent)
            builder.addAction(0, "Stop", stopIntent)
        } else {
            builder.addAction(0, if (s.volumeBoostEnabled) "Boost OFF" else "Boost ON", toggleBoostIntent)
            builder.addAction(0, "Transp ON", transpActionIntent)
            builder.addAction(0, if (brain.systemMuted) "Unmute" else "Mute", toggleMuteIntent)
            builder.addAction(0, "Stop", stopIntent)
        }
        return builder.build()
    }
}
