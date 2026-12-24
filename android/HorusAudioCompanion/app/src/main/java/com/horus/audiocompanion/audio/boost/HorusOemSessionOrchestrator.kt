package com.horus.audiocompanion.audio.boost

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class SenderAttributionTier {
    VERIFIED_MATCH,
    VERIFIED_DIFFERENT_SENDER,
    UNVERIFIED,
}

enum class HorusOemAudioStatus {
    ACTIVE_INTERNAL_PCM,
    ACTIVE_EXTERNAL_PER_SESSION,
    ACTIVE_LEGACY_GLOBAL,
    EFFECT_AVAILABLE_NOT_ACTIVE,
    CONTROL_NOT_HELD,
    INITIALIZATION_FAILED,
    SESSION_NOT_DISCOVERED,
    SESSION_UNSUPPORTED,
    ROUTE_CHANGED,
    WAITING_FOR_VALID_SESSION,
    UNKNOWN,
}

enum class ProductionSessionStatus {
    SESSION_NOT_FOUND,
    SESSION_FOUND,
    SESSION_IDENTITY_UNVERIFIED,
    EFFECT_INIT_FAILED,
    EFFECT_NO_CONTROL,
    EFFECT_ENABLED_UNVERIFIED_OUTPUT,
    EFFECT_ATTACHED_CONTROL_VERIFIED,
    AUDIO_ROUTE_UNSUPPORTED,
    SESSION_DISAPPEARED,
    SESSION_CLEANUP_PENDING,
}

enum class ExternalSessionEventKind {
    OPEN,
    CLOSE,
}

data class NormalizedExternalSessionEvent(
    val kind: ExternalSessionEventKind,
    val packageName: String?,
    val sessionId: Int,
    val senderPackage: String? = null,
    val senderUid: Int? = null,
    val discoverySource: SessionDiscoverySource = SessionDiscoverySource.BROADCAST_OPEN_EFFECT_SESSION,
    val receivedAtMs: Long = System.currentTimeMillis(),
)

enum class OemEffectEngineKind {
    NONE,
    DYNAMICS_PROCESSING,
    LOUDNESS_ENHANCER,
}

enum class ExperimentalLimiterProfile {
    PROFILE_A_BASELINE,
    PROFILE_B_EXPERIMENTAL_LIMITER,
}

data class ExperimentalLimiterConfig(
    val attackTimeMs: Float = 1.0f,
    val releaseTimeMs: Float = 60.0f,
    val ratio: Float = 10.0f,
    val thresholdDb: Float = -1.0f,
    val postGainDb: Float = 0.0f,
    val linkGroup: Int = 0,
) {
    fun validate(): Result<ExperimentalLimiterConfig> {
        if (!attackTimeMs.isFinite() || attackTimeMs < 0.0f || attackTimeMs > 1000.0f) {
            return Result.failure(IllegalArgumentException("Invalid limiter attackTimeMs=$attackTimeMs"))
        }
        if (!releaseTimeMs.isFinite() || releaseTimeMs < 0.0f || releaseTimeMs > 5000.0f) {
            return Result.failure(IllegalArgumentException("Invalid limiter releaseTimeMs=$releaseTimeMs"))
        }
        if (!ratio.isFinite() || ratio < 1.0f || ratio > 100.0f) {
            return Result.failure(IllegalArgumentException("Invalid limiter ratio=$ratio"))
        }
        if (!thresholdDb.isFinite() || thresholdDb > 0.0f || thresholdDb < -96.0f) {
            return Result.failure(IllegalArgumentException("Invalid limiter thresholdDb=$thresholdDb"))
        }
        if (!postGainDb.isFinite() || postGainDb < -48.0f || postGainDb > 48.0f) {
            return Result.failure(IllegalArgumentException("Invalid limiter postGainDb=$postGainDb"))
        }
        if (linkGroup < 0) {
            return Result.failure(IllegalArgumentException("Invalid limiter linkGroup=$linkGroup"))
        }
        return Result.success(this)
    }

    fun summary(): String =
        "attack=${attackTimeMs}ms,release=${releaseTimeMs}ms,ratio=${ratio}:1,threshold=${thresholdDb}dB,postGain=${postGainDb}dB"
}

data class OemSessionKey(
    val packageName: String,
    val sessionId: Int,
    val senderIdentity: String,
) {
    fun formatted(): String = "$packageName#$sessionId@$senderIdentity"
}

data class OemTrackedSession(
    val key: OemSessionKey,
    val packageName: String,
    val sessionId: Int,
    val reportedSenderPackage: String?,
    val reportedSenderUid: Int?,
    val attributionTier: SenderAttributionTier,
    val openedAtMs: Long,
    val lastUpdatedAtMs: Long,
)

sealed class OemSessionAdmissionResult {
    data class Accepted(
        val session: OemTrackedSession,
        val wasDuplicate: Boolean,
    ) : OemSessionAdmissionResult()

    data class Rejected(val reason: String) : OemSessionAdmissionResult()
}

data class OemEngineTelemetry(
    val status: HorusOemAudioStatus = HorusOemAudioStatus.WAITING_FOR_VALID_SESSION,
    val productionStatus: ProductionSessionStatus = ProductionSessionStatus.SESSION_NOT_FOUND,
    val activeEngine: OemEffectEngineKind = OemEffectEngineKind.NONE,
    val engineClassName: String? = null,
    val sessionId: Int? = null,
    val packageName: String? = null,
    val requestedPriority: Int = DEFAULT_EFFECT_PRIORITY,
    val hasControl: Boolean? = null,
    val isEnabled: Boolean? = null,
    val enableCallResult: Int? = null,
    val requestedGainDb: Float? = null,
    val appliedConfiguration: String? = null,
    val currentRoute: String = "UNKNOWN",
    val activeProfile: ExperimentalLimiterProfile = ExperimentalLimiterProfile.PROFILE_A_BASELINE,
    val experimentalLimiterEnabled: Boolean = false,
    val limiterConfigSummary: String? = null,
    val lastError: String? = null,
    val lastReattachResult: String? = null,
    val lastRollbackStatus: String? = null,
    val selectedDiagnosticSessionId: Int? = null,
    val selectedDiagnosticPackage: String? = null,
    val diagnosticSessionNotice: String? = null,
) {
    companion object {
        const val DEFAULT_EFFECT_PRIORITY = 0
    }
}

object HorusOemStatusMapper {
    fun resolve(
        internalPcmActive: Boolean,
        hasDiscoveredExternalSession: Boolean,
        legacyGlobalEnabled: Boolean,
        effectInitialized: Boolean,
        initializationFailed: Boolean,
        sessionUnsupported: Boolean,
        routeChanging: Boolean,
        hasControl: Boolean?,
        isEnabled: Boolean?,
    ): HorusOemAudioStatus = when {
        internalPcmActive -> HorusOemAudioStatus.ACTIVE_INTERNAL_PCM
        routeChanging -> HorusOemAudioStatus.ROUTE_CHANGED
        sessionUnsupported -> HorusOemAudioStatus.SESSION_UNSUPPORTED
        initializationFailed -> HorusOemAudioStatus.INITIALIZATION_FAILED
        !hasDiscoveredExternalSession && !legacyGlobalEnabled -> HorusOemAudioStatus.SESSION_NOT_DISCOVERED
        !effectInitialized -> HorusOemAudioStatus.WAITING_FOR_VALID_SESSION
        hasControl == false -> HorusOemAudioStatus.CONTROL_NOT_HELD
        hasControl == true && isEnabled == true && hasDiscoveredExternalSession ->
            HorusOemAudioStatus.ACTIVE_EXTERNAL_PER_SESSION
        hasControl == true && isEnabled == true && legacyGlobalEnabled ->
            HorusOemAudioStatus.ACTIVE_LEGACY_GLOBAL
        hasControl == true && isEnabled == false ->
            HorusOemAudioStatus.EFFECT_AVAILABLE_NOT_ACTIVE
        else -> HorusOemAudioStatus.UNKNOWN
    }
}

/**
 * Pure JVM-testable multi-session admission, sender attribution, rate limiting,
 * bounded capacity, and opt-in legacy Session-0 policy.
 *
 * Never activates Session-0 automatically when no external session is present.
 */
class HorusOemSessionOrchestrator(
    private val ownPackageName: String,
    private val maxTrackedSessions: Int = 16,
    private val maxEventsPerWindow: Int = 24,
    private val rateWindowMs: Long = 10_000L,
    private val staleSessionTtlMs: Long = 30L * 60L * 1000L,
) {
    private val sessionsByKey = linkedMapOf<OemSessionKey, OemTrackedSession>()
    private val recentEventTimestamps = ArrayDeque<Long>()
    private val lock = ReentrantLock()
    @Volatile private var legacyGlobalEnabled: Boolean = false
    @Volatile private var selectedDiagnosticKey: OemSessionKey? = null

    fun open(
        packageName: String?,
        sessionId: Int,
        senderPackage: String? = null,
        senderUid: Int? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): OemSessionAdmissionResult = lock.withLock {
        pruneStaleLocked(nowMs)
        if (!recordRateEventLocked(nowMs)) {
            return OemSessionAdmissionResult.Rejected("RATE_LIMIT_EXCEEDED")
        }
        val pkg = packageName?.trim().orEmpty()
        if (!isValidPackageName(pkg)) {
            return OemSessionAdmissionResult.Rejected("INVALID_PACKAGE_NAME")
        }
        if (pkg == ownPackageName) {
            return OemSessionAdmissionResult.Rejected("OWN_PACKAGE_EXCLUDED")
        }
        if (sessionId <= 0) {
            return OemSessionAdmissionResult.Rejected("INVALID_SESSION_ID")
        }

        val cleanSenderPkg = senderPackage?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_PACKAGE_LEN }
        val attribution = classifySender(pkg, cleanSenderPkg, senderUid)
        val senderKey = when {
            cleanSenderPkg != null && senderUid != null && senderUid >= 0 -> "$cleanSenderPkg:$senderUid"
            cleanSenderPkg != null -> cleanSenderPkg
            senderUid != null && senderUid >= 0 -> "uid:$senderUid"
            else -> "UNVERIFIED"
        }
        val key = OemSessionKey(pkg, sessionId, senderKey)

        // Idempotent duplicate OPEN for exact same session key or same (pkg, sessionId)
        val existing = sessionsByKey[key] ?: sessionsByKey.values.firstOrNull {
            it.packageName == pkg && it.sessionId == sessionId
        }
        if (existing != null) {
            val refreshed = existing.copy(lastUpdatedAtMs = nowMs)
            sessionsByKey[existing.key] = refreshed
            return OemSessionAdmissionResult.Accepted(refreshed, wasDuplicate = true)
        }

        if (sessionsByKey.size >= maxTrackedSessions) {
            return OemSessionAdmissionResult.Rejected("SESSION_CAPACITY_EXCEEDED")
        }

        val tracked = OemTrackedSession(
            key = key,
            packageName = pkg,
            sessionId = sessionId,
            reportedSenderPackage = cleanSenderPkg,
            reportedSenderUid = senderUid?.takeIf { it >= 0 },
            attributionTier = attribution,
            openedAtMs = nowMs,
            lastUpdatedAtMs = nowMs,
        )
        sessionsByKey[key] = tracked
        return OemSessionAdmissionResult.Accepted(tracked, wasDuplicate = false)
    }

    fun close(
        packageName: String?,
        sessionId: Int,
        senderPackage: String? = null,
        senderUid: Int? = null,
    ): OemTrackedSession? = lock.withLock {
        if (sessionId <= 0) return null
        val pkg = packageName?.trim().orEmpty()
        val match = sessionsByKey.values.firstOrNull { entry ->
            entry.sessionId == sessionId && (pkg.isEmpty() || entry.packageName == pkg) &&
                (senderPackage == null || entry.reportedSenderPackage == null || entry.reportedSenderPackage == senderPackage) &&
                (senderUid == null || entry.reportedSenderUid == null || entry.reportedSenderUid == senderUid)
        } ?: return null
        sessionsByKey.remove(match.key)
        if (selectedDiagnosticKey == match.key) {
            selectedDiagnosticKey = null
        }
        return match
    }

    fun activeSessions(): List<OemTrackedSession> = lock.withLock { sessionsByKey.values.toList() }

    fun activeSessionIds(): Set<Int> = lock.withLock { sessionsByKey.values.map { it.sessionId }.toSet() }

    fun hasPerSessionTarget(): Boolean = lock.withLock { sessionsByKey.isNotEmpty() }

    fun setLegacyGlobalEnabled(enabled: Boolean) {
        legacyGlobalEnabled = enabled
    }

    fun isLegacyGlobalEnabled(): Boolean = legacyGlobalEnabled

    /**
     * Non-zero per-session targets ALWAYS take precedence over optional legacy Session-0.
     * Legacy Session-0 is NEVER silently enabled when [legacyGlobalEnabled] is false.
     */
    fun shouldUseGlobalSessionZero(): Boolean = lock.withLock {
        legacyGlobalEnabled && sessionsByKey.isEmpty()
    }

    fun selectDiagnosticSession(sessionId: Int?): OemTrackedSession? = lock.withLock {
        if (sessionId == null || sessionId <= 0) {
            selectedDiagnosticKey = null
            return null
        }
        val match = sessionsByKey.values.firstOrNull { it.sessionId == sessionId }
        selectedDiagnosticKey = match?.key
        match
    }

    fun selectedDiagnosticSession(): OemTrackedSession? = lock.withLock {
        val key = selectedDiagnosticKey
        if (key != null) {
            val found = sessionsByKey[key]
            if (found != null) return found
            selectedDiagnosticKey = null
        }
        sessionsByKey.values.lastOrNull()
    }

    fun clear() = lock.withLock {
        sessionsByKey.clear()
        recentEventTimestamps.clear()
        selectedDiagnosticKey = null
    }

    private fun pruneStaleLocked(nowMs: Long) {
        if (staleSessionTtlMs <= 0L) return
        val expired = sessionsByKey.entries
            .filter { nowMs - it.value.lastUpdatedAtMs > staleSessionTtlMs }
            .map { it.key }
        expired.forEach { key ->
            sessionsByKey.remove(key)
            if (selectedDiagnosticKey == key) selectedDiagnosticKey = null
        }
    }

    private fun recordRateEventLocked(nowMs: Long): Boolean {
        while (recentEventTimestamps.isNotEmpty() && nowMs - recentEventTimestamps.first() > rateWindowMs) {
            recentEventTimestamps.removeFirst()
        }
        if (recentEventTimestamps.size >= maxEventsPerWindow) {
            return false
        }
        recentEventTimestamps.addLast(nowMs)
        return true
    }

    companion object {
        private const val MAX_PACKAGE_LEN = 128
        private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

        fun isValidPackageName(pkg: String): Boolean =
            pkg.length in 3..MAX_PACKAGE_LEN && PACKAGE_REGEX.matches(pkg)

        fun classifySender(
            extraPackage: String,
            senderPackage: String?,
            senderUid: Int?,
        ): SenderAttributionTier = when {
            senderPackage == null && (senderUid == null || senderUid < 0) -> SenderAttributionTier.UNVERIFIED
            senderPackage != null && senderPackage == extraPackage -> SenderAttributionTier.VERIFIED_MATCH
            senderPackage != null -> SenderAttributionTier.VERIFIED_DIFFERENT_SENDER
            else -> SenderAttributionTier.UNVERIFIED
        }
    }
}

/**
 * Pure JVM-testable single-engine adapter contract for the dual-engine OEM orchestrator.
 * Each session owns AT MOST ONE active engine instance at a time (DynamicsProcessing OR LoudnessEnhancer).
 */
interface OemSingleEngineHandle {
    val engineKind: OemEffectEngineKind
    val engineClassName: String
    val sessionId: Int
    val requestedPriority: Int
    val profile: ExperimentalLimiterProfile
    val limiterConfig: ExperimentalLimiterConfig?

    fun applyGainDb(gainDb: Float, enabled: Boolean): OemEngineApplyResult
    fun hasControl(): Boolean
    fun isEnabled(): Boolean
    fun isReleased(): Boolean
    fun release()
}

data class OemEngineApplyResult(
    val applied: Boolean,
    val hasControl: Boolean,
    val isEnabled: Boolean,
    val enableCallResult: Int,
    val appliedConfiguration: String,
    val errorReason: String? = null,
)

interface OemDualEngineFactory {
    fun createDynamicsProcessing(
        sessionId: Int,
        priority: Int,
        profile: ExperimentalLimiterProfile,
        limiterConfig: ExperimentalLimiterConfig?,
        onControlLost: (Int) -> Unit,
        onEnableChanged: (Int, Boolean) -> Unit,
    ): Result<OemSingleEngineHandle>

    fun createLoudnessEnhancer(
        sessionId: Int,
        onControlLost: (Int) -> Unit,
        onEnableChanged: (Int, Boolean) -> Unit,
    ): Result<OemSingleEngineHandle>
}

data class OemProfileSwitchResult(
    val succeeded: Boolean,
    val activeProfile: ExperimentalLimiterProfile,
    val experimentalLimiterEnabled: Boolean,
    val targetSessionId: Int?,
    val rolledBack: Boolean,
    val statusCode: String,
    val detail: String,
)

data class OemRouteRebindDecision(
    val sessionId: Int,
    val recreated: Boolean,
    val validWithoutRecreate: Boolean,
    val succeeded: Boolean,
    val reason: String,
)

/**
 * Serialized, pure JVM-testable coordinator for:
 * 1) Dual-engine exclusivity per session (DynamicsProcessing primary, LoudnessEnhancer fallback).
 * 2) Experimental Limiter A/B switching scoped strictly to the selected eligible diagnostic session,
 *    default OFF, never auto-enabled by manufacturer (Xiaomi-safe), with automatic rollback on failure.
 * 3) Route-change re-evaluation: never destroys a valid, controlled handle unnecessarily;
 *    bounded retry on invalid handles; truthful error reporting if recovery fails.
 */
class HorusOemDualEngineCoordinator(
    private val factory: OemDualEngineFactory,
    private val orchestrator: HorusOemSessionOrchestrator,
    private val routeDebounceMs: Long = 200L,
    private val maxRebindRetries: Int = 1,
) {
    private val lock = ReentrantLock()
    private val activeHandles = ConcurrentHashMap<Int, OemSingleEngineHandle>()
    private val sessionProfiles = ConcurrentHashMap<Int, ExperimentalLimiterProfile>()

    @Volatile private var experimentalDynamicsLimiterEnabled: Boolean = false
    @Volatile private var currentRoute: String = "UNKNOWN"
    @Volatile private var requestedGainDb: Float = 0.0f
    @Volatile private var boostEnabled: Boolean = false
    @Volatile private var lastError: String? = null
    @Volatile private var lastReattachResult: String? = null
    @Volatile private var lastRollbackStatus: String? = null
    @Volatile private var diagnosticNotice: String? = null
    @Volatile private var lastRouteEventAtMs: Long = -1L

    fun isExperimentalLimiterEnabled(): Boolean = experimentalDynamicsLimiterEnabled

    fun activeHandleFor(sessionId: Int): OemSingleEngineHandle? = activeHandles[sessionId]

    fun activeEngineCount(): Int = activeHandles.size

    fun attachSession(
        sessionId: Int,
        gainDb: Float,
        enabled: Boolean,
        profileOverride: ExperimentalLimiterProfile? = null,
        limiterConfig: ExperimentalLimiterConfig = ExperimentalLimiterConfig(),
    ): OemEngineTelemetry = lock.withLock {
        requestedGainDb = gainDb.coerceIn(0.0f, HorusBoostPolicy.HARD_CEILING_DB)
        boostEnabled = enabled
        val profile = profileOverride ?: sessionProfiles[sessionId] ?: ExperimentalLimiterProfile.PROFILE_A_BASELINE
        attachSessionLocked(sessionId, requestedGainDb, boostEnabled, profile, limiterConfig)
        snapshotTelemetryLocked(sessionId)
    }

    fun detachSession(sessionId: Int) = lock.withLock {
        releaseHandleLocked(sessionId)
        sessionProfiles.remove(sessionId)
    }

    /**
     * WP-02.01C: Updates gain/enable state across all active production sessions automatically.
     * Preserves each session's profile (Profile A baseline for production; Profile B only on
     * an explicitly selected diagnostic session).
     */
    fun updateProductionGain(gainDb: Float, enabled: Boolean) = lock.withLock {
        requestedGainDb = gainDb.coerceIn(0.0f, HorusBoostPolicy.HARD_CEILING_DB)
        boostEnabled = enabled
        val trackedIds = orchestrator.activeSessionIds()
        trackedIds.forEach { sid ->
            val handle = activeHandles[sid]
            if (handle != null && !handle.isReleased()) {
                val apply = handle.applyGainDb(requestedGainDb, boostEnabled)
                if (!apply.applied || !handle.hasControl()) {
                    val profile = sessionProfiles[sid] ?: ExperimentalLimiterProfile.PROFILE_A_BASELINE
                    attachSessionLocked(sid, requestedGainDb, boostEnabled, profile, handle.limiterConfig ?: ExperimentalLimiterConfig())
                }
            } else if (enabled && requestedGainDb > 0.05f) {
                val profile = sessionProfiles[sid] ?: ExperimentalLimiterProfile.PROFILE_A_BASELINE
                attachSessionLocked(sid, requestedGainDb, boostEnabled, profile, ExperimentalLimiterConfig())
            }
        }
    }

    fun setExperimentalDynamicsLimiterEnabled(
        enabled: Boolean,
        limiterConfig: ExperimentalLimiterConfig = ExperimentalLimiterConfig(),
    ): OemProfileSwitchResult = lock.withLock {
        val target = orchestrator.selectedDiagnosticSession()
        if (target == null) {
            experimentalDynamicsLimiterEnabled = false
            diagnosticNotice = "NO_ELIGIBLE_DIAGNOSTIC_SESSION"
            return OemProfileSwitchResult(
                succeeded = false,
                activeProfile = ExperimentalLimiterProfile.PROFILE_A_BASELINE,
                experimentalLimiterEnabled = false,
                targetSessionId = null,
                rolledBack = false,
                statusCode = "NO_ELIGIBLE_DIAGNOSTIC_SESSION",
                detail = "No eligible external diagnostic session is active; audio path left untouched.",
            )
        }

        val desiredProfile = if (enabled) {
            ExperimentalLimiterProfile.PROFILE_B_EXPERIMENTAL_LIMITER
        } else {
            ExperimentalLimiterProfile.PROFILE_A_BASELINE
        }

        if (desiredProfile == ExperimentalLimiterProfile.PROFILE_B_EXPERIMENTAL_LIMITER) {
            val validation = limiterConfig.validate()
            if (validation.isFailure) {
                val err = validation.exceptionOrNull()?.message ?: "Invalid limiter parameters"
                lastError = err
                lastRollbackStatus = "REJECTED_INVALID_CONFIG_BASELINE_PRESERVED"
                diagnosticNotice = err
                experimentalDynamicsLimiterEnabled = false
                return OemProfileSwitchResult(
                    succeeded = false,
                    activeProfile = sessionProfiles[target.sessionId] ?: ExperimentalLimiterProfile.PROFILE_A_BASELINE,
                    experimentalLimiterEnabled = false,
                    targetSessionId = target.sessionId,
                    rolledBack = false,
                    statusCode = "INVALID_LIMITER_CONFIG",
                    detail = err,
                )
            }
        }

        val previousProfile = sessionProfiles[target.sessionId] ?: ExperimentalLimiterProfile.PROFILE_A_BASELINE
        val previousLimiter = activeHandles[target.sessionId]?.limiterConfig

        // Serialized transition: release old handle on target session ONLY, then create requested profile
        releaseHandleLocked(target.sessionId)
        val created = factory.createDynamicsProcessing(
            sessionId = target.sessionId,
            priority = OemEngineTelemetry.DEFAULT_EFFECT_PRIORITY,
            profile = desiredProfile,
            limiterConfig = if (desiredProfile == ExperimentalLimiterProfile.PROFILE_B_EXPERIMENTAL_LIMITER) limiterConfig else null,
            onControlLost = { sid -> onHandleControlLost(sid) },
            onEnableChanged = { _, _ -> },
        )

        if (created.isSuccess) {
            val handle = created.getOrThrow()
            val apply = handle.applyGainDb(requestedGainDb, boostEnabled)
            if (apply.applied && handle.hasControl()) {
                activeHandles[target.sessionId] = handle
                sessionProfiles[target.sessionId] = desiredProfile
                experimentalDynamicsLimiterEnabled = enabled
                lastError = null
                lastRollbackStatus = "NONE"
                diagnosticNotice = "APPLIED_${desiredProfile.name}"
                return OemProfileSwitchResult(
                    succeeded = true,
                    activeProfile = desiredProfile,
                    experimentalLimiterEnabled = enabled,
                    targetSessionId = target.sessionId,
                    rolledBack = false,
                    statusCode = desiredProfile.name,
                    detail = apply.appliedConfiguration,
                )
            }
            handle.release()
            lastError = apply.errorReason ?: "DynamicsProcessing verification failed after profile switch"
        } else {
            lastError = created.exceptionOrNull()?.message ?: "DynamicsProcessing creation failed"
        }

        // Rollback to previous working profile on target session
        val rollback = factory.createDynamicsProcessing(
            sessionId = target.sessionId,
            priority = OemEngineTelemetry.DEFAULT_EFFECT_PRIORITY,
            profile = previousProfile,
            limiterConfig = previousLimiter,
            onControlLost = { sid -> onHandleControlLost(sid) },
            onEnableChanged = { _, _ -> },
        )
        val rolledBackOk = if (rollback.isSuccess) {
            val restored = rollback.getOrThrow()
            val apply = restored.applyGainDb(requestedGainDb, boostEnabled)
            if (apply.applied && restored.hasControl()) {
                activeHandles[target.sessionId] = restored
                sessionProfiles[target.sessionId] = previousProfile
                true
            } else {
                restored.release()
                false
            }
        } else {
            false
        }

        experimentalDynamicsLimiterEnabled = previousProfile == ExperimentalLimiterProfile.PROFILE_B_EXPERIMENTAL_LIMITER
        lastRollbackStatus = if (rolledBackOk) {
            "ROLLED_BACK_TO_${previousProfile.name}"
        } else {
            "ROLLBACK_FAILED"
        }
        diagnosticNotice = lastRollbackStatus
        return OemProfileSwitchResult(
            succeeded = false,
            activeProfile = previousProfile,
            experimentalLimiterEnabled = experimentalDynamicsLimiterEnabled,
            targetSessionId = target.sessionId,
            rolledBack = rolledBackOk,
            statusCode = lastRollbackStatus ?: "ROLLBACK_FAILED",
            detail = lastError ?: "Profile switch failed",
        )
    }

    /**
     * Evaluates route changes with coalescing debounce.
     * Never destroys/recreates a valid, controlled handle when the route did not change
     * and the handle still has control and matches intended enabled state.
     */
    fun onRouteChanged(
        newRouteLabel: String,
        nowMs: Long = System.currentTimeMillis(),
        forceEvaluate: Boolean = false,
    ): List<OemRouteRebindDecision> = lock.withLock {
        val previousRoute = currentRoute
        val routeActuallyChanged = newRouteLabel != previousRoute
        if (!forceEvaluate && !routeActuallyChanged && lastRouteEventAtMs >= 0L && (nowMs - lastRouteEventAtMs) < routeDebounceMs) {
            return emptyList()
        }
        lastRouteEventAtMs = nowMs
        currentRoute = newRouteLabel

        val activeIds = orchestrator.activeSessionIds()
        // Release handles for sessions no longer tracked
        activeHandles.keys.toList().filterNot { it in activeIds }.forEach { staleId ->
            releaseHandleLocked(staleId)
            sessionProfiles.remove(staleId)
        }

        val decisions = mutableListOf<OemRouteRebindDecision>()
        activeIds.forEach { sid ->
            val handle = activeHandles[sid]
            val intendedEnabled = boostEnabled && requestedGainDb > 0.05f
            val handleValid = handle != null &&
                !handle.isReleased() &&
                handle.hasControl() &&
                (!intendedEnabled || handle.isEnabled())

            if (handleValid && !routeActuallyChanged) {
                decisions += OemRouteRebindDecision(
                    sessionId = sid,
                    recreated = false,
                    validWithoutRecreate = true,
                    succeeded = true,
                    reason = "HANDLE_VALID_KEPT",
                )
                return@forEach
            }
            if (handleValid && routeActuallyChanged) {
                // Re-verify control/enable without tearing down a healthy handle
                val recheck = handle!!.applyGainDb(requestedGainDb, boostEnabled)
                if (recheck.applied && handle.hasControl()) {
                    lastReattachResult = "VERIFIED_IN_PLACE($newRouteLabel)"
                    decisions += OemRouteRebindDecision(
                        sessionId = sid,
                        recreated = false,
                        validWithoutRecreate = true,
                        succeeded = true,
                        reason = "REVERIFIED_IN_PLACE",
                    )
                    return@forEach
                }
            }

            // Handle missing, released, lost control, or failed in-place verification -> bounded recreate
            releaseHandleLocked(sid)
            val profile = sessionProfiles[sid] ?: ExperimentalLimiterProfile.PROFILE_A_BASELINE
            var recovered = false
            var attempt = 0
            while (!recovered && attempt <= maxRebindRetries) {
                attempt++
                recovered = attachSessionLocked(sid, requestedGainDb, boostEnabled, profile, ExperimentalLimiterConfig())
            }
            val reason = if (recovered) {
                "REBOUND_AFTER_${attempt}_ATTEMPT(S)"
            } else {
                "OEM_EFFECT_UNAVAILABLE(rebind_failed_after_${attempt}_attempts)"
            }
            lastReattachResult = reason
            if (!recovered) lastError = reason
            decisions += OemRouteRebindDecision(
                sessionId = sid,
                recreated = true,
                validWithoutRecreate = false,
                succeeded = recovered,
                reason = reason,
            )
        }
        decisions
    }

    fun snapshotTelemetry(
        preferredSessionId: Int? = null,
        internalPcmActive: Boolean = false,
    ): OemEngineTelemetry = lock.withLock {
        snapshotTelemetryLocked(preferredSessionId, internalPcmActive)
    }

    fun releaseAll() = lock.withLock {
        activeHandles.keys.toList().forEach { releaseHandleLocked(it) }
        sessionProfiles.clear()
        experimentalDynamicsLimiterEnabled = false
    }

    private fun attachSessionLocked(
        sessionId: Int,
        gainDb: Float,
        enabled: Boolean,
        profile: ExperimentalLimiterProfile,
        limiterConfig: ExperimentalLimiterConfig,
    ): Boolean {
        // Guarantee exclusivity: release any prior handle on this session first
        releaseHandleLocked(sessionId)

        val dpResult = factory.createDynamicsProcessing(
            sessionId = sessionId,
            priority = OemEngineTelemetry.DEFAULT_EFFECT_PRIORITY,
            profile = profile,
            limiterConfig = if (profile == ExperimentalLimiterProfile.PROFILE_B_EXPERIMENTAL_LIMITER) limiterConfig else null,
            onControlLost = { sid -> onHandleControlLost(sid) },
            onEnableChanged = { _, _ -> },
        )
        if (dpResult.isSuccess) {
            val dpHandle = dpResult.getOrThrow()
            val apply = dpHandle.applyGainDb(gainDb, enabled)
            if (apply.applied && dpHandle.hasControl()) {
                activeHandles[sessionId] = dpHandle
                sessionProfiles[sessionId] = profile
                lastError = null
                return true
            }
            // Release DP before trying LoudnessEnhancer fallback (never stack both)
            dpHandle.release()
            lastError = apply.errorReason ?: "DynamicsProcessing lacks control or failed enablement"
        } else {
            lastError = dpResult.exceptionOrNull()?.message ?: "DynamicsProcessing unavailable"
        }

        // Confirmed DP failure -> LoudnessEnhancer fallback (exclusive)
        val leResult = factory.createLoudnessEnhancer(
            sessionId = sessionId,
            onControlLost = { sid -> onHandleControlLost(sid) },
            onEnableChanged = { _, _ -> },
        )
        if (leResult.isSuccess) {
            val leHandle = leResult.getOrThrow()
            val apply = leHandle.applyGainDb(gainDb, enabled)
            if (apply.applied && leHandle.hasControl()) {
                activeHandles[sessionId] = leHandle
                sessionProfiles[sessionId] = ExperimentalLimiterProfile.PROFILE_A_BASELINE
                lastError = null
                return true
            }
            leHandle.release()
            lastError = "OEM_EFFECT_UNAVAILABLE(${apply.errorReason ?: "LoudnessEnhancer fallback lacks control"})"
        } else {
            lastError = "OEM_EFFECT_UNAVAILABLE(${leResult.exceptionOrNull()?.message ?: "both engines failed"})"
        }
        return false
    }

    private fun onHandleControlLost(sessionId: Int) {
        lastError = "CONTROL_LOST(session=$sessionId)"
    }

    private fun releaseHandleLocked(sessionId: Int) {
        activeHandles.remove(sessionId)?.let { handle ->
            runCatching { handle.release() }
        }
    }

    private fun snapshotTelemetryLocked(
        preferredSessionId: Int? = null,
        internalPcmActive: Boolean = false,
    ): OemEngineTelemetry {
        val diagSession = orchestrator.selectedDiagnosticSession()
        val targetId = preferredSessionId ?: diagSession?.sessionId ?: activeHandles.keys.firstOrNull()
        val handle = targetId?.let { activeHandles[it] }
        val tracked = targetId?.let { id -> orchestrator.activeSessions().firstOrNull { it.sessionId == id } }
        val hasCtrl = handle?.hasControl()
        val isEn = handle?.isEnabled()
        val status = HorusOemStatusMapper.resolve(
            internalPcmActive = internalPcmActive,
            hasDiscoveredExternalSession = orchestrator.hasPerSessionTarget(),
            legacyGlobalEnabled = orchestrator.isLegacyGlobalEnabled(),
            effectInitialized = handle != null && !handle.isReleased(),
            initializationFailed = handle == null && lastError != null,
            sessionUnsupported = lastError?.startsWith("OEM_EFFECT_UNAVAILABLE") == true,
            routeChanging = false,
            hasControl = hasCtrl,
            isEnabled = isEn,
        )
        val productionStatus = when {
            !orchestrator.hasPerSessionTarget() -> ProductionSessionStatus.SESSION_NOT_FOUND
            handle == null && lastError != null -> ProductionSessionStatus.EFFECT_INIT_FAILED
            handle == null && tracked?.attributionTier == SenderAttributionTier.UNVERIFIED ->
                ProductionSessionStatus.SESSION_IDENTITY_UNVERIFIED
            handle == null -> ProductionSessionStatus.SESSION_FOUND
            hasCtrl == false -> ProductionSessionStatus.EFFECT_NO_CONTROL
            hasCtrl == true && isEn == true -> ProductionSessionStatus.EFFECT_ATTACHED_CONTROL_VERIFIED
            isEn == true -> ProductionSessionStatus.EFFECT_ENABLED_UNVERIFIED_OUTPUT
            else -> ProductionSessionStatus.SESSION_FOUND
        }
        return OemEngineTelemetry(
            status = status,
            productionStatus = productionStatus,
            activeEngine = handle?.engineKind ?: OemEffectEngineKind.NONE,
            engineClassName = handle?.engineClassName,
            sessionId = targetId,
            packageName = tracked?.packageName,
            requestedPriority = handle?.requestedPriority ?: OemEngineTelemetry.DEFAULT_EFFECT_PRIORITY,
            hasControl = hasCtrl,
            isEnabled = isEn,
            requestedGainDb = if (boostEnabled) requestedGainDb else 0.0f,
            appliedConfiguration = handle?.let {
                "${it.engineKind.name}(profile=${it.profile.name},limiter=${it.limiterConfig?.summary() ?: "OFF"})"
            },
            currentRoute = currentRoute,
            activeProfile = handle?.profile ?: (diagSession?.sessionId?.let { sessionProfiles[it] }
                ?: ExperimentalLimiterProfile.PROFILE_A_BASELINE),
            experimentalLimiterEnabled = experimentalDynamicsLimiterEnabled,
            limiterConfigSummary = handle?.limiterConfig?.summary(),
            lastError = lastError,
            lastReattachResult = lastReattachResult,
            lastRollbackStatus = lastRollbackStatus,
            selectedDiagnosticSessionId = diagSession?.sessionId,
            selectedDiagnosticPackage = diagSession?.packageName,
            diagnosticSessionNotice = diagnosticNotice,
        )
    }
}
