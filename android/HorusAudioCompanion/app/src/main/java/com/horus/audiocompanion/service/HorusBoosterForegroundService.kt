package com.horus.audiocompanion.service

import android.app.ActivityManager
import android.app.ForegroundServiceStartNotAllowedException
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
import com.horus.audiocompanion.BuildConfig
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
import com.horus.audiocompanion.audio.NoiseCompensationBypassReason
import com.horus.audiocompanion.audio.NoiseCompensationUiState
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.audio.TransparencyMonitorEngine
import com.horus.audiocompanion.audio.TransparencyUiState
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.HorusBoostStatusMapper
import com.horus.audiocompanion.audio.boost.PerAppBoostOutcome
import com.horus.audiocompanion.engine.HorusLog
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
 * Result of attempting to promote [HorusBoosterForegroundService] into foreground state.
 * Keeps actual granted FGS state separate from requested state so mic capture never starts
 * unless `FOREGROUND_SERVICE_TYPE_MICROPHONE` was genuinely acquired.
 */
internal data class FgsPromotionResult(
    val foregroundStarted: Boolean,
    val micFgsAcquired: Boolean,
    val failureReason: String? = null,
)

/**
 * Pure JVM-testable Android 14-16 foreground-service microphone eligibility and fallback policy (H2).
 * - Never requests MICROPHONE FGS on `START_STICKY` (`intent == null`) system restarts.
 * - Never requests MICROPHONE FGS without runtime `RECORD_AUDIO` permission.
 * - Requires visible foreground UI (`IMPORTANCE_FOREGROUND` or `IMPORTANCE_VISIBLE`) for a *new*
 *   microphone FGS start; excludes background `IMPORTANCE_FOREGROUND_SERVICE` unless already holding mic FGS.
 * - Catches `SecurityException` and `ForegroundServiceStartNotAllowedException`, falling back cleanly
 *   to `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` with `micFgsAcquired = false`.
 */
internal object BoosterFgsMicLifecyclePolicy {
    const val FGS_TYPE_NONE = 0
    const val FGS_TYPE_MEDIA_PLAYBACK = 2 // ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
    const val FGS_TYPE_MICROPHONE = 128 // ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
    const val IMPORTANCE_FOREGROUND_VALUE = 100
    const val IMPORTANCE_VISIBLE_VALUE = 200

    fun isEligibleForNewMicFgs(processImportance: Int): Boolean =
        processImportance == IMPORTANCE_FOREGROUND_VALUE || processImportance == IMPORTANCE_VISIBLE_VALUE

    fun shouldAttemptMicFgs(
        includeMic: Boolean,
        hasMicPermission: Boolean,
        isStickyNullIntent: Boolean,
        processImportance: Int,
        alreadyHoldingMicFgs: Boolean,
    ): Boolean {
        if (!includeMic || !hasMicPermission || isStickyNullIntent) return false
        return alreadyHoldingMicFgs || isEligibleForNewMicFgs(processImportance)
    }

    fun promoteWithFallback(
        sdkInt: Int,
        includeMic: Boolean,
        hasMicPermission: Boolean,
        isStickyNullIntent: Boolean,
        processImportance: Int,
        alreadyHoldingMicFgs: Boolean,
        startForegroundWithType: (fgsType: Int) -> Unit,
        onFallbackNotify: () -> Unit,
        onWarn: (String, Throwable) -> Unit = { _, _ -> },
    ): FgsPromotionResult {
        val canUseMicFgs = shouldAttemptMicFgs(
            includeMic = includeMic,
            hasMicPermission = hasMicPermission,
            isStickyNullIntent = isStickyNullIntent,
            processImportance = processImportance,
            alreadyHoldingMicFgs = alreadyHoldingMicFgs,
        )
        val primaryType = when {
            sdkInt >= Build.VERSION_CODES.R -> {
                if (canUseMicFgs) FGS_TYPE_MEDIA_PLAYBACK or FGS_TYPE_MICROPHONE else FGS_TYPE_MEDIA_PLAYBACK
            }
            sdkInt >= Build.VERSION_CODES.Q -> FGS_TYPE_MEDIA_PLAYBACK
            else -> FGS_TYPE_NONE
        }
        try {
            startForegroundWithType(primaryType)
            return FgsPromotionResult(
                foregroundStarted = true,
                micFgsAcquired = canUseMicFgs,
                failureReason = if (includeMic && !canUseMicFgs) {
                    when {
                        isStickyNullIntent -> "Microphone capture paused after system restart — reopen HORUS to resume"
                        !hasMicPermission -> "Microphone permission required"
                        else -> "Microphone foreground-service type unavailable in background — keep HORUS visible and retry"
                    }
                } else {
                    null
                },
            )
        } catch (t: Throwable) {
            val isExpectedFgsError = t is SecurityException ||
                (sdkInt >= Build.VERSION_CODES.S && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && t is ForegroundServiceStartNotAllowedException) ||
                t is IllegalStateException
            onWarn(
                "startForeground(includeMic=$canUseMicFgs, expected=$isExpectedFgsError) failed, falling back to mediaPlayback",
                t,
            )
            if (canUseMicFgs && sdkInt >= Build.VERSION_CODES.R) {
                return try {
                    startForegroundWithType(FGS_TYPE_MEDIA_PLAYBACK)
                    FgsPromotionResult(
                        foregroundStarted = true,
                        micFgsAcquired = false,
                        failureReason = "Microphone foreground-service blocked (${t.javaClass.simpleName}) — keep HORUS visible and retry",
                    )
                } catch (fallbackErr: Throwable) {
                    onWarn("Fallback mediaPlayback startForeground also failed", fallbackErr)
                    runCatching { onFallbackNotify() }
                    FgsPromotionResult(
                        foregroundStarted = false,
                        micFgsAcquired = false,
                        failureReason = "Foreground service start blocked (${fallbackErr.javaClass.simpleName})",
                    )
                }
            }
            runCatching { onFallbackNotify() }
            return FgsPromotionResult(
                foregroundStarted = false,
                micFgsAcquired = false,
                failureReason = "Foreground service start blocked (${t.javaClass.simpleName})",
            )
        }
    }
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
    private var lastNotificationStateKey: String? = null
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
        // DEBUG-only extras for off-ear A/B matrix (zero release exposure)
        const val EXTRA_NS_ENABLED = "horus_ns_enabled"
        const val EXTRA_AEC_ENABLED = "horus_aec_enabled"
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
        touchGuardController.reconcileOnServiceLifecycle()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // WP1.7: Re-verify dynamic receivers and verified Session-0 on every start / START_STICKY OEM restart
        sessionBrain.ensureReceiversRegistered()
        touchGuardController.reconcileOnServiceLifecycle()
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
                startTransparencyFromService(intent)
            }
            ACTION_STOP_TRANSPARENCY -> {
                stopMicOwnerAsync("Transparency Monitor stopped")
            }
            ACTION_TOGGLE_TRANSPARENCY -> {
                val tState = transparencyMonitor.state.value
                if (tState.isEnabled || tState.isSuspendedForInterruption) {
                    stopMicOwnerAsync("Transparency Monitor stopped")
                } else {
                    startTransparencyFromService(intent)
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
                // H2: Android 14-16 strictly forbids starting/resuming MICROPHONE FGS on START_STICKY
                // null-intent system restarts, and mic capture must never resume silently without consent.
                if (activeMicCoordinator.mode.value != ActiveMicMode.OFF ||
                    transparencyMonitor.state.value.isEnabled ||
                    transparencyMonitor.state.value.isSuspendedForInterruption ||
                    noiseCompensation.state.value.isEnabled
                ) {
                    activeMicCoordinator.switchToAsync(
                        ActiveMicMode.OFF,
                        "Service restarted by system — reopen HORUS to re-enable microphone mode",
                    )
                }
                val restored = maxBoostController.state.value
                sessionBrain.syncBoostParameters(restored.volumeBoostEnabled, restored.volumeBoostPercent, restored.policyTier)
                sessionBrain.onAudioFocusOrServiceRestored("fgs_sticky_restart")
                if (!hasAnyNonMicActiveFeature()) {
                    stopServiceCleanly(isStickyNullIntent = true)
                    return START_NOT_STICKY
                }
            }
            else -> {
                sessionBrain.onAudioFocusOrServiceRestored("fgs_start")
            }
        }

        val isStickyNullRestart = intent == null
        val boostState = maxBoostController.state.value
        val brainState = sessionBrain.state.value
        val transpState = transparencyMonitor.state.value
        val noiseCompState = noiseCompensation.state.value
        val notif = buildNotification(boostState, brainState, transpState, noiseCompState)
        val wantMicFgs = !isStickyNullRestart && (needsMicrophoneType(transpState, noiseCompState) || micTransitionInProgress)
        promoteForeground(notif, includeMic = wantMicFgs, isStickyNullIntent = isStickyNullRestart)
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
            postNotificationIfChanged(notificationStateKey(boost, brain, transp, noiseComp), notif)
        }
    }

    private fun notificationStateKey(
        boost: MaxBoostUiState,
        brain: SessionBrainUiState,
        transp: TransparencyUiState,
        noiseComp: NoiseCompensationUiState,
    ): String = listOf(
        boost.volumeBoostEnabled,
        boost.volumeBoostPercent,
        boost.requestedGainDb,
        brain.activePlaybackCount,
        brain.activeRouteKey,
        transp.isEnabled,
        noiseComp.isEnabled,
        noiseComp.speechBandBoostDb,
        noiseComp.bassCompensationDb,
    ).joinToString("|")

    private fun postNotificationIfChanged(key: String, notification: Notification) {
        if (!HorusNotificationStateDeduper.shouldPost(lastNotificationStateKey, key)) return
        lastNotificationStateKey = key
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
    }

    private fun startTransparencyFromService(intent: Intent? = null) {
        transparencyMonitor.refreshPermission()
        noiseCompensation.refreshPermission()
        if (!transparencyMonitor.hasMicPermission()) {
            transparencyMonitor.reportMicPermissionDenied()
            if (!hasAnyActiveFeature()) stopServiceCleanly()
            return
        }
        // DEBUG-only: read NS/AEC toggle extras for off-ear A/B matrix (zero release exposure).
        // Missing or malformed extras safely default to false (OFF), and gain is conservatively
        // capped to <= +6.0 dB during debug-harness runs.
        if (BuildConfig.DEBUG && intent != null &&
            (intent.hasExtra(EXTRA_NS_ENABLED) || intent.hasExtra(EXTRA_AEC_ENABLED))
        ) {
            val nsEnabled = intent.getBooleanExtra(EXTRA_NS_ENABLED, false)
            val aecEnabled = intent.getBooleanExtra(EXTRA_AEC_ENABLED, false)
            transparencyMonitor.setNoiseSuppressorEnabled(nsEnabled)
            transparencyMonitor.setAcousticEchoCancelerEnabled(aecEnabled)
            if (transparencyMonitor.state.value.gainDb > 6.0f) {
                transparencyMonitor.setGainDb(6.0f)
            }
            runCatching {
                Log.i(TAG, "DEBUG: Transparency NS=$nsEnabled AEC=$aecEnabled gainDb=${transparencyMonitor.state.value.gainDb}")
            }
        }
        micTransitionInProgress = true
        val notif = buildNotification(
            maxBoostController.state.value,
            sessionBrain.state.value,
            transparencyMonitor.state.value,
            noiseCompensation.state.value,
        )
        // Promote with MICROPHONE FGS type synchronously on Main thread BEFORE background handover.
        val promo = promoteForeground(notif, includeMic = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !promo.micFgsAcquired) {
            micTransitionInProgress = false
            transparencyMonitor.reportStartRefused(
                promo.failureReason
                    ?: "Microphone foreground-service type unavailable — keep HORUS visible and retry",
            )
            runCatching { Log.e(TAG, "Refusing Transparency: mic FGS type not acquired (${promo.failureReason})") }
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
            noiseCompensation.stop(NoiseCompensationBypassReason.PERMISSION_MISSING)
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
        val promo = promoteForeground(notif, includeMic = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !promo.micFgsAcquired) {
            micTransitionInProgress = false
            noiseCompensation.stop(NoiseCompensationBypassReason.PERMISSION_MISSING)
            runCatching { Log.e(TAG, "Refusing Virtual ANC: mic FGS type not acquired (${promo.failureReason})") }
            if (!hasAnyActiveFeature()) stopServiceCleanly()
            return
        }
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

    private fun stopServiceCleanly(isStickyNullIntent: Boolean = false) {
        if (!isForegroundStarted) {
            val notif = buildNotification(
                maxBoostController.state.value,
                sessionBrain.state.value,
                transparencyMonitor.state.value,
                noiseCompensation.state.value,
            )
            promoteForeground(notif, includeMic = false, isStickyNullIntent = isStickyNullIntent)
        }
        notificationObserverJob?.cancel()
        if (isForegroundStarted) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        }
        isForegroundStarted = false
        lastForegroundMicActive = null
        stopSelf()
    }

    private fun hasAnyNonMicActiveFeature(): Boolean {
        val boost = maxBoostController.state.value
        val brain = sessionBrain.state.value
        return boost.volumeBoostEnabled ||
            brain.nightModeEnabled ||
            brain.systemMuted ||
            brain.bassStrength > 0 ||
            (!brain.eqBypass && (kotlin.math.abs(brain.preampDb) > 0.05f || brain.eqBandsDb.any { kotlin.math.abs(it) > 0.05f }))
    }

    private fun hasAnyActiveFeature(): Boolean {
        val transp = transparencyMonitor.state.value
        val noiseComp = noiseCompensation.state.value
        return hasAnyNonMicActiveFeature() ||
            transp.isEnabled ||
            transp.isSuspendedForInterruption ||
            noiseComp.isEnabled
    }

    private fun hasAnyMicPermission(): Boolean =
        transparencyMonitor.hasMicPermission() || noiseCompensation.hasMicPermission()

    private fun currentProcessImportance(): Int {
        val am = getSystemService(ActivityManager::class.java) ?: return ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE
        val pid = Process.myPid()
        return am.runningAppProcesses?.firstOrNull { it.pid == pid }?.importance
            ?: ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE
    }

    private fun needsMicrophoneType(transp: TransparencyUiState, noiseComp: NoiseCompensationUiState): Boolean =
        ((transp.isEnabled || transp.isSuspendedForInterruption) && transparencyMonitor.hasMicPermission()) ||
            (noiseComp.isEnabled && noiseCompensation.hasMicPermission())

    private fun promoteForeground(
        notif: Notification,
        includeMic: Boolean,
        isStickyNullIntent: Boolean = false,
    ): FgsPromotionResult {
        val result = BoosterFgsMicLifecyclePolicy.promoteWithFallback(
            sdkInt = Build.VERSION.SDK_INT,
            includeMic = includeMic,
            hasMicPermission = hasAnyMicPermission(),
            isStickyNullIntent = isStickyNullIntent,
            processImportance = currentProcessImportance(),
            alreadyHoldingMicFgs = lastForegroundMicActive == true,
            startForegroundWithType = { fgsType ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && fgsType != BoosterFgsMicLifecyclePolicy.FGS_TYPE_NONE) {
                    startForeground(NOTIFICATION_ID, notif, fgsType)
                } else {
                    startForeground(NOTIFICATION_ID, notif)
                }
            },
            onFallbackNotify = {
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notif)
            },
            onWarn = { msg, err ->
                val safeMsg = HorusLog.redactSecrets(msg)
                runCatching {
                    if (BuildConfig.DEBUG) Log.w(TAG, safeMsg, err) else Log.w(TAG, "$safeMsg (${err.javaClass.simpleName})")
                }
            },
        )
        isForegroundStarted = result.foregroundStarted
        lastForegroundMicActive = if (result.foregroundStarted) result.micFgsAcquired else null
        return result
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
                // H2: Detect runtime RECORD_AUDIO revocation while mic mode is active and tear down safely.
                val micFeatureActive = transp.isEnabled || transp.isSuspendedForInterruption || noiseComp.isEnabled
                if (micFeatureActive && !hasAnyMicPermission()) {
                    transparencyMonitor.refreshPermission()
                    noiseCompensation.refreshPermission()
                    activeMicCoordinator.switchToAsync(ActiveMicMode.OFF, "Microphone permission revoked")
                    if (transp.isEnabled || transp.isSuspendedForInterruption) {
                        transparencyMonitor.reportMicPermissionDenied()
                    }
                }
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
                    val promo = promoteForeground(notif, needsMic)
                    if (needsMic && !micTransitionInProgress &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                        !promo.micFgsAcquired
                    ) {
                        activeMicCoordinator.switchToAsync(
                            ActiveMicMode.OFF,
                            promo.failureReason ?: "Microphone foreground service lost",
                        )
                    }
                } else {
                    postNotificationIfChanged(notificationStateKey(boost, brain, transp, noiseComp), notif)
                }
            }
        }
    }

    override fun onDestroy() {
        if (activeMicCoordinator.mode.value != ActiveMicMode.OFF) {
            activeMicCoordinator.switchToAsync(ActiveMicMode.OFF, "Foreground service destroyed")
        }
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
