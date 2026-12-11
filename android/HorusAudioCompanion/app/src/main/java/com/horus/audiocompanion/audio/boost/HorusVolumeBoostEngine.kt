package com.horus.audiocompanion.audio.boost

import com.horus.audiocompanion.engine.HorusLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    private val controlExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HorusBoostControlThread").apply { isDaemon = true }
    }
    private val _state = MutableStateFlow(BoostEngineUiState())
    val state: StateFlow<BoostEngineUiState> = _state.asStateFlow()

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
            val sessionZeroMb = HorusBoostPolicy.dbToMillibelsFor(
                requestedDb = cur.targetGainDb.db,
                tier = cur.policyTier,
                backend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
            )
            val status = if (cur.masterEnabled && sessionZeroMb.millibels > 0) {
                ensureGlobalHandleLocked(sessionZeroMb.millibels)
            } else {
                AudioEffectStatus.DISABLED
            }
            val active = globalMixEnabled && status != AudioEffectStatus.UNSUPPORTED && status != AudioEffectStatus.CREATION_FAILED
            _state.value = _state.value.copy(
                globalMixEnabled = active,
                globalMixVerifiedDeltaDb = if (active) verifiedGlobalDeltaDb else null,
                globalMixReason = reason,
                activeBackend = if (status == AudioEffectStatus.ENABLED) AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO else _state.value.activeBackend,
                activeStatus = status,
                capability = if (active) AudioEffectCapability.GLOBAL_PROCESSING_VERIFIED else _state.value.capability,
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
        )
    }

    fun reattachGlobalMix() {
        if (shutdown) return
        controlExecutor.execute {
            if (!globalMixEnabled || verifiedGlobalRouteKey == null) return@execute
            val cur = _state.value
            if (!cur.masterEnabled) return@execute
            val mb = HorusBoostPolicy.dbToMillibelsFor(
                requestedDb = cur.targetGainDb.db,
                tier = cur.policyTier,
                backend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
            )
            if (mb.millibels > 0) {
                ensureGlobalHandleLocked(mb.millibels)
            }
        }
    }

    private fun ensureGlobalHandleLocked(gainMb: Int): AudioEffectStatus {
        if (!globalMixEnabled || verifiedGlobalRouteKey == null) {
            return AudioEffectStatus.UNSUPPORTED
        }
        val existing = globalHandle
        if (existing != null) {
            val upd = existing.setTargetGainMillibels(gainMb)
            if (upd == AudioEffectStatus.UPDATE_FAILED) return upd
            return existing.setEnabled(gainMb > 0)
        }
        val created = effectFactory.createVerifiedGlobalSessionZero {
            controlExecutor.execute {
                HorusLog.log("HorusBoostEngine", "Verified Session-0 control lost")
                disableGlobalMixLocked(
                    reason = "Session-0 control revoked by OEM Audio HAL",
                    reportUnsupported = false,
                )
                _state.value = _state.value.copy(activeStatus = AudioEffectStatus.CONTROL_NOT_GRANTED)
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
                reason = "Verified Session-0 creation failed: ${exc?.message ?: st.name}",
                reportUnsupported = st == AudioEffectStatus.UNSUPPORTED,
            )
            return st
        }
        val handle = created.getOrThrow()
        val upd = handle.setTargetGainMillibels(gainMb)
        if (upd == AudioEffectStatus.UPDATE_FAILED) {
            handle.release()
            return upd
        }
        val en = handle.setEnabled(gainMb > 0)
        if (gainMb > 0 && en != AudioEffectStatus.ENABLED) {
            handle.release()
            disableGlobalMixLocked(reason = "Session-0 enable failed ($en)", reportUnsupported = false)
            return en
        }
        globalHandle = handle
        return en
    }

    /**
     * Safety rule (Task 9):
     * Immediately releases external handles and disables boost on route change or headset disconnect.
     * Never auto-escalates gain and immediately invalidates any route-bound Session-0 opt-in.
     */
    fun onOutputRouteChanged(newRouteKey: DeviceRouteKey, isHeadsetDisconnect: Boolean) {
        if (shutdown) return
        controlExecutor.execute {
            val reason = if (isHeadsetDisconnect) {
                "Safety release: headset disconnected (route=${newRouteKey.outputRoute}); boost reset to 0 dB"
            } else {
                "Safety release: output route changed to ${newRouteKey.outputRoute}; re-probe required for Session-0"
            }
            HorusLog.log("HorusBoostEngine", reason)
            globalMixEnabled = false
            verifiedGlobalRouteKey = null
            verifiedGlobalDeltaDb = null
            runCatching { globalHandle?.release() }
            globalHandle = null
            registry.releaseAll()
            _state.value = _state.value.copy(
                masterEnabled = false,
                targetGainDb = TargetGainDb(0.0f),
                targetGainMb = TargetGainMillibels(0),
                activeBackend = AudioEffectBackend.NONE,
                activeStatus = AudioEffectStatus.RELEASED,
                activeSessions = emptyList(),
                globalMixEnabled = false,
                globalMixVerifiedDeltaDb = null,
                globalMixReason = reason,
            )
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
            val handles = registry.activeHandles()
            var anyEnabled = false
            var lastStatus = if (enabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
            val nowMs = System.currentTimeMillis()

            if (globalMixEnabled) {
                val s0Mb = HorusBoostPolicy.dbToMillibelsFor(
                    requestedDb = nextDb.db,
                    tier = cur.policyTier,
                    backend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
                )
                if (enabled && s0Mb.millibels > 0) {
                    val gst = ensureGlobalHandleLocked(s0Mb.millibels)
                    if (gst == AudioEffectStatus.ENABLED) anyEnabled = true
                    lastStatus = gst
                } else {
                    runCatching { globalHandle?.setTargetGainMillibels(0) }
                    runCatching { globalHandle?.setEnabled(false) }
                }
            }

            registry.forEachActiveSlot { entry, h ->
                val cappedDb = HorusBoostPolicy.clampGainDbFor(nextDb.db, cur.policyTier, h.backendType)
                val cappedMb = HorusBoostPolicy.dbToMillibelsFor(nextDb.db, cur.policyTier, h.backendType)
                val st = if (enabled && cappedMb.millibels > 0) {
                    val upd = h.setTargetGainMillibels(cappedMb.millibels)
                    if (upd == AudioEffectStatus.UPDATE_FAILED) {
                        upd
                    } else {
                        h.setEnabled(true)
                    }
                } else {
                    h.setTargetGainMillibels(0)
                    h.setEnabled(false)
                }
                if (st == AudioEffectStatus.ENABLED) anyEnabled = true
                lastStatus = st
                entry.copy(
                    status = st,
                    appliedGainDb = if (st == AudioEffectStatus.ENABLED) cappedDb.db else 0.0f,
                    reason = when (st) {
                        AudioEffectStatus.ENABLED -> "Active ${h.backendType.name} (+${"%.1f".format(cappedDb.db)} dB)"
                        AudioEffectStatus.DISABLED -> "Standby ${h.backendType.name} (+0.0 dB)"
                        else -> "Effect update/enable failed ($st)"
                    },
                    updatedAtMs = nowMs,
                )
            }

            val hasTargets = handles.isNotEmpty() || globalMixEnabled
            val effectiveEnabled = if (hasTargets && enabled && nextMb.millibels > 0) anyEnabled else enabled
            _state.value = cur.copy(
                masterEnabled = effectiveEnabled,
                targetGainDb = if (effectiveEnabled) nextDb else TargetGainDb(0.0f),
                targetGainMb = if (effectiveEnabled) nextMb else TargetGainMillibels(0),
                activeStatus = if (!hasTargets) {
                    if (enabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
                } else {
                    lastStatus
                },
                activeSessions = registry.snapshot(),
            )
        }
    }

    fun setPolicyTier(tier: BoostPolicyTier) {
        if (shutdown) return
        controlExecutor.execute {
            val cur = _state.value
            val clampedDb = HorusBoostPolicy.intensityToTargetGainDb(cur.requestedIntensity, tier)
            val clampedMb = HorusBoostPolicy.dbToMillibels(clampedDb.db)
            _state.value = cur.copy(
                policyTier = tier,
                targetGainDb = if (cur.masterEnabled) clampedDb else TargetGainDb(0.0f),
                targetGainMb = if (cur.masterEnabled) clampedMb else TargetGainMillibels(0),
            )
            if (cur.masterEnabled) {
                applyGainToHandlesLocked(clampedDb, clampedMb, tier)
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
            _state.value = cur.copy(
                requestedIntensity = RequestedBoostIntensity(pct),
                targetGainDb = if (cur.masterEnabled) clampedTierDb else TargetGainDb(0.0f),
                targetGainMb = if (cur.masterEnabled) targetMb else TargetGainMillibels(0),
            )
            if (cur.masterEnabled) {
                applyGainToHandlesLocked(clampedTierDb, targetMb, cur.policyTier)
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
                targetGainDb = TargetGainDb(0.0f),
                targetGainMb = TargetGainMillibels(0),
                activeStatus = AudioEffectStatus.RELEASED,
                activeSessions = emptyList(),
                globalMixEnabled = false,
                globalMixVerifiedDeltaDb = null,
            )
        }
    }

    fun setIntensity(percent: Int) {
        if (shutdown) return
        val safeIntensity = RequestedBoostIntensity(percent.coerceIn(0, 100))
        controlExecutor.execute {
            val cur = _state.value
            val targetDb = HorusBoostPolicy.intensityToTargetGainDb(safeIntensity, cur.policyTier)
            val targetMb = HorusBoostPolicy.dbToMillibels(targetDb.db)
            _state.value = cur.copy(
                requestedIntensity = safeIntensity,
                targetGainDb = if (cur.masterEnabled) targetDb else TargetGainDb(0.0f),
                targetGainMb = if (cur.masterEnabled) targetMb else TargetGainMillibels(0),
            )
            if (cur.masterEnabled) {
                applyGainToHandlesLocked(targetDb, targetMb, cur.policyTier)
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
                    _state.value = _state.value.copy(
                        activeStatus = AudioEffectStatus.CONTROL_NOT_GRANTED,
                        activeSessions = registry.snapshot(),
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
                val cappedMb = HorusBoostPolicy.dbToMillibelsFor(rawGainDb, cur.policyTier, handle.backendType)
                val setRes = handle.setTargetGainMillibels(cappedMb.millibels)
                val enRes = handle.setEnabled(cur.masterEnabled && cappedMb.millibels > 0)
                if (cur.masterEnabled && cappedMb.millibels > 0 && enRes != AudioEffectStatus.ENABLED) {
                    handle.release()
                    status = enRes
                    capability = AudioEffectCapability.UNSUPPORTED
                    reason = "Effect enablement failed ($enRes)"
                } else {
                    createdHandle = handle
                    effectiveGainDb = if (cur.masterEnabled && cappedMb.millibels > 0) cappedDb.db else 0.0f
                    status = if (cur.masterEnabled && cappedMb.millibels > 0) AudioEffectStatus.ENABLED else AudioEffectStatus.CREATED
                    capability = AudioEffectCapability.THIRD_PARTY_SESSION_SUPPORTED
                    reason = "Attached ${handle.backendType.name} via ${discoverySource.name} ($setRes)"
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
            _state.value = _state.value.copy(
                activeBackend = createdHandle?.backendType ?: _state.value.activeBackend,
                activeStatus = status,
                activeSessions = registry.snapshot(),
            )
            onResult?.invoke(entry)
        }
    }

    fun onThirdPartySessionClosed(pkgName: String, rawSessionId: Int) {
        if (shutdown) return
        val pkg = AudioPackageIdentity(pkgName.trim())
        val sid = AudioSessionId(rawSessionId)
        if (!pkg.isValid || !sid.isValidNonZero) return

        controlExecutor.execute {
            registry.closeSession(pkg, sid)
            _state.value = _state.value.copy(activeSessions = registry.snapshot())
        }
    }

    private fun applyGainToHandlesLocked(
        targetDb: TargetGainDb,
        targetMb: TargetGainMillibels,
        tier: BoostPolicyTier,
    ) {
        val nowMs = System.currentTimeMillis()
        if (globalMixEnabled) {
            val s0Mb = HorusBoostPolicy.dbToMillibelsFor(
                requestedDb = targetDb.db,
                tier = tier,
                backend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
            )
            val gh = globalHandle
            if (gh != null) {
                gh.setTargetGainMillibels(s0Mb.millibels)
                gh.setEnabled(s0Mb.millibels > 0)
            } else if (s0Mb.millibels > 0) {
                ensureGlobalHandleLocked(s0Mb.millibels)
            }
        }
        var lastFailure: AudioEffectStatus? = null
        registry.forEachActiveSlot { entry, handle ->
            val cappedDb = HorusBoostPolicy.clampGainDbFor(targetDb.db, tier, handle.backendType)
            val cappedMb = HorusBoostPolicy.dbToMillibelsFor(targetDb.db, tier, handle.backendType)
            val setRes = handle.setTargetGainMillibels(cappedMb.millibels)
            val finalStatus = if (setRes == AudioEffectStatus.UPDATE_FAILED) {
                lastFailure = setRes
                setRes
            } else if (cappedMb.millibels > 0) {
                val enRes = handle.setEnabled(true)
                if (enRes != AudioEffectStatus.ENABLED) lastFailure = enRes
                enRes
            } else {
                handle.setEnabled(false)
            }
            entry.copy(
                status = finalStatus,
                appliedGainDb = if (finalStatus == AudioEffectStatus.ENABLED) cappedDb.db else 0.0f,
                reason = when (finalStatus) {
                    AudioEffectStatus.ENABLED -> "Active ${handle.backendType.name} (+${"%.1f".format(cappedDb.db)} dB)"
                    AudioEffectStatus.DISABLED -> "Standby ${handle.backendType.name} (+0.0 dB)"
                    else -> "Gain update failed ($finalStatus)"
                },
                updatedAtMs = nowMs,
            )
        }
        _state.value = _state.value.copy(
            activeStatus = lastFailure ?: if (targetMb.millibels > 0) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED,
            activeSessions = registry.snapshot(),
        )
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
