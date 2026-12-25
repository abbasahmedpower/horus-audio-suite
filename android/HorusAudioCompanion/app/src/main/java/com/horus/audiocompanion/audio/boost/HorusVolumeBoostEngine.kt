package com.horus.audiocompanion.audio.boost

import com.horus.audiocompanion.engine.HorusLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Clean-room serialized Volume Boost Engine:
 * - Serializes all effect lifecycle/gain updates on a dedicated single-thread control executor.
 * - Never recreates effects on slider drag.
 * - Never stacks native Android effects onto HORUS-owned PCM DSP sessions.
 * - Never claims ENABLED when creation/activation fails.
 * - Allows opt-in Session-0 ONLY when a Per-Device Truth Probe measured a real digital delta
 *   on the exact active `(manufacturer, model, androidSdk, outputRoute)`.
 * - Releases external handles immediately on output route change / headset disconnect without
 *   auto-escalating gain.
 */
class HorusVolumeBoostEngine(
    private val effectFactory: HorusAudioEffectFactory,
    private val ownPackageName: String = "com.horus.audiocompanion",
    private val enableGlobalMixByDefault: Boolean = false,
) {
    private val registry = HorusAudioSessionRegistry()
    private val controlExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "HorusBoostControlThread").apply { isDaemon = true }
    }
    private val _state = MutableStateFlow(BoostEngineUiState())
    val state: StateFlow<BoostEngineUiState> = _state.asStateFlow()

    // R12-Fix1: Latest-wins slider coalescing + bounded control-loss reclaim
    private val pendingIntensity = AtomicReference<Int?>(null)
    private val intensityDrainScheduled = AtomicBoolean(false)
    private val globalReclaimAttempts = AtomicInteger(0)
    private val maxGlobalReclaimAttempts = 3

    private var globalHandle: HorusEffectHandle? = null
    @Volatile private var globalMixEnabled: Boolean = false
    @Volatile private var verifiedGlobalRouteKey: DeviceRouteKey? = null
    @Volatile private var verifiedGlobalDeltaDb: Float? = null
    @Volatile private var shutdown = false

    init {
        // Explicit safety rule: Session-0 is NEVER enabled by default without a measured Truth Probe.
        if (enableGlobalMixByDefault) {
            HorusLog.log("HorusBoostEngine", "Ignoring enableGlobalMixByDefault=true until measured Truth Probe verifies device+route")
        }
    }

    /**
     * Legacy/unverified entry point: without a measured [DeviceTruthProbeRecord] for the active
     * route, Session-0 is ALWAYS refused as UNSUPPORTED.
     */
    fun setGlobalMixEnabled(enabled: Boolean) {
        setGlobalMixEnabled(enabled = enabled, probeRecord = null, currentRouteKey = null)
    }

    /**
     * Opt-in experimental Session-0 gate:
     * Activates Session-0 ONLY if [TruthProbeEvaluator.isSessionZeroPermitted] confirms a measured
     * digital level change on the EXACT active `(device, outputRoute)`.
     */
    fun setGlobalMixEnabled(
        enabled: Boolean,
        probeRecord: DeviceTruthProbeRecord?,
        currentRouteKey: DeviceRouteKey?,
    ) {
        if (shutdown) return
        controlExecutor.execute {
            if (!enabled) {
                disableGlobalMixLocked("Opt-in Session-0 disabled by user")
                return@execute
            }
            val key = currentRouteKey
            if (key == null) {
                disableGlobalMixLocked(
                    reason = "Session-0 requires an active DeviceRouteKey and measured Truth Probe",
                    reportUnsupported = true,
                )
                return@execute
            }
            val (permitted, reason) = TruthProbeEvaluator.isSessionZeroPermitted(
                record = probeRecord,
                currentKey = key,
                userOptedIn = true,
            )
            if (!permitted) {
                HorusLog.log("HorusBoostEngine", "Session-0 refused: $reason")
                disableGlobalMixLocked(reason = reason, reportUnsupported = true)
                return@execute
            }

            globalMixEnabled = true
            verifiedGlobalRouteKey = key
            verifiedGlobalDeltaDb = probeRecord?.globalSessionZeroLoudness?.measuredDeltaDb
            val cur = _state.value
            val updatedParams = cur.dspParams.copy(
                boostEnabled = cur.masterEnabled,
                targetGainDb = cur.targetGainDb.db,
            )
            val sessionZeroMb = HorusBoostPolicy.dbToMillibelsFor(
                requestedDb = cur.targetGainDb.db,
                tier = cur.policyTier,
                backend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
            )
            val status = if ((cur.masterEnabled && sessionZeroMb.millibels > 0) || updatedParams.hasActiveProcessing) {
                ensureGlobalHandleLocked(updatedParams)
            } else {
                AudioEffectStatus.DISABLED
            }
            val latest = _state.value
            val active = globalMixEnabled && status != AudioEffectStatus.UNSUPPORTED && status != AudioEffectStatus.CREATION_FAILED
            val activationState = computeActivationState(
                masterEnabled = latest.masterEnabled,
                targetMb = sessionZeroMb.millibels,
                anyEffectEnabled = status == AudioEffectStatus.ENABLED,
                hasTargets = active || registry.activeHandles().isNotEmpty(),
                status = status,
            )
            _state.value = latest.copy(
                globalMixEnabled = active,
                globalMixVerifiedDeltaDb = if (active) verifiedGlobalDeltaDb else null,
                globalMixReason = reason,
                dspParams = updatedParams,
                activeBackend = if (status == AudioEffectStatus.ENABLED) AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO else latest.activeBackend,
                activeStatus = status,
                activationState = activationState,
                capability = if (active) AudioEffectCapability.GLOBAL_PROCESSING_VERIFIED else latest.capability,
                lastInitSuccessAtMs = if (status == AudioEffectStatus.ENABLED) System.currentTimeMillis() else latest.lastInitSuccessAtMs,
                lastFailureReason = if (status == AudioEffectStatus.ENABLED || status == AudioEffectStatus.DISABLED) null else reason,
            )
        }
    }

    /**
     * User-controlled Session-0 activation for live multi-stage DSP (Boost + EQ + Bass + Night Mode + Mute).
     * Never fabricates a measured RMS delta: [verifiedDeltaDb] remains null unless [TruthProbeEvaluator]
     * measured a real digital delta on [currentRouteKey].
     */
    fun setUserGlobalStackEnabled(
        enabled: Boolean,
        currentRouteKey: DeviceRouteKey?,
        reason: String,
        verifiedDeltaDb: Float? = null,
    ) {
        if (shutdown) return
        controlExecutor.execute {
            if (!enabled) {
                disableGlobalMixLocked(reason = reason, reportUnsupported = false)
                return@execute
            }
            val key = currentRouteKey ?: DeviceRouteKey.current("Phone Speaker")
            globalMixEnabled = true
            verifiedGlobalRouteKey = key
            verifiedGlobalDeltaDb = verifiedDeltaDb
            val cur = _state.value
            val updatedParams = cur.dspParams.copy(
                boostEnabled = cur.masterEnabled,
                targetGainDb = if (cur.masterEnabled) cur.targetGainDb.db else 0.0f,
            )
            val status = if ((cur.masterEnabled && cur.targetGainDb.db > 0.05f) || updatedParams.hasActiveProcessing) {
                ensureGlobalHandleLocked(updatedParams)
            } else {
                AudioEffectStatus.DISABLED
            }
            val latest = _state.value
            val active = globalMixEnabled && status != AudioEffectStatus.UNSUPPORTED && status != AudioEffectStatus.CREATION_FAILED
            val anyEnabled = status == AudioEffectStatus.ENABLED || registry.snapshot().any { it.status == AudioEffectStatus.ENABLED }
            val effectiveReason = if (status == AudioEffectStatus.ENABLED || status == AudioEffectStatus.DISABLED) {
                reason
            } else {
                latest.globalMixReason.takeIf { it.isNotBlank() } ?: reason
            }
            _state.value = latest.copy(
                globalMixEnabled = active,
                globalMixVerifiedDeltaDb = if (active) verifiedGlobalDeltaDb else null,
                globalMixReason = effectiveReason,
                dspParams = updatedParams,
                activeBackend = if (status == AudioEffectStatus.ENABLED) AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO else latest.activeBackend,
                activeStatus = status,
                activationState = computeActivationState(
                    masterEnabled = latest.masterEnabled,
                    targetMb = latest.targetGainMb.millibels,
                    anyEffectEnabled = anyEnabled,
                    hasTargets = active || registry.activeHandles().isNotEmpty(),
                    status = status,
                ),
                capability = if (active && verifiedGlobalDeltaDb != null) {
                    AudioEffectCapability.GLOBAL_PROCESSING_VERIFIED
                } else {
                    latest.capability
                },
                lastInitSuccessAtMs = if (status == AudioEffectStatus.ENABLED) System.currentTimeMillis() else latest.lastInitSuccessAtMs,
                lastFailureReason = if (status == AudioEffectStatus.ENABLED || status == AudioEffectStatus.DISABLED) null else effectiveReason,
            )
        }
    }

    fun updateDspParams(transform: (HorusExternalDspParams) -> HorusExternalDspParams) {
        if (shutdown) return
        controlExecutor.execute {
            val cur = _state.value
            val nextParams = transform(cur.dspParams).copy(
                boostEnabled = cur.masterEnabled,
                targetGainDb = if (cur.masterEnabled) cur.targetGainDb.db else 0.0f,
            )
            _state.value = cur.copy(dspParams = nextParams)
            applyAllHandlesLocked(
                targetDb = cur.targetGainDb,
                targetMb = cur.targetGainMb,
                tier = cur.policyTier,
                params = nextParams,
            )
        }
    }

    private fun disableGlobalMixLocked(
        reason: String,
        reportUnsupported: Boolean = false,
    ) {
        globalMixEnabled = false
        verifiedGlobalRouteKey = null
        verifiedGlobalDeltaDb = null
        runCatching { globalHandle?.release() }
        globalHandle = null
        _state.value = _state.value.copy(
            globalMixEnabled = false,
            globalMixVerifiedDeltaDb = null,
            globalMixReason = reason,
            activeStatus = if (reportUnsupported) AudioEffectStatus.UNSUPPORTED else _state.value.activeStatus,
            lastFailureReason = if (reportUnsupported || reason.contains("failed", ignoreCase = true) || reason.contains("revoked", ignoreCase = true)) reason else _state.value.lastFailureReason,
        )
    }

    fun reattachGlobalMix() {
        if (shutdown) return
        controlExecutor.execute {
            if (!globalMixEnabled || verifiedGlobalRouteKey == null) return@execute
            val cur = _state.value
            val params = cur.dspParams.copy(
                boostEnabled = cur.masterEnabled,
                targetGainDb = if (cur.masterEnabled) cur.targetGainDb.db else 0.0f,
            )
            if (!cur.masterEnabled && !params.hasActiveProcessing) return@execute
            val mb = HorusBoostPolicy.dbToMillibelsFor(
                requestedDb = params.targetGainDb,
                tier = cur.policyTier,
                backend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
            )
            if (mb.millibels > 0 || params.hasActiveProcessing) {
                val gst = ensureGlobalHandleLocked(params)
                val latest = _state.value
                val anyEnabled = gst == AudioEffectStatus.ENABLED || registry.snapshot().any { it.status == AudioEffectStatus.ENABLED }
                _state.value = latest.copy(
                    activeStatus = gst,
                    activationState = computeActivationState(
                        masterEnabled = latest.masterEnabled,
                        targetMb = mb.millibels,
                        anyEffectEnabled = anyEnabled,
                        hasTargets = globalMixEnabled || registry.activeHandles().isNotEmpty(),
                        status = gst,
                    ),
                    lastInitSuccessAtMs = if (gst == AudioEffectStatus.ENABLED) System.currentTimeMillis() else latest.lastInitSuccessAtMs,
                    lastFailureReason = if (gst == AudioEffectStatus.ENABLED) null else latest.globalMixReason,
                )
            }
        }
    }

    /**
     * Atomically releases and recreates the single Session-0 handle when switching engine tiers
     * (GENESIS_DP <-> CLEAN_STUDIO <-> DIRECT_LE) while MaxBoost remains ON.
     * Guarantees zero effect stacking and zero band-count mismatch without needing an OFF/ON toggle.
     */
    fun recreateGlobalMixForBackendSwitch() {
        if (shutdown) return
        controlExecutor.execute {
            runCatching { globalHandle?.release() }
            globalHandle = null
            if (!globalMixEnabled || verifiedGlobalRouteKey == null) return@execute
            val cur = _state.value
            val params = cur.dspParams.copy(
                boostEnabled = cur.masterEnabled,
                targetGainDb = if (cur.masterEnabled) cur.targetGainDb.db else 0.0f,
            )
            if (!cur.masterEnabled && !params.hasActiveProcessing) return@execute
            val gst = ensureGlobalHandleLocked(params)
            val latest = _state.value
            val anyEnabled = gst == AudioEffectStatus.ENABLED || registry.snapshot().any { it.status == AudioEffectStatus.ENABLED }
            _state.value = latest.copy(
                activeStatus = gst,
                activationState = computeActivationState(
                    masterEnabled = latest.masterEnabled,
                    targetMb = latest.targetGainMb.millibels,
                    anyEffectEnabled = anyEnabled,
                    hasTargets = globalMixEnabled || registry.activeHandles().isNotEmpty(),
                    status = gst,
                ),
                lastInitSuccessAtMs = if (gst == AudioEffectStatus.ENABLED) System.currentTimeMillis() else latest.lastInitSuccessAtMs,
                lastFailureReason = if (gst == AudioEffectStatus.ENABLED) null else latest.globalMixReason,
            )
        }
    }

    private fun ensureGlobalHandleLocked(params: HorusExternalDspParams): AudioEffectStatus {
        val cappedDb = HorusBoostPolicy.clampGainDbFor(
            requestedDb = params.targetGainDb,
            tier = _state.value.policyTier,
            backend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
        ).db
        val effectiveParams = params.copy(
            boostEnabled = params.boostEnabled && cappedDb > 0.0f,
            targetGainDb = if (params.boostEnabled) cappedDb else 0.0f,
        )
        val wantActive = effectiveParams.hasActiveProcessing
        if (!wantActive && !globalMixEnabled) {
            return AudioEffectStatus.DISABLED
        }
        val existing = globalHandle
        if (existing != null) {
            val st = existing.applyDspParams(effectiveParams)
            if (!wantActive || st == AudioEffectStatus.ENABLED) {
                return st
            }
            runCatching { existing.release() }
            globalHandle = null
        }
        val created = effectFactory.createVerifiedGlobalSessionZero {
            controlExecutor.execute {
                val cur = _state.value
                val shouldReclaim = !shutdown && globalMixEnabled && (cur.masterEnabled || cur.dspParams.hasActiveProcessing)
                runCatching { globalHandle?.release() }
                globalHandle = null
                if (!shouldReclaim) {
                    HorusLog.log("HorusBoostEngine", "Session-0 control lost while boost inactive — staying idle")
                    return@execute
                }
                val attempt = globalReclaimAttempts.incrementAndGet()
                if (attempt <= maxGlobalReclaimAttempts) {
                    val backoffMs = (250L * attempt).coerceAtMost(1_500L)
                    HorusLog.log("HorusBoostEngine", "Verified Session-0 control lost — scheduling bounded reclaim #$attempt in ${backoffMs}ms")
                    _state.value = cur.copy(
                        activeStatus = AudioEffectStatus.CONTROL_NOT_GRANTED,
                        lastFailureReason = "Session-0 control revoked by OEM Audio HAL — reclaiming (#$attempt)",
                    )
                    controlExecutor.schedule({ reattachGlobalMix() }, backoffMs, TimeUnit.MILLISECONDS)
                } else {
                    HorusLog.log("HorusBoostEngine", "Verified Session-0 reclaim cap reached ($maxGlobalReclaimAttempts); pausing retries")
                    _state.value = cur.copy(
                        activeStatus = AudioEffectStatus.CONTROL_NOT_GRANTED,
                        lastFailureReason = "Session-0 control revoked after $maxGlobalReclaimAttempts attempts",
                    )
                }
            }
        }
        if (created.isFailure) {
            val exc = created.exceptionOrNull()
            val st = if (exc is UnsupportedOperationException) {
                AudioEffectStatus.UNSUPPORTED
            } else {
                AudioEffectStatus.CREATION_FAILED
            }
            disableGlobalMixLocked(
                reason = "Session-0 creation failed: ${exc?.message ?: st.name}",
                reportUnsupported = st == AudioEffectStatus.UNSUPPORTED,
            )
            return st
        }
        val handle = created.getOrThrow()
        val st = handle.applyDspParams(effectiveParams)
        val ctrl = runCatching { handle.hasControl() }.getOrDefault(false)
        runCatching {
            android.util.Log.i(
                "HorusBoost",
                "SESSION0_ATTACH wantActive=$wantActive reqDb=${"%.1f".format(effectiveParams.targetGainDb)} " +
                    "backend=${handle.backendType.name} status=$st hasControl=$ctrl",
            )
        }
        if (wantActive && st != AudioEffectStatus.ENABLED) {
            handle.release()
            val failMsg = if (!ctrl || st == AudioEffectStatus.CONTROL_NOT_GRANTED) {
                "Session-0 control conflict (another booster or Dolby DAP holds control)"
            } else {
                "Session-0 enable failed ($st)"
            }
            disableGlobalMixLocked(reason = failMsg, reportUnsupported = false)
            return if (!ctrl) AudioEffectStatus.CONTROL_NOT_GRANTED else st
        }
        globalMixEnabled = true
        globalReclaimAttempts.set(0)
        if (verifiedGlobalRouteKey == null) {
            verifiedGlobalRouteKey = DeviceRouteKey.current("Auto Session-0")
        }
        globalHandle = handle
        return st
    }

    /**
     * Safety rule (R-10):
     * - On headset disconnect -> speaker: immediately releases external handles and resets boost to 0 dB.
     * - On normal route switch (e.g. Speaker <-> Bluetooth): releases old handles to prevent pop,
     *   preserves user masterEnabled/requestedIntensity so HorusSessionBrain auto-reattaches on the new route.
     */
    fun onOutputRouteChanged(newRouteKey: DeviceRouteKey, isHeadsetDisconnect: Boolean) {
        if (shutdown) return
        controlExecutor.execute {
            val reason = if (isHeadsetDisconnect) {
                "Safety release: headset disconnected (route=${newRouteKey.outputRoute}); boost reset to 0 dB"
            } else {
                "Route switched to ${newRouteKey.outputRoute}; releasing old handle for clean auto-reattach"
            }
            HorusLog.log("HorusBoostEngine", reason)
            verifiedGlobalRouteKey = null
            verifiedGlobalDeltaDb = null
            runCatching { globalHandle?.release() }
            globalHandle = null
            registry.releaseAll()
            if (isHeadsetDisconnect) {
                globalMixEnabled = false
                _state.value = _state.value.copy(
                    masterEnabled = false,
                    activationState = BoostActivationState.WAITING_FOR_ROUTE,
                    targetGainDb = TargetGainDb(0.0f),
                    targetGainMb = TargetGainMillibels(0),
                    activeBackend = AudioEffectBackend.NONE,
                    activeStatus = AudioEffectStatus.RELEASED,
                    activeSessions = emptyList(),
                    globalMixEnabled = false,
                    globalMixVerifiedDeltaDb = null,
                    globalMixReason = reason,
                    dspParams = _state.value.dspParams.copy(
                        boostEnabled = false,
                        targetGainDb = 0.0f,
                        muted = false,
                    ),
                    lastFailureReason = null,
                )
            } else {
                _state.value = _state.value.copy(
                    activationState = BoostActivationState.WAITING_FOR_ROUTE,
                    activeStatus = AudioEffectStatus.RELEASED,
                    activeSessions = emptyList(),
                    globalMixVerifiedDeltaDb = null,
                    globalMixReason = reason,
                    lastFailureReason = null,
                )
            }
        }
    }

    fun setMasterEnabled(enabled: Boolean) {
        if (shutdown) return
        controlExecutor.execute {
            val cur = _state.value
            val nextDb = if (enabled) {
                HorusBoostPolicy.intensityToTargetGainDb(cur.requestedIntensity, cur.policyTier)
            } else {
                TargetGainDb(0.0f)
            }
            val nextMb = HorusBoostPolicy.dbToMillibels(nextDb.db)
            val nextParams = cur.dspParams.copy(
                boostEnabled = enabled,
                targetGainDb = nextDb.db,
            )
            _state.value = cur.copy(
                masterEnabled = enabled,
                targetGainDb = nextDb,
                targetGainMb = nextMb,
                dspParams = nextParams,
            )
            applyAllHandlesLocked(
                targetDb = nextDb,
                targetMb = nextMb,
                tier = cur.policyTier,
                params = nextParams,
            )
        }
    }

    fun setPolicyTier(tier: BoostPolicyTier) {
        if (shutdown) return
        controlExecutor.execute {
            val cur = _state.value
            val clampedDb = HorusBoostPolicy.intensityToTargetGainDb(cur.requestedIntensity, tier)
            val clampedMb = HorusBoostPolicy.dbToMillibels(clampedDb.db)
            val nextParams = cur.dspParams.copy(
                boostEnabled = cur.masterEnabled,
                targetGainDb = if (cur.masterEnabled) clampedDb.db else 0.0f,
            )
            _state.value = cur.copy(
                policyTier = tier,
                targetGainDb = if (cur.masterEnabled) clampedDb else TargetGainDb(0.0f),
                targetGainMb = if (cur.masterEnabled) clampedMb else TargetGainMillibels(0),
                dspParams = nextParams,
            )
            if (cur.masterEnabled || nextParams.hasActiveProcessing) {
                applyAllHandlesLocked(clampedDb, clampedMb, tier, nextParams)
            }
        }
    }

    fun setRequestedGainDb(gainDb: Float) {
        if (shutdown) return
        val safeDb = if (gainDb.isFinite()) gainDb.coerceIn(0.0f, HorusBoostPolicy.HARD_CEILING_DB) else 0.0f
        controlExecutor.execute {
            val cur = _state.value
            val clampedTierDb = TargetGainDb(safeDb.coerceIn(0.0f, cur.policyTier.maxGainDb))
            val targetMb = HorusBoostPolicy.dbToMillibels(clampedTierDb.db)
            val pct = ((clampedTierDb.db / cur.policyTier.maxGainDb.coerceAtLeast(1.0f)) * 100.0f)
                .toInt()
                .coerceIn(0, 100)
            val nextParams = cur.dspParams.copy(
                boostEnabled = cur.masterEnabled,
                targetGainDb = if (cur.masterEnabled) clampedTierDb.db else 0.0f,
            )
            _state.value = cur.copy(
                requestedIntensity = RequestedBoostIntensity(pct),
                targetGainDb = if (cur.masterEnabled) clampedTierDb else TargetGainDb(0.0f),
                targetGainMb = if (cur.masterEnabled) targetMb else TargetGainMillibels(0),
                dspParams = nextParams,
            )
            if (cur.masterEnabled || nextParams.hasActiveProcessing) {
                applyAllHandlesLocked(clampedTierDb, targetMb, cur.policyTier, nextParams)
            }
        }
    }

    fun releaseAll() {
        if (shutdown) return
        controlExecutor.execute {
            globalMixEnabled = false
            verifiedGlobalRouteKey = null
            verifiedGlobalDeltaDb = null
            runCatching { globalHandle?.release() }
            globalHandle = null
            registry.releaseAll()
            _state.value = _state.value.copy(
                masterEnabled = false,
                activationState = BoostActivationState.OFF,
                targetGainDb = TargetGainDb(0.0f),
                targetGainMb = TargetGainMillibels(0),
                activeStatus = AudioEffectStatus.RELEASED,
                activeSessions = emptyList(),
                globalMixEnabled = false,
                globalMixVerifiedDeltaDb = null,
                lastFailureReason = null,
            )
        }
    }

    /**
     * R12-BOOST-LIVE-FIX: Direct 0..1000% Boost Index entry point (`0.0..+30.0 dB` via [HorusExtremeBoostCurve]).
     * Eliminates 0..100 clamping and applies target gain atomically with masterEnabled on `controlExecutor`.
     */
    fun setBoostIndex(
        enabled: Boolean,
        boostIndex: Int,
        extremeOptIn: ExtremeBoostOptIn = ExtremeBoostOptIn(false),
    ) {
        if (shutdown) return
        val clampedIdx = HorusExtremeBoostCurve.clampIndex(boostIndex, extremeOptIn).value
        val requestedDb = HorusExtremeBoostCurve.indexToRequestedGainDb(clampedIdx, extremeOptIn).db
        val targetTier = when (HorusExtremeBoostCurve.zoneForIndex(clampedIdx)) {
            BoostZone.EXTREME -> BoostPolicyTier.LAB
            BoostZone.PRO_TURBO -> BoostPolicyTier.EXTENDED
            else -> BoostPolicyTier.DEFAULT_SAFE
        }
        controlExecutor.execute {
            val cur = _state.value
            val effectiveDb = TargetGainDb(if (enabled) requestedDb else 0.0f)
            val effectiveMb = TargetGainMillibels(if (enabled) HorusExtremeBoostCurve.indexToMillibels(clampedIdx, extremeOptIn) else 0)
            val legacyPct = ((clampedIdx / 10.0f).toInt()).coerceIn(0, 100)
            val nextParams = cur.dspParams.copy(
                boostEnabled = enabled && effectiveDb.db > 0.0f,
                targetGainDb = effectiveDb.db,
            )
            AndroidLoudnessEnhancerFactory.lastRequestedBoostIndex = clampedIdx
            runCatching {
                android.util.Log.i(
                    "HorusBoost",
                    "SET_BOOST_INDEX enabled=$enabled boostIndex=$clampedIdx reqDb=${"%.1f".format(requestedDb)} " +
                        "tier=${AndroidLoudnessEnhancerFactory.activePowerTier} zone=${HorusExtremeBoostCurve.zoneForIndex(clampedIdx)} optIn=${extremeOptIn.enabled} globalMix=$globalMixEnabled",
                )
            }
            _state.value = cur.copy(
                masterEnabled = enabled,
                policyTier = targetTier,
                requestedIntensity = RequestedBoostIntensity(legacyPct),
                boostIndex = clampedIdx,
                powerTier = AndroidLoudnessEnhancerFactory.activePowerTier,
                targetGainDb = effectiveDb,
                targetGainMb = effectiveMb,
                dspParams = nextParams,
            )
            applyAllHandlesLocked(
                targetDb = effectiveDb,
                targetMb = effectiveMb,
                tier = targetTier,
                params = nextParams,
            )
        }
    }

    /**
     * Switches power tier (`CLEAN_STUDIO`, `EXTREME_DIRECT`, `UNLEASHED_OVERDRIVE`) atomically:
     * releases any existing Session-0 handle immediately so Equalizer/BassBoost are NEVER leaked
     * when exiting Unleashed Overdrive, then re-attaches cleanly if boost is active.
     */
    fun setPowerTier(
        tier: HorusBoostPowerTier,
        bassOverdriveEnabled: Boolean = AndroidLoudnessEnhancerFactory.unleashedBassOverdriveEnabled,
    ) {
        if (shutdown) return
        controlExecutor.execute {
            val changed = AndroidLoudnessEnhancerFactory.activePowerTier != tier ||
                AndroidLoudnessEnhancerFactory.unleashedBassOverdriveEnabled != bassOverdriveEnabled
            AndroidLoudnessEnhancerFactory.activePowerTier = tier
            AndroidLoudnessEnhancerFactory.unleashedBassOverdriveEnabled = bassOverdriveEnabled
            if (changed) {
                runCatching { globalHandle?.release() }
                globalHandle = null
            }
            val cur = _state.value
            runCatching {
                android.util.Log.i(
                    "HorusBoost",
                    "SET_POWER_TIER tier=$tier bassOverdrive=$bassOverdriveEnabled changed=$changed masterEnabled=${cur.masterEnabled} globalMix=$globalMixEnabled boostIndex=${cur.boostIndex}",
                )
            }
            _state.value = cur.copy(powerTier = tier)
            if (cur.masterEnabled || cur.dspParams.hasActiveProcessing) {
                applyAllHandlesLocked(cur.targetGainDb, cur.targetGainMb, cur.policyTier, cur.dspParams)
            } else {
                _state.value = _state.value.copy(
                    activeEffectCount = 0,
                    eqAllBandGainMb = 0,
                    readBackGainMb = null,
                )
            }
        }
    }

    fun setIntensity(percent: Int) {
        if (shutdown) return
        val clamped = percent.coerceIn(0, 100)
        pendingIntensity.set(clamped)
        if (intensityDrainScheduled.compareAndSet(false, true)) {
            controlExecutor.execute {
                try {
                    while (!shutdown) {
                        val nextPct = pendingIntensity.getAndSet(null) ?: break
                        val safeIntensity = RequestedBoostIntensity(nextPct)
                        val cur = _state.value
                        val targetDb = HorusBoostPolicy.intensityToTargetGainDb(safeIntensity, cur.policyTier)
                        val targetMb = HorusBoostPolicy.dbToMillibels(targetDb.db)
                        val nextParams = cur.dspParams.copy(
                            boostEnabled = cur.masterEnabled,
                            targetGainDb = if (cur.masterEnabled) targetDb.db else 0.0f,
                        )
                        _state.value = cur.copy(
                            requestedIntensity = safeIntensity,
                            targetGainDb = if (cur.masterEnabled) targetDb else TargetGainDb(0.0f),
                            targetGainMb = if (cur.masterEnabled) targetMb else TargetGainMillibels(0),
                            dspParams = nextParams,
                        )
                        if (cur.masterEnabled || nextParams.hasActiveProcessing) {
                            applyAllHandlesLocked(targetDb, targetMb, cur.policyTier, nextParams)
                        }
                    }
                } finally {
                    intensityDrainScheduled.set(false)
                    if (pendingIntensity.get() != null && !shutdown) {
                        setIntensity(pendingIntensity.get() ?: clamped)
                    }
                }
            }
        }
    }

    fun onThirdPartySessionOpened(
        pkgName: String,
        rawSessionId: Int,
        nowMs: Long = System.currentTimeMillis(),
        discoverySource: SessionDiscoverySource = SessionDiscoverySource.BROADCAST_OPEN_EFFECT_SESSION,
        measuredDeltaDb: Float? = null,
        onResult: ((ManagedSessionEntry) -> Unit)? = null,
    ) {
        if (shutdown) return
        val pkg = AudioPackageIdentity(pkgName.trim())
        val sid = AudioSessionId(rawSessionId)
        if (!pkg.isValid || !sid.isValidNonZero) {
            HorusLog.log("HorusBoostEngine", "Rejected invalid session open: pkg='${pkg.packageName}', sid=${sid.id}")
            return
        }
        // Prevent double-application of native effects onto HORUS-owned PCM DSP sessions
        if (pkg.packageName == ownPackageName) {
            HorusLog.log("HorusBoostEngine", "Skipped native effect on own HORUS PCM DSP session=${sid.id}")
            return
        }

        controlExecutor.execute {
            if (registry.contains(pkg, sid)) {
                val existing = registry.snapshot().firstOrNull { it.packageIdentity == pkg && it.sessionId == sid }
                if (existing != null) onResult?.invoke(existing)
                return@execute
            }

            val cur = _state.value
            val rawGainDb = if (cur.masterEnabled) cur.targetGainDb.db else 0.0f

            var createdHandle: HorusEffectHandle? = null
            var status: AudioEffectStatus
            var capability: AudioEffectCapability
            var reason: String
            var effectiveGainDb = 0.0f

            val result = effectFactory.createForSession(sid) { lostSid ->
                controlExecutor.execute {
                    registry.markControlLost(lostSid)
                    val latest = _state.value
                    val anyStillActive = latest.globalMixEnabled || registry.snapshot().any { it.status == AudioEffectStatus.ENABLED }
                    _state.value = latest.copy(
                        activeStatus = AudioEffectStatus.CONTROL_NOT_GRANTED,
                        activationState = if (anyStillActive) BoostActivationState.ACTIVE_SUPPORTED_TARGET else BoostActivationState.FAILED,
                        activeSessions = registry.snapshot(),
                        lastFailureReason = "Audio effect control lost on session ${lostSid.id}",
                    )
                }
            }

            if (result.isFailure) {
                val exc = result.exceptionOrNull()
                status = if (exc is UnsupportedOperationException) AudioEffectStatus.UNSUPPORTED else AudioEffectStatus.CREATION_FAILED
                capability = AudioEffectCapability.UNSUPPORTED
                reason = exc?.message ?: "Effect creation failed"
            } else {
                val handle = result.getOrThrow()
                val cappedDb = HorusBoostPolicy.clampGainDbFor(rawGainDb, cur.policyTier, handle.backendType)
                val effectiveParams = cur.dspParams.copy(
                    boostEnabled = cur.masterEnabled && cappedDb.db > 0.0f,
                    targetGainDb = if (cur.masterEnabled) cappedDb.db else 0.0f,
                )
                val wantActive = effectiveParams.hasActiveProcessing
                val applyRes = handle.applyDspParams(effectiveParams)
                if (wantActive && applyRes != AudioEffectStatus.ENABLED) {
                    handle.release()
                    status = applyRes
                    capability = AudioEffectCapability.UNSUPPORTED
                    reason = "Effect enablement failed ($applyRes)"
                } else {
                    createdHandle = handle
                    effectiveGainDb = if (cur.masterEnabled && cappedDb.db > 0.0f) cappedDb.db else 0.0f
                    status = if (wantActive) AudioEffectStatus.ENABLED else AudioEffectStatus.CREATED
                    capability = AudioEffectCapability.THIRD_PARTY_SESSION_SUPPORTED
                    reason = "Attached ${handle.backendType.name} via ${discoverySource.name} ($applyRes)"
                }
            }

            val entry = ManagedSessionEntry(
                packageIdentity = pkg,
                sessionId = sid,
                backend = createdHandle?.backendType ?: AudioEffectBackend.NONE,
                status = status,
                capability = capability,
                appliedGainDb = effectiveGainDb,
                reason = reason,
                updatedAtMs = nowMs,
                discoverySource = discoverySource,
                measuredDeltaDb = measuredDeltaDb,
            )
            registry.registerOrReuse(pkg, sid, entry) { createdHandle }
            val latest = _state.value
            val sessions = registry.snapshot()
            val anyEnabled = latest.globalMixEnabled || sessions.any { it.status == AudioEffectStatus.ENABLED }
            val resolvedStatus = if (status == AudioEffectStatus.ENABLED || !anyEnabled) status else latest.activeStatus
            _state.value = latest.copy(
                activeBackend = createdHandle?.backendType ?: latest.activeBackend,
                activeStatus = resolvedStatus,
                activationState = computeActivationState(
                    masterEnabled = latest.masterEnabled,
                    targetMb = latest.targetGainMb.millibels,
                    anyEffectEnabled = anyEnabled,
                    hasTargets = latest.globalMixEnabled || registry.activeHandles().isNotEmpty(),
                    status = resolvedStatus,
                ),
                activeSessions = sessions,
                lastInitSuccessAtMs = if (status == AudioEffectStatus.ENABLED) nowMs else latest.lastInitSuccessAtMs,
                lastFailureReason = if (status == AudioEffectStatus.ENABLED || status == AudioEffectStatus.CREATED) latest.lastFailureReason else reason,
            )
            onResult?.invoke(entry)
        }
    }

    fun reattachSession(sessionId: Int) {
        if (shutdown || sessionId <= 0) return
        controlExecutor.execute {
            val cur = _state.value
            val params = cur.dspParams.copy(
                boostEnabled = cur.masterEnabled,
                targetGainDb = if (cur.masterEnabled) cur.targetGainDb.db else 0.0f,
            )
            var matched = false
            var recreatedEntry: ManagedSessionEntry? = null
            registry.forEachActiveSlot { entry, handle ->
                if (entry.sessionId.id != sessionId) return@forEachActiveSlot entry
                matched = true
                val wantActive = params.hasActiveProcessing
                // Do not destroy a valid, controlled handle unnecessarily on route events.
                if (handle.hasControl() && (!wantActive || entry.status == AudioEffectStatus.ENABLED)) {
                    val verifyStatus = handle.applyDspParams(params)
                    if (!wantActive || verifyStatus == AudioEffectStatus.ENABLED) {
                        return@forEachActiveSlot entry.copy(
                            status = verifyStatus,
                            reason = "Route re-evaluated: existing handle verified ($verifyStatus)",
                            updatedAtMs = System.currentTimeMillis(),
                        )
                    }
                }
                recreatedEntry = entry
                entry
            }
            val stale = recreatedEntry
            if (matched && stale != null) {
                registry.closeSession(stale.packageIdentity, stale.sessionId)
                onThirdPartySessionOpened(
                    pkgName = stale.packageIdentity.packageName,
                    rawSessionId = stale.sessionId.id,
                    discoverySource = stale.discoverySource,
                    measuredDeltaDb = stale.measuredDeltaDb,
                )
            }
        }
    }

    fun onThirdPartySessionClosed(pkgName: String, rawSessionId: Int) {
        if (shutdown) return
        val pkg = AudioPackageIdentity(pkgName.trim())
        val sid = AudioSessionId(rawSessionId)
        if (!pkg.isValid || !sid.isValidNonZero) return

        controlExecutor.execute {
            registry.closeSession(pkg, sid)
            val latest = _state.value
            val sessions = registry.snapshot()
            val anyEnabled = latest.globalMixEnabled || sessions.any { it.status == AudioEffectStatus.ENABLED }
            val resolvedStatus = when {
                !latest.masterEnabled || latest.targetGainMb.millibels <= 0 -> AudioEffectStatus.DISABLED
                anyEnabled -> AudioEffectStatus.ENABLED
                else -> AudioEffectStatus.DISABLED
            }
            _state.value = latest.copy(
                activeStatus = resolvedStatus,
                activationState = computeActivationState(
                    masterEnabled = latest.masterEnabled,
                    targetMb = latest.targetGainMb.millibels,
                    anyEffectEnabled = anyEnabled,
                    hasTargets = latest.globalMixEnabled || registry.activeHandles().isNotEmpty(),
                    status = resolvedStatus,
                ),
                activeSessions = sessions,
            )
        }
    }

    private fun applyAllHandlesLocked(
        targetDb: TargetGainDb,
        targetMb: TargetGainMillibels,
        tier: BoostPolicyTier,
        params: HorusExternalDspParams = _state.value.dspParams,
    ) {
        val nowMs = System.currentTimeMillis()
        var anyEnabled = false
        var lastFailure: AudioEffectStatus? = null
        val wantGlobalOrSlot = params.hasActiveProcessing
        if (globalMixEnabled) {
            if (wantGlobalOrSlot) {
                val gst = ensureGlobalHandleLocked(params)
                if (gst == AudioEffectStatus.ENABLED) anyEnabled = true else lastFailure = gst
            } else {
                runCatching { globalHandle?.applyDspParams(params) }
            }
        }
        registry.forEachActiveSlot { entry, handle ->
            val cappedDb = HorusBoostPolicy.clampGainDbFor(targetDb.db, tier, handle.backendType)
            val slotParams = params.copy(
                boostEnabled = params.boostEnabled && cappedDb.db > 0.0f,
                targetGainDb = if (params.boostEnabled) cappedDb.db else 0.0f,
            )
            val finalStatus = handle.applyDspParams(slotParams)
            if (finalStatus == AudioEffectStatus.ENABLED) {
                anyEnabled = true
            } else if (slotParams.hasActiveProcessing) {
                lastFailure = finalStatus
            }
            entry.copy(
                status = finalStatus,
                appliedGainDb = if (finalStatus == AudioEffectStatus.ENABLED && slotParams.boostEnabled) cappedDb.db else 0.0f,
                reason = when (finalStatus) {
                    AudioEffectStatus.ENABLED -> "Active ${handle.backendType.name} (+${"%.1f".format(cappedDb.db)} dB)"
                    AudioEffectStatus.DISABLED -> "Standby ${handle.backendType.name} (+0.0 dB)"
                    else -> "Gain update failed ($finalStatus)"
                },
                updatedAtMs = nowMs,
            )
        }
        val latest = _state.value
        val hasTargets = latest.globalMixEnabled || registry.activeHandles().isNotEmpty()
        val resolvedStatus = when {
            !latest.masterEnabled && !params.hasActiveProcessing -> AudioEffectStatus.DISABLED
            anyEnabled -> AudioEffectStatus.ENABLED
            lastFailure != null -> lastFailure!!
            else -> AudioEffectStatus.DISABLED
        }
        val activeReadBackHandle = globalHandle ?: registry.activeHandles().firstOrNull()
        val readBackMb = activeReadBackHandle?.readBackTargetGainMillibels()
        val eqAllBandMb = activeReadBackHandle?.appliedEqAllBandGainMb() ?: 0
        val effCount = activeReadBackHandle?.activeEffectCount() ?: 0
        val vendorClamped = activeReadBackHandle?.isVendorClamped() == true
        val ctrlOwned = activeReadBackHandle?.hasControl() == true
        runCatching {
            android.util.Log.i(
                "HorusBoost",
                "boostIndex=${latest.boostIndex} tier=${AndroidLoudnessEnhancerFactory.activePowerTier} requestedGainDb=${"%.1f".format(targetDb.db)} " +
                    "targetGainMb=${targetMb.millibels} readBackGainMb=${readBackMb ?: -1} eqMb=$eqAllBandMb effects=$effCount hasControl=$ctrlOwned",
            )
        }
        _state.value = latest.copy(
            activeStatus = resolvedStatus,
            powerTier = AndroidLoudnessEnhancerFactory.activePowerTier,
            readBackGainMb = readBackMb,
            eqAllBandGainMb = eqAllBandMb,
            activeEffectCount = effCount,
            halMaxGainMbProbed = AndroidLoudnessEnhancerFactory.lastProbedHalMaxGainMb,
            vendorClamped = vendorClamped,
            hasControl = ctrlOwned,
            activeBackend = when {
                anyEnabled && latest.globalMixEnabled -> AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO
                anyEnabled && registry.activeHandles().isNotEmpty() -> registry.activeHandles().first().backendType
                !latest.masterEnabled && !params.hasActiveProcessing -> AudioEffectBackend.NONE
                else -> latest.activeBackend
            },
            activationState = computeActivationState(
                masterEnabled = latest.masterEnabled,
                targetMb = targetMb.millibels,
                anyEffectEnabled = anyEnabled,
                hasTargets = hasTargets,
                status = resolvedStatus,
            ),
            activeSessions = registry.snapshot(),
            lastInitSuccessAtMs = if (anyEnabled) nowMs else latest.lastInitSuccessAtMs,
            lastFailureReason = if (lastFailure != null && !anyEnabled) {
                latest.globalMixReason.takeIf { !latest.globalMixEnabled } ?: "Gain update failed ($lastFailure)"
            } else if (anyEnabled) {
                null
            } else {
                latest.lastFailureReason
            },
        )
    }

    private fun computeActivationState(
        masterEnabled: Boolean,
        targetMb: Int,
        anyEffectEnabled: Boolean,
        hasTargets: Boolean,
        status: AudioEffectStatus,
    ): BoostActivationState = when {
        !masterEnabled -> BoostActivationState.OFF
        targetMb <= 0 -> BoostActivationState.STANDBY_ZERO_GAIN
        anyEffectEnabled -> BoostActivationState.ACTIVE_SUPPORTED_TARGET
        status == AudioEffectStatus.UNSUPPORTED -> BoostActivationState.LIMITED_PLATFORM_SUPPORT
        status == AudioEffectStatus.CREATION_FAILED ||
            status == AudioEffectStatus.UPDATE_FAILED ||
            status == AudioEffectStatus.CONTROL_NOT_GRANTED -> BoostActivationState.FAILED
        !hasTargets -> BoostActivationState.WAITING_FOR_TARGET
        else -> BoostActivationState.INITIALIZING
    }

    fun awaitIdleForTest(timeoutMs: Long = 1000L): Boolean {
        val future = controlExecutor.submit { }
        return runCatching { future.get(timeoutMs, TimeUnit.MILLISECONDS); true }.getOrDefault(false)
    }

    fun shutdown() {
        shutdown = true
        controlExecutor.execute {
            globalMixEnabled = false
            verifiedGlobalRouteKey = null
            verifiedGlobalDeltaDb = null
            runCatching { globalHandle?.release() }
            globalHandle = null
            registry.releaseAll()
            _state.value = _state.value.copy(
                masterEnabled = false,
                activeStatus = AudioEffectStatus.RELEASED,
                activeSessions = emptyList(),
                globalMixEnabled = false,
                globalMixVerifiedDeltaDb = null,
            )
        }
        controlExecutor.shutdown()
        runCatching { controlExecutor.awaitTermination(50, TimeUnit.MILLISECONDS) }
    }
}
