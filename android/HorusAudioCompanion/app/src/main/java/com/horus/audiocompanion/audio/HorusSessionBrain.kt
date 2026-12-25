package com.horus.audiocompanion.audio

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.audio.boost.AndroidDumpsysAudioRunner
import com.horus.audiocompanion.audio.boost.AndroidOemDualEngineFactory
import com.horus.audiocompanion.audio.boost.AndroidPlaybackActivitySource
import com.horus.audiocompanion.audio.boost.AndroidReflectiveShizukuBridge
import com.horus.audiocompanion.audio.boost.ArbitrationDecision
import com.horus.audiocompanion.audio.boost.AudioEffectArbitrator
import com.horus.audiocompanion.audio.boost.AudioEffectBackend
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.HorusAudioArbitrationFlags
import com.horus.audiocompanion.audio.boost.HorusEffectOwner
import com.horus.audiocompanion.audio.boost.BoostActivationState
import com.horus.audiocompanion.audio.boost.BoostPolicyTier
import com.horus.audiocompanion.audio.boost.BoostZone
import com.horus.audiocompanion.audio.boost.BroadcastRateLimiter
import com.horus.audiocompanion.audio.boost.DeviceRouteKey
import com.horus.audiocompanion.audio.boost.DeviceTruthProbeRecord
import com.horus.audiocompanion.audio.boost.DeviceTruthProbeSerializer
import com.horus.audiocompanion.audio.boost.EnhancedTrackingUiState
import com.horus.audiocompanion.audio.boost.ExternalSessionEventKind
import com.horus.audiocompanion.audio.boost.ExtremeBoostOptIn
import com.horus.audiocompanion.audio.boost.HorusBoostPolicy
import com.horus.audiocompanion.audio.boost.HorusBoostStatusMapper
import com.horus.audiocompanion.audio.boost.HorusDeviceTruthProbeRunner
import com.horus.audiocompanion.audio.boost.HorusEnhancedSessionTracker
import com.horus.audiocompanion.audio.boost.HorusExtremeBoostCurve
import com.horus.audiocompanion.audio.boost.HorusOemAudioDiagnostics
import com.horus.audiocompanion.audio.boost.HorusOemDualEngineCoordinator
import com.horus.audiocompanion.audio.boost.HorusOemSessionOrchestrator
import com.horus.audiocompanion.audio.boost.HorusPlaybackCaptureController
import com.horus.audiocompanion.audio.boost.HorusShizukuSessionDiscovery
import com.horus.audiocompanion.audio.boost.HorusVolumeBoostEngine
import com.horus.audiocompanion.audio.boost.ManagedSessionEntry
import com.horus.audiocompanion.audio.boost.NormalizedExternalSessionEvent
import com.horus.audiocompanion.audio.boost.OemEngineTelemetry
import com.horus.audiocompanion.audio.boost.OemProfileSwitchResult
import com.horus.audiocompanion.audio.boost.OemSessionAdmissionResult
import com.horus.audiocompanion.audio.boost.PerAppBoostOutcome
import com.horus.audiocompanion.audio.boost.PerAppExternalBoostUiModel
import com.horus.audiocompanion.audio.boost.PlaybackCaptureUiState
import com.horus.audiocompanion.audio.boost.SessionDiscoverySource
import com.horus.audiocompanion.audio.boost.SessionZeroStackingProbeResult
import com.horus.audiocompanion.audio.boost.ShizukuDiscoveryUiState
import com.horus.audiocompanion.audio.boost.SpoofedBroadcastValidator
import com.horus.audiocompanion.audio.boost.TruthProbeEvaluator
import com.horus.audiocompanion.audio.boost.TruthProbeFailureReason
import com.horus.audiocompanion.data.HorusPreferencesRepository
import com.horus.audiocompanion.engine.HorusLog
import com.horus.audiocompanion.service.HorusMediaNotificationListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SessionEffectTier {
    TIER_1_HORUS_PLAYER,
    TIER_2_ANNOUNCED_SESSION,
    TIER_3_GLOBAL_MIX_PROBE,
    TIER_4_ROOT_MODULE,
    TIER_SHIZUKU_DISCOVERY,
    TIER_EXPERIMENTAL_CAPTURE,
}

enum class SessionEffectResult {
    PENDING,
    STANDBY,
    APPLIED,
    REFUSED,
    UNSUPPORTED,
    FAILED,
    CLOSED,
}

data class ExternalAppSessionStatus(
    val packageName: String,
    val audioSessionId: Int,
    val tier: SessionEffectTier,
    val result: SessionEffectResult,
    val reason: String,
    val updatedAtMs: Long,
    val configuredGainDb: Float = 0.0f,
    val measuredDeltaDb: Float? = null,
    val discoverySource: SessionDiscoverySource = SessionDiscoverySource.BROADCAST_OPEN_EFFECT_SESSION,
)

data class SessionBrainUiState(
    val activePlaybackCount: Int = 0,
    val activeRouteKey: DeviceRouteKey = DeviceRouteKey("unknown", "unknown", 0, "Phone Speaker"),
    val tier1Status: String = "Tier 1 (HORUS Music & Video): ACTIVE via SoftwarePcmProcessor + HorusMedia3AudioProcessor (-1.0 dBTP)",
    val tier3ProbeStatus: String = "Tier 3 (Session-0 Global Mix): awaiting route calibration",
    val tier3GlobalMixEnabled: Boolean = false,
    val tier4RootStatus: String = "Tier 4 (Shizuku Non-Root Discovery): DISABLED (opt-in; never requests root)",
    val externalSessions: List<ExternalAppSessionStatus> = emptyList(),
    val perAppResults: List<PerAppExternalBoostUiModel> = emptyList(),
    val currentRouteProbe: DeviceTruthProbeRecord? = null,
    val shizukuState: ShizukuDiscoveryUiState = ShizukuDiscoveryUiState(),
    val playbackCaptureState: PlaybackCaptureUiState = PlaybackCaptureUiState(),
    val lastSafetyReleaseNotice: String? = null,
    val calibrationConsentState: String = "UNSET",
    val isCalibrating: Boolean = false,
    val calibrationFailureReason: TruthProbeFailureReason = TruthProbeFailureReason.NONE,
    val stackingProbeResult: SessionZeroStackingProbeResult? = null,
    val engineActivationState: BoostActivationState = BoostActivationState.OFF,
    val engineActiveStatus: AudioEffectStatus = AudioEffectStatus.DISABLED,
    val engineActiveBackend: AudioEffectBackend = AudioEffectBackend.NONE,
    val engineConfiguredGainDb: Float = 0.0f,
    val boostPowerTier: com.horus.audiocompanion.audio.boost.HorusBoostPowerTier = com.horus.audiocompanion.audio.boost.HorusBoostPowerTier.CLEAN_STUDIO,
    val lastReadBackGainMb: Int? = null,
    val eqAllBandGainMb: Int = 0,
    val activeEffectCount: Int = 0,
    val halMaxGainMbProbed: Int? = null,
    val vendorGainClamped: Boolean = false,
    val effectHasControl: Boolean = false,
    val lastSuccessfulInitAtMs: Long? = null,
    val engineFailureReason: String? = null,
    val bassStrength: Int = 0,
    val nightModeEnabled: Boolean = false,
    val systemMuted: Boolean = false,
    val preampDb: Float = 0.0f,
    val eqBandsDb: List<Float> = List(10) { 0.0f },
    val eqBypass: Boolean = true,
    val virtualSpeechLiftDb: Float = 0.0f,
    val virtualBassLiftDb: Float = 0.0f,
    val oemTelemetry: OemEngineTelemetry = OemEngineTelemetry(),
    val enhancedTrackingState: EnhancedTrackingUiState = EnhancedTrackingUiState(),
    val genesisMasteringConfig: com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig =
        com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig(),
    val genesisDolbyDetected: Boolean = false,
    val genesisInGainReadbackDb: Float? = null,
    val genesisLimPostReadbackDb: Float? = null,
    val genesisTotalCumulativeDb: Float? = null,
    val genesisStageBreakdown: String = "",
)

/**
 * Pure JVM-testable tracker for third-party audio effect sessions (Tier 2 + Shizuku + Unannounced + Active Playbacks).
 */
class SessionBrainStateTracker {
    private val sessions = linkedMapOf<Pair<String, Int>, ExternalAppSessionStatus>()
    private val unannouncedPackages = linkedSetOf<String>()
    private var activePlaybackConfigLabels: List<String> = emptyList()

    @Synchronized
    fun onSessionOpened(
        packageName: String?,
        audioSessionId: Int,
        result: SessionEffectResult,
        reason: String,
        nowMs: Long = System.currentTimeMillis(),
        tier: SessionEffectTier = SessionEffectTier.TIER_2_ANNOUNCED_SESSION,
        configuredGainDb: Float = 0.0f,
        measuredDeltaDb: Float? = null,
        discoverySource: SessionDiscoverySource = SessionDiscoverySource.BROADCAST_OPEN_EFFECT_SESSION,
    ): List<ExternalAppSessionStatus> {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || audioSessionId <= 0) return snapshot()
        unannouncedPackages.remove(pkg)
        sessions[pkg to audioSessionId] = ExternalAppSessionStatus(
            packageName = pkg,
            audioSessionId = audioSessionId,
            tier = tier,
            result = result,
            reason = reason.ifBlank { "Session status updated (${result.name})" },
            updatedAtMs = nowMs,
            configuredGainDb = configuredGainDb,
            measuredDeltaDb = measuredDeltaDb,
            discoverySource = discoverySource,
        )
        return snapshot()
    }

    @Synchronized
    fun recordRefusedBroadcast(
        packageName: String,
        audioSessionId: Int,
        reason: String,
        nowMs: Long = System.currentTimeMillis(),
    ): List<ExternalAppSessionStatus> {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return snapshot()
        val key = pkg to audioSessionId.coerceAtLeast(0)
        sessions[key] = ExternalAppSessionStatus(
            packageName = pkg,
            audioSessionId = audioSessionId.coerceAtLeast(0),
            tier = SessionEffectTier.TIER_2_ANNOUNCED_SESSION,
            result = SessionEffectResult.REFUSED,
            reason = reason.ifBlank { "Broadcast rejected by SpoofedBroadcastValidator" },
            updatedAtMs = nowMs,
        )
        return snapshot()
    }

    @Synchronized
    fun onSessionClosed(
        packageName: String?,
        audioSessionId: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): List<ExternalAppSessionStatus> {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || audioSessionId <= 0) return snapshot()
        val key = pkg to audioSessionId
        val existing = sessions[key]
        if (existing != null) {
            sessions[key] = existing.copy(
                result = SessionEffectResult.CLOSED,
                reason = "Session closed by $pkg",
                updatedAtMs = nowMs,
            )
        }
        return snapshot()
    }

    @Synchronized
    fun updateObservedMediaPackages(
        activeMediaPackages: Set<String>,
        ownPackageName: String = "com.horus.audiocompanion",
    ) {
        unannouncedPackages.clear()
        val announcedPkgs = sessions.values
            .filter { it.result != SessionEffectResult.CLOSED }
            .map { it.packageName }
            .toSet()
        activeMediaPackages
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != ownPackageName && it !in announcedPkgs }
            .forEach { unannouncedPackages.add(it) }
    }

    @Synchronized
    fun syncFromEngineSessions(entries: List<ManagedSessionEntry>): List<ExternalAppSessionStatus> {
        entries.forEach { entry ->
            val pkg = entry.packageIdentity.packageName
            val sid = entry.sessionId.id
            if (pkg.isBlank() || sid <= 0) return@forEach
            val (result, reason) = mapVerifiedEngineOutcome(entry)
            val tier = when (entry.discoverySource) {
                SessionDiscoverySource.SHIZUKU_DUMPSYS_AUDIO -> SessionEffectTier.TIER_SHIZUKU_DISCOVERY
                SessionDiscoverySource.EXPERIMENTAL_SESSION_ZERO -> SessionEffectTier.TIER_3_GLOBAL_MIX_PROBE
                SessionDiscoverySource.EXPERIMENTAL_PLAYBACK_CAPTURE -> SessionEffectTier.TIER_EXPERIMENTAL_CAPTURE
                else -> SessionEffectTier.TIER_2_ANNOUNCED_SESSION
            }
            unannouncedPackages.remove(pkg)
            sessions[pkg to sid] = ExternalAppSessionStatus(
                packageName = pkg,
                audioSessionId = sid,
                tier = tier,
                result = result,
                reason = reason,
                updatedAtMs = entry.updatedAtMs,
                configuredGainDb = entry.appliedGainDb,
                measuredDeltaDb = entry.measuredDeltaDb,
                discoverySource = entry.discoverySource,
            )
        }
        return snapshot()
    }

    @Synchronized
    fun clearActiveOnRouteSafety(reason: String, nowMs: Long = System.currentTimeMillis()): List<ExternalAppSessionStatus> {
        sessions.keys.toList().forEach { key ->
            val existing = sessions[key] ?: return@forEach
            if (existing.result != SessionEffectResult.CLOSED) {
                sessions[key] = existing.copy(
                    result = SessionEffectResult.CLOSED,
                    configuredGainDb = 0.0f,
                    reason = reason,
                    updatedAtMs = nowMs,
                )
            }
        }
        return snapshot()
    }

    @Synchronized
    fun snapshot(): List<ExternalAppSessionStatus> = sessions.values.toList()

    @Synchronized
    fun updateActivePlaybackLabels(labels: List<String>) {
        activePlaybackConfigLabels = labels.distinct()
    }

    /**
     * Produces the strict 5-state per-app UI list (WP1.8):
     * NOT_ANNOUNCED / PENDING / APPLIED(+dB measured) / REFUSED(reason) / UNSUPPORTED(reason).
     */
    @Synchronized
    fun perAppSnapshot(
        nowMs: Long = System.currentTimeMillis(),
        sessionZeroActive: Boolean = false,
        sessionZeroConfiguredDb: Float = 0.0f,
        sessionZeroMeasuredDeltaDb: Float? = null,
        sessionZeroFailureReason: TruthProbeFailureReason = TruthProbeFailureReason.NONE,
    ): List<PerAppExternalBoostUiModel> {
        val list = mutableListOf<PerAppExternalBoostUiModel>()
        val coveredPkgs = mutableSetOf<String>()
        sessions.values.forEach { s ->
            coveredPkgs += s.packageName
            val outcome = when (s.result) {
                SessionEffectResult.PENDING, SessionEffectResult.STANDBY -> PerAppBoostOutcome.PENDING
                SessionEffectResult.APPLIED -> PerAppBoostOutcome.APPLIED
                SessionEffectResult.REFUSED, SessionEffectResult.FAILED -> PerAppBoostOutcome.REFUSED
                SessionEffectResult.UNSUPPORTED -> PerAppBoostOutcome.UNSUPPORTED
                SessionEffectResult.CLOSED -> PerAppBoostOutcome.NOT_ANNOUNCED
            }
            val cleanReason = s.reason.trim().takeIf { it.isNotEmpty() && it != "UNSUPPORTED" }
                ?: "Session state=${s.result.name} on audioSessionId=${s.audioSessionId}"
            list += PerAppExternalBoostUiModel(
                packageName = s.packageName,
                audioSessionId = s.audioSessionId.takeIf { it > 0 },
                outcome = outcome,
                configuredGainDb = s.configuredGainDb,
                measuredDeltaDb = s.measuredDeltaDb,
                discoverySource = s.discoverySource,
                reason = cleanReason,
                updatedAtMs = s.updatedAtMs,
            )
        }
        val activeUnannounced = buildList {
            addAll(unannouncedPackages)
            if (isEmpty() && sessions.values.none { it.result == SessionEffectResult.APPLIED }) {
                addAll(activePlaybackConfigLabels)
            }
        }.filterNot { it in coveredPkgs }

        activeUnannounced.forEach { pkg ->
            if (sessionZeroActive && sessionZeroConfiguredDb > 0.0f) {
                list += HorusBoostStatusMapper.mapPerAppStatus(
                    packageName = pkg,
                    audioSessionId = 0,
                    announced = true,
                    pending = false,
                    effectStatus = AudioEffectStatus.ENABLED,
                    configuredGainDb = sessionZeroConfiguredDb,
                    measuredDeltaDb = sessionZeroMeasuredDeltaDb,
                    discoverySource = SessionDiscoverySource.EXPERIMENTAL_SESSION_ZERO,
                    rawReason = "Reached via calibrated Session-0 output mixer (no per-app broadcast required)",
                    updatedAtMs = nowMs,
                )
            } else if (sessionZeroFailureReason != TruthProbeFailureReason.NONE &&
                sessionZeroFailureReason != TruthProbeFailureReason.CONSENT_REQUIRED &&
                sessionZeroFailureReason != TruthProbeFailureReason.ROUTE_CHANGED_RECALIBRATING
            ) {
                list += HorusBoostStatusMapper.mapPerAppStatus(
                    packageName = pkg,
                    audioSessionId = null,
                    announced = true,
                    pending = false,
                    effectStatus = AudioEffectStatus.UNSUPPORTED,
                    configuredGainDb = 0.0f,
                    measuredDeltaDb = null,
                    discoverySource = SessionDiscoverySource.MEDIA_NOTIFICATION_ONLY,
                    rawReason = "Session-0 unavailable (${sessionZeroFailureReason.name}) and app did not broadcast OPEN_AUDIO_EFFECT_CONTROL_SESSION",
                    updatedAtMs = nowMs,
                )
            } else {
                list += HorusBoostStatusMapper.mapPerAppStatus(
                    packageName = pkg,
                    audioSessionId = null,
                    announced = false,
                    pending = false,
                    effectStatus = null,
                    configuredGainDb = 0.0f,
                    measuredDeltaDb = null,
                    discoverySource = SessionDiscoverySource.MEDIA_NOTIFICATION_ONLY,
                    rawReason = "Playback detected, but app did not announce ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION",
                    updatedAtMs = nowMs,
                )
            }
        }
        return list
    }

    /**
     * Maps a verified [ManagedSessionEntry] outcome from [HorusVolumeBoostEngine] into an honest
     * [SessionEffectResult]. Never reports [SessionEffectResult.APPLIED] unless the effect was
     * created, enabled, and verified (`AudioEffectStatus.ENABLED`).
     */
    fun mapVerifiedEngineOutcome(entry: ManagedSessionEntry): Pair<SessionEffectResult, String> = when (entry.status) {
        AudioEffectStatus.ENABLED ->
            SessionEffectResult.APPLIED to
                "Verified ${entry.backend.name} active (+${"%.1f".format(entry.appliedGainDb)} dB)"
        AudioEffectStatus.CREATED, AudioEffectStatus.DISABLED ->
            SessionEffectResult.STANDBY to
                "Attached (${entry.backend.name}), boost standby (+0.0 dB)"
        AudioEffectStatus.UNSUPPORTED ->
            SessionEffectResult.UNSUPPORTED to "Unsupported{${entry.reason}}"
        AudioEffectStatus.CONTROL_NOT_GRANTED ->
            SessionEffectResult.REFUSED to "ControlLost{${entry.reason}}"
        AudioEffectStatus.RELEASED ->
            SessionEffectResult.CLOSED to "Session released"
        else ->
            SessionEffectResult.FAILED to "Failed{${entry.status.name}: ${entry.reason}}"
    }
}

/**
 * Pure JVM-testable coordinator for truthful async third-party session attachment (Tier 2 & Shizuku):
 * 1) Ignores HORUS own package to guarantee Tier 1 software DSP never double-stacks with native effects.
 * 2) Records [SessionEffectResult.PENDING] immediately (never optimistic APPLIED).
 * 3) Transitions to [SessionEffectResult.APPLIED] ONLY after create + enable + verify succeed,
 *    [SessionEffectResult.STANDBY] when attached while boost is OFF/0 dB, or
 *    [SessionEffectResult.FAILED] / [SessionEffectResult.UNSUPPORTED] / [SessionEffectResult.REFUSED].
 */
object HorusSessionAttachCoordinator {
    fun openSessionAsync(
        tracker: SessionBrainStateTracker,
        boostEngine: HorusVolumeBoostEngine,
        packageName: String,
        sessionId: Int,
        ownPackageName: String = "com.horus.audiocompanion",
        discoverySource: SessionDiscoverySource = SessionDiscoverySource.BROADCAST_OPEN_EFFECT_SESSION,
        measuredDeltaDb: Float? = null,
        onStateUpdated: (List<ExternalAppSessionStatus>) -> Unit,
    ) {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || sessionId <= 0) return
        if (pkg == ownPackageName) return

        val tier = if (discoverySource == SessionDiscoverySource.SHIZUKU_DUMPSYS_AUDIO) {
            SessionEffectTier.TIER_SHIZUKU_DISCOVERY
        } else {
            SessionEffectTier.TIER_2_ANNOUNCED_SESSION
        }

        val pendingList = tracker.onSessionOpened(
            packageName = pkg,
            audioSessionId = sessionId,
            result = SessionEffectResult.PENDING,
            reason = "Pending effect creation and verification on session $sessionId",
            tier = tier,
            discoverySource = discoverySource,
        )
        onStateUpdated(pendingList)

        boostEngine.onThirdPartySessionOpened(
            pkgName = pkg,
            rawSessionId = sessionId,
            discoverySource = discoverySource,
            measuredDeltaDb = measuredDeltaDb,
        ) { entry ->
            val (verifiedResult, verifiedReason) = tracker.mapVerifiedEngineOutcome(entry)
            val updated = tracker.onSessionOpened(
                packageName = pkg,
                audioSessionId = sessionId,
                result = verifiedResult,
                reason = verifiedReason,
                tier = tier,
                configuredGainDb = entry.appliedGainDb,
                measuredDeltaDb = entry.measuredDeltaDb,
                discoverySource = entry.discoverySource,
            )
            onStateUpdated(updated)
        }
    }

    fun closeSession(
        tracker: SessionBrainStateTracker,
        boostEngine: HorusVolumeBoostEngine,
        packageName: String,
        sessionId: Int,
        onStateUpdated: (List<ExternalAppSessionStatus>) -> Unit,
    ) {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || sessionId <= 0) return
        boostEngine.onThirdPartySessionClosed(pkg, sessionId)
        onStateUpdated(tracker.onSessionClosed(pkg, sessionId))
    }

    fun syncBoostParameters(
        boostEngine: HorusVolumeBoostEngine,
        enabled: Boolean,
        percent: Int,
    ) {
        boostEngine.setIntensity(percent.coerceIn(0, 100))
        boostEngine.setMasterEnabled(enabled)
    }
}

/**
 * Thread-safe, idempotent lifecycle guard for [HorusSessionBrain]'s dynamic broadcast receivers
 * and [AudioManager] device/playback callbacks (H3).
 *
 * Guarantees:
 * - Concurrent or repeated [ensureRegistered] calls (across service restarts, activity recreations,
 *   or route changes) register each callback at most once (zero duplicate registrations).
 * - [unregisterAll] unregisters only currently-registered callbacks and is idempotent.
 * - [release] permanently seals the guard so post-release [ensureRegistered] calls are ignored
 *   and late callback deliveries can detect `!isActive`.
 */
internal class SessionCallbackRegistrar(
    private val registerEffectReceiver: () -> Unit,
    private val unregisterEffectReceiver: () -> Unit,
    private val registerNoisyReceiver: () -> Unit,
    private val unregisterNoisyReceiver: () -> Unit,
    private val registerDeviceCallback: () -> Unit,
    private val unregisterDeviceCallback: () -> Unit,
    private val registerPlaybackCallback: () -> Unit,
    private val unregisterPlaybackCallback: () -> Unit,
) {
    private val lock = Any()

    private var effectRegistered = false
    private var noisyRegistered = false
    private var deviceCallbackRegistered = false
    private var playbackCallbackRegistered = false

    @Volatile
    var isReleased: Boolean = false
        private set

    val isPlaybackCallbackRegistered: Boolean
        get() = synchronized(lock) { playbackCallbackRegistered }

    val isActive: Boolean
        get() = synchronized(lock) { !isReleased && playbackCallbackRegistered }

    fun ensureRegistered(): Boolean = synchronized(lock) {
        if (isReleased) return false
        if (!effectRegistered) {
            if (runCatching { registerEffectReceiver() }.isSuccess) {
                effectRegistered = true
            }
        }
        if (!noisyRegistered) {
            if (runCatching { registerNoisyReceiver() }.isSuccess) {
                noisyRegistered = true
            }
        }
        if (!deviceCallbackRegistered) {
            if (runCatching { registerDeviceCallback() }.isSuccess) {
                deviceCallbackRegistered = true
            }
        }
        if (!playbackCallbackRegistered) {
            if (runCatching { registerPlaybackCallback() }.isSuccess) {
                playbackCallbackRegistered = true
            }
        }
        true
    }

    fun unregisterAll() = synchronized(lock) {
        if (effectRegistered) {
            runCatching { unregisterEffectReceiver() }
            effectRegistered = false
        }
        if (noisyRegistered) {
            runCatching { unregisterNoisyReceiver() }
            noisyRegistered = false
        }
        if (deviceCallbackRegistered) {
            runCatching { unregisterDeviceCallback() }
            deviceCallbackRegistered = false
        }
        if (playbackCallbackRegistered) {
            runCatching { unregisterPlaybackCallback() }
            playbackCallbackRegistered = false
        }
    }

    fun release() = synchronized(lock) {
        isReleased = true
        unregisterAll()
    }
}

/**
 * Session Brain (Unified External-App Boost Coordinator):
 * - Tier 1: HORUS Music & Video via SoftwarePcmProcessor + HorusMedia3AudioProcessor (-1.0 dBTP).
 * - Tier 2: Dynamically listens to ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION, validates against
 *           [SpoofedBroadcastValidator] + [BroadcastRateLimiter], attaches via [HorusVolumeBoostEngine],
 *           and publishes strict 5-state [PerAppExternalBoostUiModel] results.
 * - Tier 3 (Opt-In Measured Session-0): Enabled ONLY if [HorusDeviceTruthProbeRunner] measured a real
 *           digital level delta on the exact active `(manufacturer, model, androidSdk, outputRoute)`.
 * - Tier 4 (Opt-In Shizuku): Non-root `dumpsys audio` active session discovery (OFF by default).
 * - Tier 5 (Opt-In Experimental Capture): `AudioPlaybackCapture` + `-1.0 dBTP` re-render (OFF by default).
 * - Safety (Task 9): Instantly releases external handles & drops boost on route change / headset disconnect.
 */
class HorusSessionBrain(
    private val context: Context,
    private val boostEngine: HorusVolumeBoostEngine? = null,
    private val prefs: HorusPreferencesRepository? = null,
    private val onRouteSafetyDisconnect: ((String) -> Unit)? = null,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(
        SessionBrainUiState(activeRouteKey = DeviceRouteKey.current(detectActiveOutputRouteLabel())),
    )
    val state: StateFlow<SessionBrainUiState> = _state.asStateFlow()

    private val tracker = SessionBrainStateTracker()
    private val oemOrchestrator = HorusOemSessionOrchestrator(ownPackageName = context.packageName)
    private val oemDualEngineCoordinator = HorusOemDualEngineCoordinator(
        factory = AndroidOemDualEngineFactory(),
        orchestrator = oemOrchestrator,
    )
    private val enhancedSessionTracker = HorusEnhancedSessionTracker(
        runner = AndroidDumpsysAudioRunner(context),
        ownPackageName = context.packageName,
    )
    private val broadcastRateLimiter = BroadcastRateLimiter(maxEventsPerWindow = 12, windowMs = 10_000L)
    private val spoofValidator = SpoofedBroadcastValidator(
        activitySource = AndroidPlaybackActivitySource(context),
        rateLimiter = broadcastRateLimiter,
        ownPackageName = context.packageName,
    )
    private val shizukuDiscovery = HorusShizukuSessionDiscovery(
        bridge = AndroidReflectiveShizukuBridge(context),
        ownPackageName = context.packageName,
    )
    val playbackCaptureController = HorusPlaybackCaptureController()
    val controlCoordinator = com.horus.audiocompanion.audio.control.HorusControlCoordinator()
    val hapticBassEngine = com.horus.audiocompanion.audio.dsp.HorusHapticBassSyncEngine(
        gateway = com.horus.audiocompanion.audio.dsp.AndroidHapticEventGateway(context),
    )
    val effectArbitrator = AudioEffectArbitrator(
        initialRouteKey = DeviceRouteKey.current(detectActiveOutputRouteLabel()),
    )

    private val probeRecordsByKey = linkedMapOf<String, DeviceTruthProbeRecord>()
    private val attachedEnhancers = mutableMapOf<Int, LoudnessEnhancer>()
    private val attachedDynamics = mutableMapOf<Int, DynamicsProcessing>()
    private var lastKnownRouteLabel: String = detectActiveOutputRouteLabel()
    private var lastObservedSampleRateHz: Int = 0
    @Volatile private var calibrationConsentCache: String = "UNSET"
    @Volatile private var horusOwnPlaybackActive: Boolean = false
    @Volatile private var savedMusicVolumeBeforeMute: Int? = null
    private var calibrationJob: Job? = null
    private var a2dpReattachJob: Job? = null

    /**
     * WP-02.01C: Single receiver ownership.
     * HorusPlaybackService is the SOLE Android BroadcastReceiver owner for external
     * ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION intents and forwards normalized events here.
     */
    fun onExternalEffectSessionEvent(event: NormalizedExternalSessionEvent) {
        if (callbackRegistrar.isReleased) return
        when (event.kind) {
            ExternalSessionEventKind.OPEN -> {
                val admission = oemOrchestrator.open(
                    packageName = event.packageName,
                    sessionId = event.sessionId,
                    senderPackage = event.senderPackage,
                    senderUid = event.senderUid,
                    nowMs = event.receivedAtMs,
                )
                if (admission is OemSessionAdmissionResult.Accepted) {
                    val sid = admission.session.sessionId
                    val pkg = admission.session.packageName
                    val engState = boostEngine?.state?.value
                    val prodEnabled = engState?.masterEnabled == true
                    val prodGainDb = if (prodEnabled) engState?.targetGainDb?.db ?: 0.0f else 0.0f
                    if (HorusAudioArbitrationFlags.enableAudioEffectArbitrator) {
                        val routeKey = effectArbitrator.activeRouteKey
                        val routeGen = effectArbitrator.activeRouteGeneration
                        val oemDecision = effectArbitrator.acquire(
                            audioSessionId = sid,
                            requestedOwner = HorusEffectOwner.OEM_DUAL_ENGINE,
                            routeKey = routeKey,
                            routeGeneration = routeGen,
                            packageName = pkg,
                            releaseCallback = { oemDualEngineCoordinator.detachSession(sid) },
                        )
                        if (oemDecision is ArbitrationDecision.Granted) {
                            val oemSnap = oemDualEngineCoordinator.attachSession(
                                sessionId = sid,
                                gainDb = prodGainDb,
                                enabled = prodEnabled,
                            )
                            val oemHandle = oemDualEngineCoordinator.activeHandleFor(sid)
                            if (oemHandle != null && !oemHandle.isReleased()) {
                                val res = if (prodEnabled && oemHandle.isEnabled() && oemHandle.hasControl()) {
                                    SessionEffectResult.APPLIED
                                } else {
                                    SessionEffectResult.STANDBY
                                }
                                val updated = tracker.onSessionOpened(
                                    packageName = pkg,
                                    audioSessionId = sid,
                                    result = res,
                                    reason = "Arbitrated single-owner OEM_DUAL_ENGINE (${oemSnap.activeEngine.name}; external=${oemDecision.lease.externalEffectState.name})",
                                    configuredGainDb = if (res == SessionEffectResult.APPLIED) prodGainDb else 0.0f,
                                    discoverySource = event.discoverySource,
                                )
                                _state.update { cur ->
                                    val next = cur.copy(externalSessions = updated)
                                    next.copy(perAppResults = buildPerAppSnapshot(next))
                                }
                            } else {
                                // OEM dual-engine could not attach; release lease and fall back cleanly to VOLUME_BOOST_ENGINE
                                effectArbitrator.releaseSession(sid, expectedOwner = HorusEffectOwner.OEM_DUAL_ENGINE)
                                val vbDecision = effectArbitrator.acquire(
                                    audioSessionId = sid,
                                    requestedOwner = HorusEffectOwner.VOLUME_BOOST_ENGINE,
                                    routeKey = routeKey,
                                    routeGeneration = routeGen,
                                    packageName = pkg,
                                    releaseCallback = {
                                        boostEngine?.onThirdPartySessionClosed(pkg, sid)
                                        releaseSessionEffects(sid)
                                    },
                                )
                                if (vbDecision is ArbitrationDecision.Granted) {
                                    handleOpenSession(pkg, sid)
                                }
                            }
                        }
                    } else {
                        oemDualEngineCoordinator.attachSession(
                            sessionId = sid,
                            gainDb = prodGainDb,
                            enabled = prodEnabled,
                        )
                        handleOpenSession(pkg, sid)
                    }
                }
                refreshOemTelemetry()
            }
            ExternalSessionEventKind.CLOSE -> {
                val closed = oemOrchestrator.close(
                    packageName = event.packageName,
                    sessionId = event.sessionId,
                    senderPackage = event.senderPackage,
                    senderUid = event.senderUid,
                )
                if (HorusAudioArbitrationFlags.enableAudioEffectArbitrator) {
                    effectArbitrator.releaseSession(event.sessionId, invokeReleaseCallback = true)
                }
                oemDualEngineCoordinator.detachSession(event.sessionId)
                handleCloseSession(closed?.packageName ?: event.packageName, event.sessionId)
                refreshOemTelemetry()
            }
        }
    }

    private val becomingNoisyReceiver: BroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (callbackRegistrar.isReleased) return
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                handleRouteChangeSafety(isHeadsetDisconnect = true, trigger = "ACTION_AUDIO_BECOMING_NOISY")
            }
        }
    }

    private val audioDeviceCallback: AudioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (callbackRegistrar.isReleased) return
            val removedExternal = removedDevices?.any { isExternalOutputType(it.type) } == true
            if (removedExternal) {
                val devType = removedDevices?.firstOrNull { isExternalOutputType(it.type) }?.type ?: -1
                scheduleDebouncedA2dpReattach(devType, "AudioDeviceRemoved")
                handleRouteChangeSafety(isHeadsetDisconnect = true, trigger = "AudioDeviceRemoved")
            }
        }

        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (callbackRegistrar.isReleased) return
            val addedExternal = addedDevices?.any { isExternalOutputType(it.type) } == true
            if (addedExternal) {
                val devType = addedDevices?.firstOrNull { isExternalOutputType(it.type) }?.type ?: -1
                scheduleDebouncedA2dpReattach(devType, "AudioDeviceAdded")
                handleRouteChangeSafety(isHeadsetDisconnect = false, trigger = "AudioDeviceAdded")
            }
        }
    }

    /**
     * 350 ms debounced A2DP / BLE / Wired / USB Session-0 auto-reattach so Bluetooth Absolute Volume
     * and HAL route transitions never drop HORUS mastering boost.
     */
    private fun scheduleDebouncedA2dpReattach(deviceType: Int, trigger: String) {
        a2dpReattachJob?.cancel()
        a2dpReattachJob = scope.launch(Dispatchers.IO) {
            delay(350L)
            if (callbackRegistrar.isReleased) return@launch
            val routeLabel = detectActiveOutputRouteLabel()
            com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.genesisActiveRouteLabel = routeLabel
            controlCoordinator.updateObservedEnvironment(
                routeLabel = routeLabel,
                advanceRouteGeneration = true,
            )
            runCatching {
                android.util.Log.i("HorusBoost", "BT_A2DP_REATTACH route=$routeLabel type=$deviceType trigger=$trigger")
            }
            boostEngine?.reattachGlobalMix()
        }
    }

    private val playbackCallback: AudioManager.AudioPlaybackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            if (callbackRegistrar.isReleased) return
            val list = configs.orEmpty()
            val mediaConfigs = list.filter { cfg ->
                val usage = cfg.audioAttributes.usage
                usage == android.media.AudioAttributes.USAGE_MEDIA ||
                    usage == android.media.AudioAttributes.USAGE_GAME
            }
            val externalCount = if (horusOwnPlaybackActive || _state.value.isCalibrating) {
                (mediaConfigs.size - 1).coerceAtLeast(0)
            } else {
                mediaConfigs.size
            }
            val mediaLabels = mediaConfigs
                .take(externalCount)
                .mapIndexed { idx, cfg ->
                    val usageName = when (cfg.audioAttributes.usage) {
                        android.media.AudioAttributes.USAGE_GAME -> "Game Audio"
                        else -> "Media Stream"
                    }
                    "$usageName #${idx + 1}"
                }
            tracker.updateActivePlaybackLabels(mediaLabels)

            // WP1.7: Detect output sample-rate change and re-attach verified Session-0 cleanly
            val curSr = runCatching {
                audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 0
            }.getOrDefault(0)
            if (curSr > 0 && lastObservedSampleRateHz > 0 && curSr != lastObservedSampleRateHz) {
                HorusLog.log("HorusSessionBrain", "Sample rate changed $lastObservedSampleRateHz -> $curSr Hz; reattaching verified Session-0")
                boostEngine?.reattachGlobalMix()
            }
            if (curSr > 0) lastObservedSampleRateHz = curSr

            _state.update { cur ->
                cur.copy(
                    activePlaybackCount = list.size,
                    perAppResults = buildPerAppSnapshot(cur),
                )
            }
        }
    }

    private val callbackRegistrar: SessionCallbackRegistrar = SessionCallbackRegistrar(
        // WP-02.01C: External AudioEffect OPEN/CLOSE BroadcastReceiver is owned solely by HorusPlaybackService.
        registerEffectReceiver = {},
        unregisterEffectReceiver = {},
        registerNoisyReceiver = {
            val noisyFilter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(becomingNoisyReceiver, noisyFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(becomingNoisyReceiver, noisyFilter)
            }
        },
        unregisterNoisyReceiver = { context.unregisterReceiver(becomingNoisyReceiver) },
        registerDeviceCallback = { audioManager.registerAudioDeviceCallback(audioDeviceCallback, null) },
        unregisterDeviceCallback = { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) },
        registerPlaybackCallback = { audioManager.registerAudioPlaybackCallback(playbackCallback, null) },
        unregisterPlaybackCallback = { audioManager.unregisterAudioPlaybackCallback(playbackCallback) },
    )

    init {
        ensureReceiversRegistered()
        scope.launch {
            val raw = prefs?.deviceTruthProbesRaw?.first()
            val decoded = DeviceTruthProbeSerializer.decodeAll(raw)
            synchronized(probeRecordsByKey) {
                probeRecordsByKey.putAll(decoded)
            }
            val consent = prefs?.calibrationConsentState?.first() ?: "UNSET"
            calibrationConsentCache = consent
            _state.update { it.copy(calibrationConsentState = consent) }
            refreshRouteProbeState()
            // WP1.1: Automatic route calibration on startup (respecting consent & 7-day freshness)
            ensureRouteCalibrated(debounceMs = 0L, reason = "startup")
        }
        boostEngine?.let { engine ->
            scope.launch {
                engine.state.collect { engineUiState ->
                    val synced = if (engineUiState.activeSessions.isNotEmpty()) {
                        tracker.syncFromEngineSessions(engineUiState.activeSessions)
                    } else {
                        tracker.snapshot()
                    }
                    _state.update { cur ->
                        val next = cur.copy(
                            externalSessions = synced,
                            tier3GlobalMixEnabled = engineUiState.globalMixEnabled,
                            tier3ProbeStatus = "Tier 3 (Session-0): ${engineUiState.globalMixReason}",
                            engineActivationState = engineUiState.activationState,
                            engineActiveStatus = engineUiState.activeStatus,
                            engineActiveBackend = engineUiState.activeBackend,
                            engineConfiguredGainDb = if (engineUiState.masterEnabled) engineUiState.targetGainDb.db else 0.0f,
                            boostPowerTier = engineUiState.powerTier,
                            lastReadBackGainMb = engineUiState.readBackGainMb,
                            eqAllBandGainMb = engineUiState.eqAllBandGainMb,
                            activeEffectCount = engineUiState.activeEffectCount,
                            halMaxGainMbProbed = engineUiState.halMaxGainMbProbed,
                            vendorGainClamped = engineUiState.vendorClamped,
                            effectHasControl = engineUiState.hasControl,
                            lastSuccessfulInitAtMs = engineUiState.lastInitSuccessAtMs,
                            engineFailureReason = engineUiState.lastFailureReason,
                            genesisDolbyDetected = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisDolbyDetected,
                            genesisInGainReadbackDb = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisInGainReadbackDb,
                            genesisLimPostReadbackDb = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisLimPostReadbackDb,
                            genesisTotalCumulativeDb = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisTotalCumulativeDb,
                            genesisStageBreakdown = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisStageBreakdown,
                        )
                        next.copy(perAppResults = buildPerAppSnapshot(next))
                    }
                }
            }
        }
        scope.launch {
            HorusMediaNotificationListener.activeMediaPackages.collect { pkgs ->
                tracker.updateObservedMediaPackages(pkgs, ownPackageName = context.packageName)
                _state.update { cur -> cur.copy(perAppResults = buildPerAppSnapshot(cur)) }
            }
        }
        scope.launch {
            shizukuDiscovery.state.collect { sState ->
                _state.update {
                    it.copy(
                        shizukuState = sState,
                        tier4RootStatus = "Tier 4 (Shizuku): ${sState.status.name} — ${sState.detail}",
                    )
                }
            }
        }
        scope.launch {
            playbackCaptureController.state.collect { capState ->
                _state.update { it.copy(playbackCaptureState = capState) }
            }
        }
    }

    /**
     * Task 7 & H3: Thread-safe, idempotent receiver & callback registration callable on service
     * startup, activity recreation, route changes, and OEM `START_STICKY` process recreation so
     * registrations are neither lost nor duplicated.
     */
    fun ensureReceiversRegistered() {
        if (!callbackRegistrar.ensureRegistered()) return
        _state.update {
            it.copy(
                activePlaybackCount = runCatching { audioManager.activePlaybackConfigurations.size }.getOrDefault(0),
            )
        }
    }

    internal fun unregisterReceivers() {
        callbackRegistrar.unregisterAll()
    }

    fun setHorusOwnPlaybackActive(active: Boolean) {
        if (horusOwnPlaybackActive == active) return
        horusOwnPlaybackActive = active
        // Gate 1 (AUD-02): Strict mutual exclusion between Owned PCM DSP and Session-0 DynamicsProcessing
        com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.suppressSessionZeroForOwnedPcm = active
        controlCoordinator.updateObservedEnvironment(horusOwnsPcmPath = active)
        boostEngine?.let { eng ->
            syncUserGlobalStack(
                engine = eng,
                reason = if (active) "Session-0 suspended (HORUS-owned PCM DSP active)" else "Session-0 resumed (external audio)",
                boostEnabledOverride = if (active) false else eng.state.value.masterEnabled,
            )
        }
        val list = runCatching { audioManager.activePlaybackConfigurations }.getOrDefault(emptyList())
        playbackCallback.onPlaybackConfigChanged(list.toMutableList())
    }

    /**
     * R-03 (ISS-01): Claims exclusive ownership of an internal HORUS playback session for
     * [HorusEffectOwner.IN_APP_FLOAT32_PCM_DSP] (or [HorusEffectOwner.BYPASSED_PASSTHROUGH]),
     * deterministically displacing any competing native Android AudioEffect handles on [sessionId].
     */
    fun claimInternalPcmSession(
        sessionId: Int,
        isPassthrough: Boolean = false,
    ): ArbitrationDecision {
        val owner = if (isPassthrough) HorusEffectOwner.BYPASSED_PASSTHROUGH else HorusEffectOwner.IN_APP_FLOAT32_PCM_DSP
        return effectArbitrator.acquire(
            audioSessionId = sessionId,
            requestedOwner = owner,
            routeKey = effectArbitrator.activeRouteKey,
            routeGeneration = effectArbitrator.activeRouteGeneration,
            packageName = context.packageName,
        )
    }

    fun releaseInternalPcmSession(sessionId: Int) {
        effectArbitrator.releaseSession(sessionId, expectedOwner = HorusEffectOwner.IN_APP_FLOAT32_PCM_DSP, invokeReleaseCallback = false)
        effectArbitrator.releaseSession(sessionId, expectedOwner = HorusEffectOwner.BYPASSED_PASSTHROUGH, invokeReleaseCallback = false)
    }

    private fun buildPerAppSnapshot(cur: SessionBrainUiState): List<PerAppExternalBoostUiModel> {
        val engineState = boostEngine?.state?.value
        val s0Configured = if (cur.tier3GlobalMixEnabled && engineState?.masterEnabled == true) {
            HorusBoostPolicy.clampGainDbFor(
                requestedDb = engineState.targetGainDb.db,
                tier = engineState.policyTier,
                backend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
            ).db
        } else {
            0.0f
        }
        val s0Active = cur.tier3GlobalMixEnabled &&
            (engineState?.masterEnabled == true) &&
            s0Configured > 0.0f &&
            engineState.activeStatus == AudioEffectStatus.ENABLED
        return tracker.perAppSnapshot(
            sessionZeroActive = s0Active,
            sessionZeroConfiguredDb = s0Configured,
            sessionZeroMeasuredDeltaDb = cur.currentRouteProbe?.globalSessionZeroLoudness?.measuredDeltaDb,
            sessionZeroFailureReason = cur.calibrationFailureReason,
        )
    }

    /**
     * WP1.1 — First-run calibration consent handlers.
     */
    fun acceptCalibrationConsent() {
        calibrationConsentCache = "ACCEPTED"
        _state.update {
            it.copy(
                calibrationConsentState = "ACCEPTED",
                calibrationFailureReason = TruthProbeFailureReason.NONE,
            )
        }
        scope.launch {
            prefs?.setCalibrationConsent(true)
            ensureRouteCalibrated(debounceMs = 0L, reason = "consent_accepted")
        }
    }

    fun declineCalibrationConsent() {
        calibrationConsentCache = "DECLINED"
        calibrationJob?.cancel()
        _state.update {
            it.copy(
                calibrationConsentState = "DECLINED",
                isCalibrating = false,
                calibrationFailureReason = TruthProbeFailureReason.CONSENT_REQUIRED,
                tier3ProbeStatus = "Tier 3 (Session-0): CONSENT_REQUIRED — user declined calibration tone",
            )
        }
        scope.launch { prefs?.setCalibrationConsent(false) }
    }

    /**
     * WP1.1 & WP1.2 — Automatic debounced route calibration:
     * Runs on service start, route change (1500 ms debounce, canceling stale jobs), missing record,
     * or record older than 7 days. Never runs without consent.
     */
    fun ensureRouteCalibrated(debounceMs: Long = 0L, reason: String = "auto") {
        calibrationJob?.cancel()
        calibrationJob = scope.launch(Dispatchers.IO) {
            if (debounceMs > 0L) {
                _state.update {
                    it.copy(
                        isCalibrating = true,
                        calibrationFailureReason = TruthProbeFailureReason.ROUTE_CHANGED_RECALIBRATING,
                    )
                }
                delay(debounceMs)
            }

            // Always allow immediate Session-0 attachment for external apps without blocking on Truth Probe consent
            boostEngine?.let { eng ->
                syncUserGlobalStack(eng, reason = "Auto Session-0 ($reason)")
            }

            val consent = prefs?.calibrationConsentState?.first() ?: calibrationConsentCache
            calibrationConsentCache = consent
            val routeLabel = detectActiveOutputRouteLabel()
            val routeKey = DeviceRouteKey.current(routeLabel)
            val hasRecordPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            val forceExplicit = reason == "consent_accepted" ||
                reason == "mic_permission_granted" ||
                reason == "manual_recalibrate"
            val existing = synchronized(probeRecordsByKey) { probeRecordsByKey[routeKey.storageKey] }

            if (consent != "ACCEPTED") {
                _state.update { cur ->
                    val next = cur.copy(
                        calibrationConsentState = consent,
                        isCalibrating = false,
                        calibrationFailureReason = TruthProbeFailureReason.NONE,
                        tier3ProbeStatus = "Tier 3 (Session-0): Active ($routeLabel)",
                    )
                    next.copy(perAppResults = buildPerAppSnapshot(next))
                }
                return@launch
            }

            if (!TruthProbeEvaluator.shouldReprobe(
                    record = existing,
                    currentKey = routeKey,
                    hasRecordAudioPermission = hasRecordPerm,
                    forceOnExplicitRequest = forceExplicit,
                )
            ) {
                val rec = existing!!
                HorusLog.log("HorusSessionBrain", "AUTO_CALIBRATION_CACHE_HIT route=$routeLabel verified=${rec.sessionZeroVerified} reason=$reason")
                val ok = setTier3GlobalMixOptIn(rec.sessionZeroVerified)
                val failReason = if (ok) TruthProbeFailureReason.NONE else rec.globalSessionZeroLoudness.failureReason
                _state.update { cur ->
                    val next = cur.copy(
                        isCalibrating = false,
                        calibrationFailureReason = failReason,
                    )
                    next.copy(perAppResults = buildPerAppSnapshot(next))
                }
                return@launch
            }

            // WP1.1(b): If media is currently playing, wait briefly before the short -20 dBFS 250 ms tone
            _state.update { it.copy(isCalibrating = true, calibrationFailureReason = TruthProbeFailureReason.ROUTE_CHANGED_RECALIBRATING) }
            var waitedMs = 0L
            while (runCatching { audioManager.isMusicActive }.getOrDefault(false) && waitedMs < 1500L) {
                delay(300L)
                waitedMs += 300L
            }

            HorusLog.log("HorusSessionBrain", "AUTO_CALIBRATION_START route=$routeLabel reason=$reason waitedMs=$waitedMs")
            val record = runPerDeviceTruthProbe()
            val failReason = if (record.sessionZeroVerified) {
                TruthProbeFailureReason.NONE
            } else {
                record.globalSessionZeroLoudness.failureReason.takeIf { it != TruthProbeFailureReason.NONE }
                    ?: TruthProbeFailureReason.NONE
            }
            _state.update { cur ->
                val next = cur.copy(
                    isCalibrating = false,
                    calibrationFailureReason = failReason,
                )
                next.copy(perAppResults = buildPerAppSnapshot(next))
            }
            HorusLog.log("HorusSessionBrain", "AUTO_CALIBRATION_DONE route=$routeLabel verified=${record.sessionZeroVerified} failReason=${failReason.name} delta=${record.globalSessionZeroLoudness.measuredDeltaDb}")
        }
    }

    /**
     * WP1.6 — Stacking test (LE(0), DP(0), LE(0)+DP(0)) on active route.
     */
    suspend fun runSessionZeroStackingProbe(): SessionZeroStackingProbeResult = withContext(Dispatchers.IO) {
        val routeLabel = detectActiveOutputRouteLabel()
        val result = HorusDeviceTruthProbeRunner.runSessionZeroStackingProbe(context, routeLabel)
        _state.update { it.copy(stackingProbeResult = result) }
        HorusLog.log("HorusSessionBrain", "STACKING_PROBE route=$routeLabel safeAbove12=${result.safeToRaiseAbove12Db} summary=${result.summary}")
        result
    }

    /**
     * WP1.7 — Called when audio focus returns or service restarts to re-attach verified Session-0.
     */
    fun onAudioFocusOrServiceRestored(trigger: String) {
        ensureReceiversRegistered()
        val currentRec = getCurrentRouteProbe()
        val routeKey = DeviceRouteKey.current(detectActiveOutputRouteLabel())
        val hasRecordPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!TruthProbeEvaluator.shouldReprobe(currentRec, routeKey, hasRecordPerm) && currentRec!!.sessionZeroVerified) {
            setTier3GlobalMixOptIn(true)
            boostEngine?.reattachGlobalMix()
            HorusLog.log("HorusSessionBrain", "RESTORED_VERIFIED_SESSION_ZERO trigger=$trigger route=${routeKey.outputRoute}")
        } else {
            ensureRouteCalibrated(debounceMs = 500L, reason = trigger)
        }
    }

    /**
     * Task 1: Run Per-Device Truth Probe on IO dispatcher for current `(device, outputRoute)`
     * and persist the measured result.
     */
    suspend fun runPerDeviceTruthProbe(): DeviceTruthProbeRecord = withContext(Dispatchers.IO) {
        val routeLabel = detectActiveOutputRouteLabel()
        val record = HorusDeviceTruthProbeRunner.runForCurrentRoute(context, routeLabel)
        val encoded = synchronized(probeRecordsByKey) {
            probeRecordsByKey[record.key.storageKey] = record
            DeviceTruthProbeSerializer.encodeAll(probeRecordsByKey)
        }
        prefs?.saveDeviceTruthProbesRaw(encoded)
        refreshRouteProbeState()
        // Decision Ladder T-A: Auto-enable safe (0..+12 dB) Session-0 external boost when Truth Probe
        // proves real measured digital gain on this exact device+route; otherwise enforce OFF.
        val enabled = setTier3GlobalMixOptIn(record.sessionZeroVerified)
        val failReason = if (enabled) {
            TruthProbeFailureReason.NONE
        } else {
            record.globalSessionZeroLoudness.failureReason.takeIf { it != TruthProbeFailureReason.NONE }
                ?: TruthProbeFailureReason.DELTA_BELOW_THRESHOLD
        }
        _state.update { cur ->
            val next = cur.copy(isCalibrating = false, calibrationFailureReason = failReason)
            next.copy(perAppResults = buildPerAppSnapshot(next))
        }
        record
    }

    fun getCurrentRouteProbe(): DeviceTruthProbeRecord? {
        val key = DeviceRouteKey.current(detectActiveOutputRouteLabel())
        return synchronized(probeRecordsByKey) { probeRecordsByKey[key.storageKey] }
    }

    private fun refreshRouteProbeState() {
        val routeLabel = detectActiveOutputRouteLabel()
        val key = DeviceRouteKey.current(routeLabel)
        val rec = synchronized(probeRecordsByKey) { probeRecordsByKey[key.storageKey] }
        _state.update {
            it.copy(
                activeRouteKey = key,
                currentRouteProbe = rec,
            )
        }
    }

    private fun handleOpenSession(pkg: String?, sessionId: Int) {
        val cleanPkg = pkg?.trim().orEmpty()
        if (cleanPkg == context.packageName) return

        val validation = spoofValidator.validateOpenSession(cleanPkg, sessionId)
        if (!validation.allowed) {
            HorusLog.log("HorusSessionBrain", "REJECTED_OPEN pkg=$cleanPkg sid=$sessionId reason=${validation.reason}")
            if (cleanPkg.isNotEmpty()) {
                val updated = tracker.recordRefusedBroadcast(cleanPkg, sessionId, validation.reason)
                _state.update { cur ->
                    val next = cur.copy(externalSessions = updated)
                    next.copy(perAppResults = buildPerAppSnapshot(next))
                }
            }
            return
        }

        runCatching { android.util.Log.i("HorusSessionBrain", "OPEN_RECEIVED pkg=$cleanPkg sid=$sessionId (${validation.reason})") }
        val currentProbe = getCurrentRouteProbe()
        val measuredHint = currentProbe?.ownSessionLoudness?.measuredDeltaDb
            ?.takeIf { currentProbe.ownSessionVerified }

        val engine = boostEngine
        if (engine != null) {
            HorusSessionAttachCoordinator.openSessionAsync(
                tracker = tracker,
                boostEngine = engine,
                packageName = cleanPkg,
                sessionId = sessionId,
                ownPackageName = context.packageName,
                discoverySource = SessionDiscoverySource.BROADCAST_OPEN_EFFECT_SESSION,
                measuredDeltaDb = measuredHint,
                onStateUpdated = { updated ->
                    _state.update { cur ->
                        val next = cur.copy(externalSessions = updated)
                        next.copy(perAppResults = buildPerAppSnapshot(next))
                    }
                    val latest = updated.firstOrNull { it.packageName == cleanPkg && it.audioSessionId == sessionId }
                    if (latest != null) {
                        runCatching {
                            android.util.Log.i(
                                "HorusSessionBrain",
                                "STATE_UPDATE pkg=$cleanPkg sid=$sessionId result=${latest.result.name} reason=${latest.reason}",
                            )
                        }
                    }
                },
            )
            return
        }
        val (result, reason) = attachToSession(sessionId, targetGainDb = 0.0f)
        _state.update { cur ->
            val next = cur.copy(externalSessions = tracker.onSessionOpened(cleanPkg, sessionId, result, reason))
            next.copy(perAppResults = buildPerAppSnapshot(next))
        }
    }

    private fun handleCloseSession(pkg: String?, sessionId: Int) {
        val cleanPkg = pkg?.trim().orEmpty()
        if (cleanPkg.isEmpty() || sessionId <= 0) return
        runCatching { android.util.Log.i("HorusSessionBrain", "CLOSE_RECEIVED pkg=$cleanPkg sid=$sessionId") }
        val engine = boostEngine
        if (engine != null) {
            HorusSessionAttachCoordinator.closeSession(
                tracker = tracker,
                boostEngine = engine,
                packageName = cleanPkg,
                sessionId = sessionId,
                onStateUpdated = { updated ->
                    _state.update { cur ->
                        val next = cur.copy(externalSessions = updated)
                        next.copy(perAppResults = buildPerAppSnapshot(next))
                    }
                },
            )
        } else {
            releaseSessionEffects(sessionId)
            _state.update { cur ->
                val next = cur.copy(externalSessions = tracker.onSessionClosed(cleanPkg, sessionId))
                next.copy(perAppResults = buildPerAppSnapshot(next))
            }
        }
    }

    /**
     * Task 5 / R12-Fix3 single-owner contract:
     * - Session 0 is exclusively owned by [HorusVolumeBoostEngine]; never allocate duplicate
     *   AudioEffects on Session 0 here.
     * - On non-zero external sessions, attach a single [LoudnessEnhancer] capped by
     *   [HorusBoostPolicy.dbToMillibelsFor] without stacking a second unconfigured [DynamicsProcessing].
     */
    private fun attachToSession(
        sessionId: Int,
        targetGainDb: Float,
        tier: BoostPolicyTier = BoostPolicyTier.DEFAULT_SAFE,
    ): Pair<SessionEffectResult, String> {
        if (sessionId <= 0) {
            return SessionEffectResult.REFUSED to "Session $sessionId is reserved for single-owner HorusVolumeBoostEngine"
        }
        val gainMb = HorusBoostPolicy.dbToMillibelsFor(
            requestedDb = targetGainDb,
            tier = tier,
            backend = AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER,
        ).millibels
        return runCatching {
            attachedDynamics.remove(sessionId)?.release()
            val enhancer = LoudnessEnhancer(sessionId).apply {
                setTargetGain(gainMb)
                enabled = gainMb > 0
            }
            attachedEnhancers.put(sessionId, enhancer)?.release()
            val result = if (gainMb > 0) SessionEffectResult.APPLIED else SessionEffectResult.STANDBY
            result to "Attached single LoudnessEnhancer to session $sessionId"
        }.getOrElse { exc ->
            val r = if (exc is UnsupportedOperationException) SessionEffectResult.UNSUPPORTED else SessionEffectResult.REFUSED
            r to (exc.message ?: "OS/OEM refused effect attachment on session $sessionId")
        }
    }

    /**
     * Synchronizes MaxBoost toggle and slider percentage to all external sessions
     * through [HorusVolumeBoostEngine] without recreating existing effect handles.
     */
    fun syncBoostParameters(
        enabled: Boolean,
        percent: Int,
        tier: BoostPolicyTier = BoostPolicyTier.DEFAULT_SAFE,
    ) {
        ensureReceiversRegistered()
        val safePct = percent.coerceIn(0, 100)
        val gainDb = if (enabled) MaxBoostMath.sliderPercentToGainDb(safePct, tier) else 0.0f
        val engine = boostEngine
        if (engine != null) {
            if (engine.state.value.policyTier != tier) {
                engine.setPolicyTier(tier)
            }
            HorusSessionAttachCoordinator.syncBoostParameters(engine, enabled, safePct)
            engine.updateDspParams { cur ->
                cur.copy(
                    boostEnabled = enabled,
                    targetGainDb = gainDb,
                )
            }
            // R12-BOOST-LIVE-FIX: pass explicit `enabled` override so syncUserGlobalStack does NOT
            // read stale `engine.state.value.masterEnabled == false` before controlExecutor runs!
            syncUserGlobalStack(
                engine = engine,
                reason = if (enabled) "User boost enabled ($safePct%, +${"%.1f".format(gainDb)} dB)" else "Boost disabled",
                boostEnabledOverride = enabled,
            )
            playbackCaptureController.updateGain(gainDb, tier)
            if (!HorusAudioArbitrationFlags.enableAudioEffectArbitrator ||
                effectArbitrator.hasAnyLeaseFor(HorusEffectOwner.OEM_DUAL_ENGINE)
            ) {
                oemDualEngineCoordinator.updateProductionGain(gainDb, enabled)
            }
            refreshOemTelemetry()
        } else {
            applyGainToTier2Sessions(gainDb, tier)
            if (!HorusAudioArbitrationFlags.enableAudioEffectArbitrator ||
                effectArbitrator.hasAnyLeaseFor(HorusEffectOwner.OEM_DUAL_ENGINE)
            ) {
                oemDualEngineCoordinator.updateProductionGain(gainDb, enabled)
            }
            refreshOemTelemetry()
        }
    }

    /**
     * Live EQ / Bass Boost / Preamp / Night Mode / Mute control wired from DspViewModel,
     * PlayerViewModel, SoundStudioScreen, and HorusBoosterForegroundService.
     */
    fun updateStudioDsp(
        bandsDb: FloatArray,
        preampDb: Float,
        bassStrength: Int,
        nightModeEnabled: Boolean,
        muted: Boolean,
        eqBypass: Boolean,
    ) {
        ensureReceiversRegistered()
        val copyBands = FloatArray(10) { idx ->
            bandsDb.getOrNull(idx)?.coerceIn(-12.0f, 12.0f) ?: 0.0f
        }
        val safePreamp = preampDb.coerceIn(-15.0f, 15.0f)
        val safeBass = bassStrength.coerceIn(0, 1000)
        val prevMuted = _state.value.systemMuted
        _state.update { cur ->
            cur.copy(
                bassStrength = safeBass,
                nightModeEnabled = nightModeEnabled,
                systemMuted = muted,
                preampDb = safePreamp,
                eqBandsDb = copyBands.toList(),
                eqBypass = eqBypass,
            )
        }
        if (prevMuted != muted) {
            applySystemStreamMute(muted)
        }
        val engine = boostEngine ?: return
        engine.updateDspParams { cur ->
            cur.copy(
                eqBandsDb = copyBands,
                preampDb = safePreamp,
                bassStrength = safeBass,
                nightModeEnabled = nightModeEnabled,
                muted = muted,
                eqBypass = eqBypass,
            )
        }
        syncUserGlobalStack(engine, reason = "Sound Studio DSP updated")
    }

    fun setNightModeEnabled(enabled: Boolean) {
        val s = _state.value
        updateStudioDsp(
            bandsDb = s.eqBandsDb.toFloatArray(),
            preampDb = s.preampDb,
            bassStrength = s.bassStrength,
            nightModeEnabled = enabled,
            muted = s.systemMuted,
            eqBypass = s.eqBypass,
        )
    }

    fun setSystemMuted(muted: Boolean) {
        val s = _state.value
        updateStudioDsp(
            bandsDb = s.eqBandsDb.toFloatArray(),
            preampDb = s.preampDb,
            bassStrength = s.bassStrength,
            nightModeEnabled = s.nightModeEnabled,
            muted = muted,
            eqBypass = s.eqBypass,
        )
    }

    fun setBassStrength(strength: Int) {
        val s = _state.value
        updateStudioDsp(
            bandsDb = s.eqBandsDb.toFloatArray(),
            preampDb = s.preampDb,
            bassStrength = strength,
            nightModeEnabled = s.nightModeEnabled,
            muted = s.systemMuted,
            eqBypass = s.eqBypass,
        )
    }

    fun setPreampDb(preampDb: Float) {
        val s = _state.value
        updateStudioDsp(
            bandsDb = s.eqBandsDb.toFloatArray(),
            preampDb = preampDb,
            bassStrength = s.bassStrength,
            nightModeEnabled = s.nightModeEnabled,
            muted = s.systemMuted,
            eqBypass = s.eqBypass,
        )
    }

    fun setVirtualNoiseCompensation(speechBoostDb: Float, bassLiftDb: Float) {
        val safeSpeech = speechBoostDb.coerceIn(0.0f, 4.0f)
        val safeBass = bassLiftDb.coerceIn(0.0f, 2.4f)
        val cur = _state.value
        if (kotlin.math.abs(cur.virtualSpeechLiftDb - safeSpeech) < 0.1f &&
            kotlin.math.abs(cur.virtualBassLiftDb - safeBass) < 0.1f
        ) {
            return
        }
        _state.update {
            it.copy(
                virtualSpeechLiftDb = safeSpeech,
                virtualBassLiftDb = safeBass,
            )
        }
        val engine = boostEngine ?: return
        val baseBands = cur.eqBandsDb
        val combinedBands = FloatArray(10) { idx ->
            val base = baseBands.getOrNull(idx) ?: 0.0f
            val offset = when (idx) {
                0, 1 -> safeBass
                6, 7, 8 -> safeSpeech
                else -> 0.0f
            }
            (base + offset).coerceIn(-12.0f, 12.0f)
        }
        val activeVirtual = safeSpeech > 0.05f || safeBass > 0.05f
        engine.updateDspParams { params ->
            params.copy(
                eqBandsDb = combinedBands,
                eqBypass = cur.eqBypass && !activeVirtual,
            )
        }
        syncUserGlobalStack(engine, reason = "Virtual Noise Shield adaptive EQ")
    }

    private fun applySystemStreamMute(muted: Boolean) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val direction = if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
            } else {
                @Suppress("DEPRECATION")
                if (muted) {
                    savedMusicVolumeBeforeMute = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                } else {
                    val restore = savedMusicVolumeBeforeMute
                    if (restore != null) {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, restore, 0)
                        savedMusicVolumeBeforeMute = null
                    }
                }
            }
        }
    }

    /**
     * R12-BOOST-LIVE-FIX: Direct 0..1000% Boost Index sync (`0.0..+30.0 dB` via [HorusExtremeBoostCurve])
     * without legacy 0..100 clamping or async `syncUserGlobalStack` disable race.
     */
    fun syncExtremeBoostIndex(
        enabled: Boolean,
        boostIndex: Int,
        extremeOptIn: Boolean,
    ) {
        ensureReceiversRegistered()
        val optIn = ExtremeBoostOptIn(extremeOptIn)
        val clampedIdx = HorusExtremeBoostCurve.clampIndex(boostIndex, optIn).value
        val effectiveEnabled = enabled && clampedIdx > 0
        val gainDb = if (effectiveEnabled) HorusExtremeBoostCurve.indexToRequestedGainDb(clampedIdx, optIn).db else 0.0f
        val tier = when (HorusExtremeBoostCurve.zoneForIndex(clampedIdx)) {
            BoostZone.EXTREME -> BoostPolicyTier.LAB
            BoostZone.PRO_TURBO -> BoostPolicyTier.EXTENDED
            else -> BoostPolicyTier.DEFAULT_SAFE
        }
        controlCoordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.SetBoostIndex(
                boostIndex = clampedIdx,
                extremeOptIn = extremeOptIn,
                requestId = controlCoordinator.nextRequestId(),
            ),
        )
        val engine = boostEngine
        if (engine != null) {
            if (effectiveEnabled && clampedIdx > 500 && _state.value.nightModeEnabled) {
                setNightModeEnabled(false)
            }
            engine.setBoostIndex(enabled = effectiveEnabled, boostIndex = clampedIdx, extremeOptIn = optIn)
            syncUserGlobalStack(
                engine = engine,
                reason = if (effectiveEnabled) "Extreme Boost Index $clampedIdx% (+${"%.1f".format(gainDb)} dB)" else "Boost disabled",
                boostEnabledOverride = effectiveEnabled,
            )
            playbackCaptureController.updateGain(gainDb, tier)
            if (!HorusAudioArbitrationFlags.enableAudioEffectArbitrator ||
                effectArbitrator.hasAnyLeaseFor(HorusEffectOwner.OEM_DUAL_ENGINE)
            ) {
                oemDualEngineCoordinator.updateProductionGain(gainDb, effectiveEnabled)
            }
            refreshOemTelemetry()
        }
    }

    private fun syncUserGlobalStack(
        engine: HorusVolumeBoostEngine,
        reason: String,
        boostEnabledOverride: Boolean? = null,
    ) {
        val engState = engine.state.value
        val brainState = _state.value
        val effectiveMaster = boostEnabledOverride ?: engState.masterEnabled
        val shouldEnable = effectiveMaster ||
            engState.dspParams.hasActiveProcessing ||
            brainState.nightModeEnabled ||
            brainState.systemMuted ||
            brainState.bassStrength > 0 ||
            brainState.virtualSpeechLiftDb > 0.05f ||
            brainState.virtualBassLiftDb > 0.05f ||
            (!brainState.eqBypass && (kotlin.math.abs(brainState.preampDb) > 0.05f || brainState.eqBandsDb.any { kotlin.math.abs(it) > 0.05f }))
        val routeKey = DeviceRouteKey.current(detectActiveOutputRouteLabel())
        val probe = synchronized(probeRecordsByKey) { probeRecordsByKey[routeKey.storageKey] }
        val verifiedDelta = if (probe?.sessionZeroVerified == true) probe.globalSessionZeroLoudness.measuredDeltaDb else null
        runCatching {
            android.util.Log.i(
                "HorusBoost",
                "SYNC_GLOBAL shouldEnable=$shouldEnable override=$boostEnabledOverride route=${routeKey.outputRoute} reason=$reason",
            )
        }
        engine.setUserGlobalStackEnabled(
            enabled = shouldEnable,
            currentRouteKey = routeKey,
            reason = reason,
            verifiedDeltaDb = verifiedDelta,
        )
    }

    fun applyGainToTier2Sessions(gainDb: Float, tier: BoostPolicyTier = BoostPolicyTier.DEFAULT_SAFE) {
        val engine = boostEngine
        if (engine != null) {
            engine.setPolicyTier(tier)
            engine.setRequestedGainDb(gainDb)
            engine.setMasterEnabled(gainDb > 0f)
            playbackCaptureController.updateGain(gainDb, tier)
            return
        }
        val gainMb = HorusBoostPolicy.dbToMillibelsFor(
            requestedDb = gainDb,
            tier = tier,
            backend = AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER,
        ).millibels
        attachedEnhancers.values.forEach { enh ->
            runCatching {
                enh.setTargetGain(gainMb)
                enh.enabled = gainMb > 0
            }
        }
    }

    /**
     * Task 3: Optional opt-in Shizuku active session discovery (OFF by default; never silent root).
     */
    fun setShizukuDiscoveryOptIn(enabled: Boolean): ShizukuDiscoveryUiState {
        val st = shizukuDiscovery.setOptIn(enabled)
        if (!enabled) {
            shizukuDiscovery.resetAndDetachAll { pkg, sid -> handleCloseSession(pkg, sid) }
        }
        return st
    }

    fun pollShizukuSessionsOnce(): ShizukuDiscoveryUiState {
        val engine = boostEngine ?: return shizukuDiscovery.state.value
        val measuredHint = getCurrentRouteProbe()?.let { rec ->
            if (rec.ownSessionVerified) rec.ownSessionLoudness.measuredDeltaDb else null
        }
        return shizukuDiscovery.pollOnce(
            onSessionOpened = { discovered ->
                HorusSessionAttachCoordinator.openSessionAsync(
                    tracker = tracker,
                    boostEngine = engine,
                    packageName = discovered.packageName,
                    sessionId = discovered.audioSessionId,
                    ownPackageName = context.packageName,
                    discoverySource = SessionDiscoverySource.SHIZUKU_DUMPSYS_AUDIO,
                    measuredDeltaDb = measuredHint,
                    onStateUpdated = { updated ->
                        _state.update { cur ->
                            val next = cur.copy(externalSessions = updated)
                            next.copy(perAppResults = buildPerAppSnapshot(next))
                        }
                    },
                )
            },
            onSessionClosed = { pkg, sid ->
                handleCloseSession(pkg, sid)
            },
        )
    }

    /**
     * Task 4: Opt-in experimental AudioPlaybackCapture toggle (OFF by default).
     */
    fun setExperimentalCaptureOptIn(enabled: Boolean) {
        playbackCaptureController.setOptIn(enabled)
    }

    /**
     * Tier 3: Diagnostic-only probe for deprecated Session-0 global output mix.
     * NEVER returns APPLIED from constructor success — constructing Equalizer(0, 0) does NOT prove
     * active processing on external applications. Reports UNSUPPORTED/REFUSED honestly.
     */
    fun probeTier3GlobalSessionZero(): SessionEffectResult {
        val (res, msg) = runCatching {
            val eq = Equalizer(0, 0)
            val bands = eq.numberOfBands
            val ctrl = eq.hasControl()
            eq.release()
            SessionEffectResult.UNSUPPORTED to
                "SYSTEM_WIDE_ANDROID_UNSUPPORTED_OR_UNAVAILABLE (Session-0 Equalizer constructed: bands=$bands, hasControl=$ctrl; run Per-Device Truth Probe with Visualizer RMS to measure real delta)"
        }.getOrElse { exc ->
            val result = if (exc is UnsupportedOperationException) {
                SessionEffectResult.UNSUPPORTED
            } else {
                SessionEffectResult.REFUSED
            }
            result to "Session-0 refused by Android/OEM (${exc.javaClass.simpleName})"
        }
        _state.update { it.copy(tier3ProbeStatus = "Tier 3: ${res.name} — $msg") }
        return res
    }

    /**
     * Task 2: Opt-in Session-0 global output mix — permitted ONLY when the persisted
     * Per-Device Truth Probe measured a real digital RMS delta on the active `(device, route)`.
     */
    fun setTier3GlobalMixOptIn(enabled: Boolean): Boolean {
        val routeKey = DeviceRouteKey.current(detectActiveOutputRouteLabel())
        val record = synchronized(probeRecordsByKey) { probeRecordsByKey[routeKey.storageKey] }
        val (permitted, reason) = TruthProbeEvaluator.isSessionZeroPermitted(
            record = record,
            currentKey = routeKey,
            userOptedIn = enabled,
        )
        boostEngine?.setGlobalMixEnabled(
            enabled = permitted,
            probeRecord = record,
            currentRouteKey = routeKey,
        )
        _state.update {
            it.copy(
                activeRouteKey = routeKey,
                currentRouteProbe = record,
                tier3GlobalMixEnabled = permitted,
                tier3ProbeStatus = "Tier 3 (Session-0): $reason",
            )
        }
        return permitted
    }

    /**
     * WP1.2 & R-10: Instant safety release on route change or headset disconnect,
     * followed immediately by scheduling debounced (1500 ms) [ensureRouteCalibrated] for the new route.
     * No state may remain stuck at "re-probe required" with nothing scheduled.
     */
    private fun handleRouteChangeSafety(isHeadsetDisconnect: Boolean, trigger: String) {
        val newRouteLabel = detectActiveOutputRouteLabel()
        if (!isHeadsetDisconnect && newRouteLabel == lastKnownRouteLabel) return
        lastKnownRouteLabel = newRouteLabel
        val newKey = DeviceRouteKey.current(newRouteLabel)
        val reason = if (isHeadsetDisconnect) {
            "Safety release ($trigger): headset disconnected -> external effects released & boost reset to 0 dB"
        } else {
            "Route switched to $newRouteLabel -> re-attaching Session-0 in 400 ms"
        }
        HorusLog.log("HorusSessionBrain", reason)
        if (HorusAudioArbitrationFlags.enableAudioEffectArbitrator) {
            effectArbitrator.advanceRouteGeneration(newKey, invokeReleaseCallbacks = false)
        }
        boostEngine?.onOutputRouteChanged(newKey, isHeadsetDisconnect)
        if (isHeadsetDisconnect) {
            oemDualEngineCoordinator.releaseAll()
        } else {
            oemDualEngineCoordinator.onRouteChanged(newRouteLabel)
        }
        refreshOemTelemetry()
        attachedEnhancers.keys.toList().forEach { releaseSessionEffects(it) }
        shizukuDiscovery.resetAndDetachAll { _, _ -> }
        playbackCaptureController.stopOnRouteSafety(reason)
        val cleared = tracker.clearActiveOnRouteSafety(reason)
        val nextProbe = synchronized(probeRecordsByKey) { probeRecordsByKey[newKey.storageKey] }
        _state.update { cur ->
            val next = cur.copy(
                activeRouteKey = newKey,
                currentRouteProbe = nextProbe,
                tier3GlobalMixEnabled = !isHeadsetDisconnect && cur.tier3GlobalMixEnabled,
                tier3ProbeStatus = "Tier 3 (Session-0): $reason",
                externalSessions = cleared,
                lastSafetyReleaseNotice = reason,
                isCalibrating = true,
                calibrationFailureReason = TruthProbeFailureReason.ROUTE_CHANGED_RECALIBRATING,
            )
            next.copy(perAppResults = buildPerAppSnapshot(next))
        }
        if (isHeadsetDisconnect) {
            onRouteSafetyDisconnect?.invoke(reason)
        }
        // Always schedule debounced recalibration + auto-reattach for the new route
        ensureRouteCalibrated(debounceMs = 400L, reason = "route_change:$trigger")
    }

    private fun isExternalOutputType(type: Int): Boolean =
        AudioRouteResolver.isExternalOutputType(type)

    private fun detectActiveOutputRouteLabel(): String =
        AudioRouteResolver.detectActiveOutputRouteLabel(audioManager)

    private fun releaseSessionEffects(sessionId: Int) {
        runCatching { attachedEnhancers.remove(sessionId)?.release() }
        runCatching { attachedDynamics.remove(sessionId)?.release() }
    }

    fun setBoostPowerTier(
        tier: com.horus.audiocompanion.audio.boost.HorusBoostPowerTier,
        bassOverdriveEnabled: Boolean = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.unleashedBassOverdriveEnabled,
    ) {
        val engine = boostEngine ?: return
        engine.setPowerTier(tier, bassOverdriveEnabled)
        syncUserGlobalStack(
            engine = engine,
            reason = "Power tier ${tier.name} (bass=$bassOverdriveEnabled)",
            boostEnabledOverride = engine.state.value.masterEnabled,
        )
    }

    /**
     * HORUS GENESIS CLUB-PRO: Atomically updates 5-stage DynamicsProcessing mastering config,
     * switches Session-0 backend cleanly on engineMode change, and optionally nudges STREAM_MUSIC
     * to max when explicit `autoMaxSystemVolume` opt-in is enabled (never auto-lowers volume).
     */
    fun updateGenesisMasteringConfig(
        config: com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig,
        activeCodecLabel: String = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.genesisActiveCodecLabel,
    ) {
        val prevMode = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.genesisMasteringConfig.engineMode
        val dolbyDetected = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.detectDolbyAtmosEffect()
        val routeLabel = detectActiveOutputRouteLabel()
        val enriched = config.copy(dolbyAtmosDetected = dolbyDetected)
        com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisDolbyDetected = dolbyDetected
        com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.genesisActiveCodecLabel = activeCodecLabel
        com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.genesisActiveRouteLabel = routeLabel
        com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.genesisMasteringConfig = enriched

        if (enriched.routeProfile == com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile.SUBWOOFER_PA_DJ ||
            enriched.routeProfile == com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile.DEAD_EARBUD_RESCUE
        ) {
            if (_state.value.nightModeEnabled) {
                setNightModeEnabled(false)
            }
        }
        if (enriched.autoMaxSystemVolume) {
            runCatching {
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (curVol < maxVol) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0)
                }
            }
        }

        _state.update {
            it.copy(
                genesisMasteringConfig = enriched,
                genesisDolbyDetected = dolbyDetected,
                genesisInGainReadbackDb = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisInGainReadbackDb,
                genesisLimPostReadbackDb = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisLimPostReadbackDb,
                genesisTotalCumulativeDb = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisTotalCumulativeDb,
                genesisStageBreakdown = com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisStageBreakdown,
            )
        }

        val engine = boostEngine ?: return
        val effectiveMaster = !horusOwnPlaybackActive && engine.state.value.masterEnabled
        controlCoordinator.updateObservedEnvironment(
            vibratePermissionDeclared = true,
            horusOwnsPcmPath = horusOwnPlaybackActive,
        )
        controlCoordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.SelectProcessingProfile(
                engineMode = enriched.engineMode,
                requestId = controlCoordinator.nextRequestId(),
            ),
        )
        controlCoordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.SelectAudioRouteProfile(
                routeProfile = enriched.routeProfile,
                requestId = controlCoordinator.nextRequestId(),
            ),
        )
        controlCoordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.SelectBassMode(
                bassMode = enriched.bassMode,
                requestId = controlCoordinator.nextRequestId(),
            ),
        )
        hapticBassEngine.setIntensity(enriched.hapticIntensity)
        if (prevMode != enriched.engineMode) {
            engine.recreateGlobalMixForBackendSwitch()
        }
        // Always push live DSP params immediately while MaxBoost stays ON (no OFF/ON cycle needed)
        engine.updateDspParams { cur ->
            cur.copy(
                boostEnabled = effectiveMaster,
                bassStrength = _state.value.bassStrength,
                preampDb = _state.value.preampDb,
            )
        }
        syncUserGlobalStack(
            engine = engine,
            reason = "Genesis ${enriched.engineMode.name}/${enriched.routeProfile.name}/${enriched.bassMode.name}",
            boostEnabledOverride = effectiveMaster,
        )
    }

    fun setExperimentalDynamicsLimiterEnabled(enabled: Boolean): OemProfileSwitchResult {
        val result = oemDualEngineCoordinator.setExperimentalDynamicsLimiterEnabled(enabled)
        refreshOemTelemetry()
        return result
    }

    fun setEnhancedSessionTrackingEnabled(enabled: Boolean) {
        val next = enhancedSessionTracker.setEnabled(enabled) { evt ->
            onExternalEffectSessionEvent(evt)
        }
        _state.update { it.copy(enhancedTrackingState = next) }
        if (enabled) {
            reconcileEnhancedSessionsOnce(force = true)
        }
    }

    fun reconcileEnhancedSessionsOnce(force: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            val next = enhancedSessionTracker.reconcileOnce(
                correlatedMediaPackages = HorusMediaNotificationListener.activeMediaPackages.value,
                currentOutputRoute = _state.value.activeRouteKey.outputRoute,
                force = force,
            ) { evt ->
                onExternalEffectSessionEvent(evt)
            }
            _state.update { it.copy(enhancedTrackingState = next) }
        }
    }

    fun buildOemAudioDiagnosticsReport(): String {
        refreshOemTelemetry()
        return HorusOemAudioDiagnostics.collectAndFormat(
            context = context,
            telemetry = _state.value.oemTelemetry,
            horusOwnPlaybackActive = horusOwnPlaybackActive,
            announcedExternalSessionCount = oemOrchestrator.activeSessions().size,
            serviceStatus = if (callbackRegistrar.isActive) "REGISTERED_ACTIVE" else "INACTIVE",
        )
    }

    /**
     * HORUS OMNI Phase 1: Read-only live audio-path inspection snapshot grounded in real
     * engine, route, and session state (never fabricates PCM telemetry on platform-effect paths).
     */
    fun inspectAudioPath(uiReportsBoostActive: Boolean = boostEngine?.state?.value?.masterEnabled == true):
        com.horus.audiocompanion.audio.inspector.AudioPathInspectionReport {
        val brain = _state.value
        val eng = boostEngine?.state?.value
        val routeLabel = brain.activeRouteKey.outputRoute
        val routeType = com.horus.audiocompanion.audio.inspector.HorusAudioPathInspector.classifyRouteType(routeLabel)
        val activeSession = eng?.activeSessions?.firstOrNull { it.status == AudioEffectStatus.ENABLED }
        val status = eng?.activeStatus ?: brain.engineActiveStatus
        val backend = eng?.activeBackend ?: brain.engineActiveBackend
        val isGenesisDp = brain.genesisMasteringConfig.engineMode ==
            com.horus.audiocompanion.audio.dsp.HorusMasteringEngineMode.GENESIS_DP
        val requestedDb = if (isGenesisDp && uiReportsBoostActive) {
            com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisRequestedCumulativeDb
                .takeIf { it > 0.05f }
                ?: (eng?.targetGainDb?.db ?: brain.engineConfiguredGainDb).coerceAtMost(86.0f)
        } else {
            eng?.targetGainDb?.db ?: brain.engineConfiguredGainDb
        }
        val readBackDb = if (isGenesisDp) {
            brain.genesisTotalCumulativeDb
                ?: com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.lastGenesisTotalCumulativeDb
                ?: eng?.readBackGainMb?.let { it / 100.0f }
        } else {
            eng?.readBackGainMb?.let { it / 100.0f } ?: brain.lastReadBackGainMb?.let { it / 100.0f }
        }
        val appliedDb = readBackDb ?: if (status == AudioEffectStatus.ENABLED) requestedDb else 0.0f
        val discovery = com.horus.audiocompanion.audio.inspector.AudioPathDiscoverySnapshot(
            outputDeviceName = routeLabel,
            outputRouteType = routeType,
            outputDeviceClass = com.horus.audiocompanion.audio.inspector.OutputDeviceClass.PERSONAL,
            audioSessionId = activeSession?.sessionId?.id ?: 0,
            activePlayerSessionId = brain.externalSessions.firstOrNull()?.audioSessionId,
            playbackClientPackage = activeSession?.packageIdentity?.packageName
                ?: brain.externalSessions.firstOrNull()?.packageName,
            horusOwnsPcmPath = horusOwnPlaybackActive,
            activeEffectImplementation = if (isGenesisDp) "GENESIS_DP_5STAGE" else backend.name,
            effectStatus = status,
            effectEnabled = status == AudioEffectStatus.ENABLED,
            effectHasControl = eng?.hasControl ?: (status == AudioEffectStatus.ENABLED),
            effectReleased = status == AudioEffectStatus.RELEASED,
            uiReportsBoostActive = uiReportsBoostActive,
            requestedGainDb = requestedDb,
            appliedOrReadbackGainDb = if (horusOwnPlaybackActive || status == AudioEffectStatus.ENABLED || status == AudioEffectStatus.DISABLED || readBackDb != null) appliedDb else null,
            sampleRateHz = lastObservedSampleRateHz.takeIf { it > 0 },
            processingBackend = backend,
            platformLimitation = if (!isGenesisDp && (eng?.vendorClamped == true || brain.vendorGainClamped)) {
                "Vendor clamped LoudnessEnhancer targetGain (readBack=${eng?.readBackGainMb ?: brain.lastReadBackGainMb} mB)"
            } else {
                brain.engineFailureReason
            },
        )
        return com.horus.audiocompanion.audio.inspector.HorusAudioPathInspector.inspect(discovery)
    }

    private fun refreshOemTelemetry() {
        val snap = oemDualEngineCoordinator.snapshotTelemetry(internalPcmActive = horusOwnPlaybackActive)
        _state.update { it.copy(oemTelemetry = snap.copy(currentRoute = it.activeRouteKey.outputRoute)) }
    }

    fun release() {
        callbackRegistrar.release()
        scope.cancel()
        effectArbitrator.releaseAll(invokeReleaseCallbacks = false)
        oemDualEngineCoordinator.releaseAll()
        oemOrchestrator.clear()
        playbackCaptureController.stop("SessionBrain released")
        attachedEnhancers.keys.toList().forEach { releaseSessionEffects(it) }
    }
}
