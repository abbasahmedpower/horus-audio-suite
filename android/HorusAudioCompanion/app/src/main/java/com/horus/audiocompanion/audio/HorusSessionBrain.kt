package com.horus.audiocompanion.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.HorusVolumeBoostEngine
import com.horus.audiocompanion.audio.boost.ManagedSessionEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SessionEffectTier {
    TIER_1_HORUS_PLAYER,
    TIER_2_ANNOUNCED_SESSION,
    TIER_3_GLOBAL_MIX_PROBE,
    TIER_4_ROOT_MODULE,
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
)

data class SessionBrainUiState(
    val activePlaybackCount: Int = 0,
    val tier1Status: String = "Tier 1 (HORUS Music & Video): ACTIVE via SoftwarePcmProcessor + HorusMedia3AudioProcessor",
    val tier3ProbeStatus: String = "Tier 3 (Session-0 Global Mix): OPT_IN_DISABLED (deprecated on modern Android)",
    val tier3GlobalMixEnabled: Boolean = false,
    val tier4RootStatus: String = "Tier 4 (Optional Root Module): NOT_INSTALLED",
    val externalSessions: List<ExternalAppSessionStatus> = emptyList(),
)

/**
 * Pure JVM-testable tracker for third-party audio effect sessions (Tier 2).
 */
class SessionBrainStateTracker {
    private val sessions = linkedMapOf<Pair<String, Int>, ExternalAppSessionStatus>()

    @Synchronized
    fun onSessionOpened(
        packageName: String?,
        audioSessionId: Int,
        result: SessionEffectResult,
        reason: String,
        nowMs: Long = System.currentTimeMillis(),
    ): List<ExternalAppSessionStatus> {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || audioSessionId <= 0) return snapshot()
        sessions[pkg to audioSessionId] = ExternalAppSessionStatus(
            packageName = pkg,
            audioSessionId = audioSessionId,
            tier = SessionEffectTier.TIER_2_ANNOUNCED_SESSION,
            result = result,
            reason = reason,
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
    fun syncFromEngineSessions(entries: List<ManagedSessionEntry>): List<ExternalAppSessionStatus> {
        entries.forEach { entry ->
            val pkg = entry.packageIdentity.packageName
            val sid = entry.sessionId.id
            if (pkg.isBlank() || sid <= 0) return@forEach
            val (result, reason) = mapVerifiedEngineOutcome(entry)
            sessions[pkg to sid] = ExternalAppSessionStatus(
                packageName = pkg,
                audioSessionId = sid,
                tier = SessionEffectTier.TIER_2_ANNOUNCED_SESSION,
                result = result,
                reason = reason,
                updatedAtMs = entry.updatedAtMs,
            )
        }
        return snapshot()
    }

    @Synchronized
    fun snapshot(): List<ExternalAppSessionStatus> = sessions.values.toList()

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
 * Pure JVM-testable coordinator for truthful async third-party session attachment (Tier 2):
 * 1) Ignores HORUS own package to guarantee Tier 1 software DSP never double-stacks with Tier 2 native effects.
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
        onStateUpdated: (List<ExternalAppSessionStatus>) -> Unit,
    ) {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || sessionId <= 0) return
        if (pkg == ownPackageName) return

        val pendingList = tracker.onSessionOpened(
            packageName = pkg,
            audioSessionId = sessionId,
            result = SessionEffectResult.PENDING,
            reason = "Pending effect creation and verification on session $sessionId",
        )
        onStateUpdated(pendingList)

        boostEngine.onThirdPartySessionOpened(pkg, sessionId) { entry ->
            val (verifiedResult, verifiedReason) = tracker.mapVerifiedEngineOutcome(entry)
            val updated = tracker.onSessionOpened(
                packageName = pkg,
                audioSessionId = sessionId,
                result = verifiedResult,
                reason = verifiedReason,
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
 * Session Brain (3-Tier External-App Boost Architecture):
 * - Tier 1: HORUS Music & Video via SoftwarePcmProcessor + HorusMedia3AudioProcessor (never double-stacked).
 * - Tier 2: Listens to ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION / CLOSE_AUDIO_EFFECT_CONTROL_SESSION,
 *           attaches LoudnessEnhancer via serialized HorusVolumeBoostEngine, and reports truthful
 *           PENDING / STANDBY / APPLIED / REFUSED / UNSUPPORTED / FAILED / CLOSED per app.
 * - Tier 3: Opt-in runtime-probed Session-0 global output mix (disabled by default; never assumed universal).
 */
class HorusSessionBrain(
    private val context: Context,
    private val boostEngine: HorusVolumeBoostEngine? = null,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(SessionBrainUiState())
    val state: StateFlow<SessionBrainUiState> = _state.asStateFlow()

    private val tracker = SessionBrainStateTracker()
    private val attachedEnhancers = mutableMapOf<Int, LoudnessEnhancer>()
    private val attachedDynamics = mutableMapOf<Int, DynamicsProcessing>()
    private var receiverRegistered = false

    private val effectReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val pkg = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)
            val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR)
            when (action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> handleOpenSession(pkg, sessionId)
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> handleCloseSession(pkg, sessionId)
            }
        }
    }

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            _state.update { it.copy(activePlaybackCount = configs?.size ?: 0) }
        }
    }

    init {
        register()
        boostEngine?.let { engine ->
            scope.launch {
                engine.state.collect { engineUiState ->
                    if (engineUiState.activeSessions.isNotEmpty()) {
                        val synced = tracker.syncFromEngineSessions(engineUiState.activeSessions)
                        _state.update { it.copy(externalSessions = synced) }
                    }
                }
            }
        }
    }

    private fun register() {
        val filter = IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(effectReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(effectReceiver, filter)
            }
            receiverRegistered = true
        }
        runCatching { audioManager.registerAudioPlaybackCallback(playbackCallback, null) }
        _state.update {
            it.copy(
                activePlaybackCount = runCatching { audioManager.activePlaybackConfigurations.size }.getOrDefault(0),
            )
        }
    }

    private fun handleOpenSession(pkg: String?, sessionId: Int) {
        val cleanPkg = pkg?.trim().orEmpty()
        if (cleanPkg.isEmpty() || sessionId <= 0) return
        if (cleanPkg == context.packageName) return

        val engine = boostEngine
        if (engine != null) {
            HorusSessionAttachCoordinator.openSessionAsync(
                tracker = tracker,
                boostEngine = engine,
                packageName = cleanPkg,
                sessionId = sessionId,
                ownPackageName = context.packageName,
                onStateUpdated = { updated ->
                    _state.update { it.copy(externalSessions = updated) }
                },
            )
            return
        }
        val (result, reason) = attachToSession(sessionId, targetGainMb = 0)
        _state.update {
            it.copy(externalSessions = tracker.onSessionOpened(cleanPkg, sessionId, result, reason))
        }
    }

    private fun handleCloseSession(pkg: String?, sessionId: Int) {
        val cleanPkg = pkg?.trim().orEmpty()
        if (cleanPkg.isEmpty() || sessionId <= 0) return
        val engine = boostEngine
        if (engine != null) {
            HorusSessionAttachCoordinator.closeSession(
                tracker = tracker,
                boostEngine = engine,
                packageName = cleanPkg,
                sessionId = sessionId,
                onStateUpdated = { updated ->
                    _state.update { it.copy(externalSessions = updated) }
                },
            )
        } else {
            releaseSessionEffects(sessionId)
            _state.update { it.copy(externalSessions = tracker.onSessionClosed(cleanPkg, sessionId)) }
        }
    }

    private fun attachToSession(sessionId: Int, targetGainMb: Int): Pair<SessionEffectResult, String> {
        return runCatching {
            val enhancer = LoudnessEnhancer(sessionId).apply {
                setTargetGain(targetGainMb.coerceIn(0, 1200))
                enabled = targetGainMb > 0
            }
            attachedEnhancers.put(sessionId, enhancer)?.release()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching {
                    val dp = DynamicsProcessing(
                        0,
                        sessionId,
                        DynamicsProcessing.Config.Builder(
                            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                            2,
                            true,
                            10,
                            false,
                            0,
                            false,
                            0,
                            true,
                        ).build(),
                    )
                    attachedDynamics.put(sessionId, dp)?.release()
                }
            }
            val result = if (targetGainMb > 0) SessionEffectResult.APPLIED else SessionEffectResult.STANDBY
            result to "Attached LoudnessEnhancer (+DynamicsProcessing where supported) to session $sessionId"
        }.getOrElse { exc ->
            val r = if (exc is UnsupportedOperationException) SessionEffectResult.UNSUPPORTED else SessionEffectResult.REFUSED
            r to (exc.message ?: "OS/OEM refused effect attachment on session $sessionId")
        }
    }

    /**
     * Synchronizes MaxBoost toggle and slider percentage to all Tier 2 external sessions
     * through [HorusVolumeBoostEngine] without recreating existing effect handles.
     */
    fun syncBoostParameters(enabled: Boolean, percent: Int) {
        val engine = boostEngine
        if (engine != null) {
            HorusSessionAttachCoordinator.syncBoostParameters(engine, enabled, percent)
        } else {
            val gainDb = if (enabled) MaxBoostMath.sliderPercentToGainDb(percent) else 0.0f
            applyGainToTier2Sessions(gainDb)
        }
    }

    fun applyGainToTier2Sessions(gainDb: Float) {
        val engine = boostEngine
        if (engine != null) {
            engine.setRequestedGainDb(gainDb)
            engine.setMasterEnabled(gainDb > 0f)
            return
        }
        val gainMb = (gainDb.coerceIn(0f, 64f) * 100f).toInt()
        attachedEnhancers.values.forEach { enh ->
            runCatching {
                enh.setTargetGain(gainMb)
                enh.enabled = gainMb > 0
            }
        }
    }

    /**
     * Tier 3: Runtime-probed global output-mix (sessionId = 0) check.
     * Never assumed universal; immediately releases probe handle and reports exact device/OEM outcome.
     */
    fun probeTier3GlobalSessionZero(): SessionEffectResult {
        val (res, msg) = runCatching {
            val eq = Equalizer(0, 0)
            val bands = eq.numberOfBands
            eq.release()
            SessionEffectResult.APPLIED to "Session-0 Equalizer probed ($bands bands) — OEM/ROM may still ignore external apps"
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
     * Opt-in Tier 3 global output-mix toggle: enables Session-0 fallback ONLY if runtime probe passes.
     */
    fun setTier3GlobalMixOptIn(enabled: Boolean): Boolean {
        if (!enabled) {
            boostEngine?.setGlobalMixEnabled(false)
            _state.update {
                it.copy(
                    tier3GlobalMixEnabled = false,
                    tier3ProbeStatus = "Tier 3 (Session-0 Global Mix): OPT_IN_DISABLED",
                )
            }
            return false
        }
        val probeRes = probeTier3GlobalSessionZero()
        val allowed = probeRes == SessionEffectResult.APPLIED
        boostEngine?.setGlobalMixEnabled(allowed)
        _state.update { it.copy(tier3GlobalMixEnabled = allowed) }
        return allowed
    }

    private fun releaseSessionEffects(sessionId: Int) {
        runCatching { attachedEnhancers.remove(sessionId)?.release() }
        runCatching { attachedDynamics.remove(sessionId)?.release() }
    }

    fun release() {
        scope.cancel()
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(effectReceiver) }
            receiverRegistered = false
        }
        runCatching { audioManager.unregisterAudioPlaybackCallback(playbackCallback) }
        attachedEnhancers.keys.toList().forEach { releaseSessionEffects(it) }
    }
}
