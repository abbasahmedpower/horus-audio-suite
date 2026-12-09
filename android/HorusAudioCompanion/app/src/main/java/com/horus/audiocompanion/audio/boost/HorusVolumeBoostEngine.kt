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
    @Volatile private var globalMixEnabled: Boolean = enableGlobalMixByDefault
    @Volatile private var shutdown = false

    fun setGlobalMixEnabled(enabled: Boolean) {
        if (shutdown) return
        globalMixEnabled = enabled
        controlExecutor.execute {
            if (!enabled) {
                runCatching { globalHandle?.release() }
                globalHandle = null
            } else if (_state.value.masterEnabled) {
                ensureGlobalHandleLocked(_state.value.targetGainMb.millibels)
            }
        }
    }

    fun reattachGlobalMix() {
        if (shutdown || !globalMixEnabled) return
        controlExecutor.execute {
            runCatching { globalHandle?.release() }
            globalHandle = null
            val cur = _state.value
            if (cur.masterEnabled && cur.targetGainMb.millibels > 0) {
                ensureGlobalHandleLocked(cur.targetGainMb.millibels)
            }
        }
    }

    private fun ensureGlobalHandleLocked(gainMb: Int): AudioEffectStatus {
        val existing = globalHandle
        if (existing != null) {
            existing.setTargetGainMillibels(gainMb)
            return existing.setEnabled(gainMb > 0)
        }
        val created = effectFactory.createForSession(AudioSessionId(0)) { _ ->
            controlExecutor.execute {
                runCatching { globalHandle?.release() }
                globalHandle = null
                _state.value = _state.value.copy(activeStatus = AudioEffectStatus.CONTROL_NOT_GRANTED)
            }
        }
        if (created.isFailure) return AudioEffectStatus.UNSUPPORTED
        val handle = created.getOrThrow()
        handle.setTargetGainMillibels(gainMb)
        val enRes = handle.setEnabled(gainMb > 0)
        if (gainMb > 0 && enRes != AudioEffectStatus.ENABLED) {
            handle.release()
            return enRes
        }
        globalHandle = handle
        return enRes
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
                if (enabled) {
                    val gst = ensureGlobalHandleLocked(nextMb.millibels)
                    if (gst == AudioEffectStatus.ENABLED) anyEnabled = true
                    lastStatus = gst
                } else {
                    runCatching { globalHandle?.setEnabled(false) }
                }
            }

            registry.forEachActiveSlot { entry, h ->
                val st = if (enabled && nextMb.millibels > 0) {
                    val upd = h.setTargetGainMillibels(nextMb.millibels)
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
                    appliedGainDb = if (st == AudioEffectStatus.ENABLED) nextDb.db else 0.0f,
                    reason = when (st) {
                        AudioEffectStatus.ENABLED -> "Active ${h.backendType.name} (+${"%.1f".format(nextDb.db)} dB)"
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
                applyGainToHandlesLocked(clampedDb, clampedMb)
            }
        }
    }

    fun setRequestedGainDb(gainDb: Float) {
        if (shutdown) return
        val safeDb = if (gainDb.isFinite()) gainDb.coerceIn(0.0f, HorusBoostPolicy.HARD_CEILING_DB) else 0.0f
        controlExecutor.execute {
            val cur = _state.value
            val targetDb = TargetGainDb(safeDb)
            val targetMb = HorusBoostPolicy.dbToMillibels(safeDb)
            val pct = ((safeDb / HorusBoostPolicy.HARD_CEILING_DB) * 100.0f).toInt().coerceIn(0, 100)
            _state.value = cur.copy(
                requestedIntensity = RequestedBoostIntensity(pct),
                targetGainDb = if (cur.masterEnabled) targetDb else TargetGainDb(0.0f),
                targetGainMb = if (cur.masterEnabled) targetMb else TargetGainMillibels(0),
            )
            if (cur.masterEnabled) {
                applyGainToHandlesLocked(targetDb, targetMb)
            }
        }
    }

    fun releaseAll() {
        if (shutdown) return
        controlExecutor.execute {
            runCatching { globalHandle?.release() }
            globalHandle = null
            registry.releaseAll()
            _state.value = _state.value.copy(
                masterEnabled = false,
                targetGainDb = TargetGainDb(0.0f),
                targetGainMb = TargetGainMillibels(0),
                activeStatus = AudioEffectStatus.RELEASED,
                activeSessions = emptyList(),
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
                applyGainToHandlesLocked(targetDb, targetMb)
            }
        }
    }

    fun onThirdPartySessionOpened(
        pkgName: String,
        rawSessionId: Int,
        nowMs: Long = System.currentTimeMillis(),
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
                // Idempotent duplicate open: report existing verified entry without re-creating handle
                val existing = registry.snapshot().firstOrNull { it.packageIdentity == pkg && it.sessionId == sid }
                if (existing != null) onResult?.invoke(existing)
                return@execute
            }

            val cur = _state.value
            val gainMb = if (cur.masterEnabled) cur.targetGainMb.millibels else 0
            val gainDb = if (cur.masterEnabled) cur.targetGainDb.db else 0.0f

            var createdHandle: HorusEffectHandle? = null
            var status: AudioEffectStatus
            var capability: AudioEffectCapability
            var reason: String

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
                val setRes = handle.setTargetGainMillibels(gainMb)
                val enRes = handle.setEnabled(cur.masterEnabled && gainMb > 0)
                if (cur.masterEnabled && gainMb > 0 && enRes != AudioEffectStatus.ENABLED) {
                    handle.release()
                    status = enRes
                    capability = AudioEffectCapability.UNSUPPORTED
                    reason = "Effect enablement failed ($enRes)"
                } else {
                    createdHandle = handle
                    status = if (cur.masterEnabled && gainMb > 0) AudioEffectStatus.ENABLED else AudioEffectStatus.CREATED
                    capability = AudioEffectCapability.THIRD_PARTY_SESSION_SUPPORTED
                    reason = "Attached ${handle.backendType.name} ($setRes)"
                }
            }

            val entry = ManagedSessionEntry(
                packageIdentity = pkg,
                sessionId = sid,
                backend = createdHandle?.backendType ?: AudioEffectBackend.NONE,
                status = status,
                capability = capability,
                appliedGainDb = gainDb,
                reason = reason,
                updatedAtMs = nowMs,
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

    private fun applyGainToHandlesLocked(targetDb: TargetGainDb, targetMb: TargetGainMillibels) {
        val nowMs = System.currentTimeMillis()
        if (globalMixEnabled) {
            val gh = globalHandle
            if (gh != null) {
                gh.setTargetGainMillibels(targetMb.millibels)
                gh.setEnabled(targetMb.millibels > 0)
            } else if (targetMb.millibels > 0) {
                ensureGlobalHandleLocked(targetMb.millibels)
            }
        }
        var lastFailure: AudioEffectStatus? = null
        registry.forEachActiveSlot { entry, handle ->
            val setRes = handle.setTargetGainMillibels(targetMb.millibels)
            val finalStatus = if (setRes == AudioEffectStatus.UPDATE_FAILED) {
                lastFailure = setRes
                setRes
            } else if (targetMb.millibels > 0) {
                val enRes = handle.setEnabled(true)
                if (enRes != AudioEffectStatus.ENABLED) lastFailure = enRes
                enRes
            } else {
                handle.setEnabled(false)
            }
            entry.copy(
                status = finalStatus,
                appliedGainDb = if (finalStatus == AudioEffectStatus.ENABLED) targetDb.db else 0.0f,
                reason = when (finalStatus) {
                    AudioEffectStatus.ENABLED -> "Active ${handle.backendType.name} (+${"%.1f".format(targetDb.db)} dB)"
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
            runCatching { globalHandle?.release() }
            globalHandle = null
            registry.releaseAll()
            _state.value = _state.value.copy(
                masterEnabled = false,
                activeStatus = AudioEffectStatus.RELEASED,
                activeSessions = emptyList(),
            )
        }
        controlExecutor.shutdown()
        runCatching { controlExecutor.awaitTermination(50, TimeUnit.MILLISECONDS) }
    }
}
