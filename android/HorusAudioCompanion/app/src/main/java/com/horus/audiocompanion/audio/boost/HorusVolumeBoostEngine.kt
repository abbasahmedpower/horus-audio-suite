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
) {
    private val registry = HorusAudioSessionRegistry()
    private val controlExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HorusBoostControlThread").apply { isDaemon = true }
    }
    private val _state = MutableStateFlow(BoostEngineUiState())
    val state: StateFlow<BoostEngineUiState> = _state.asStateFlow()

    @Volatile private var shutdown = false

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

            handles.forEach { h ->
                val st = if (enabled) {
                    h.setTargetGainMillibels(nextMb.millibels)
                    h.setEnabled(true)
                } else {
                    h.setEnabled(false)
                }
                if (st == AudioEffectStatus.ENABLED) anyEnabled = true
                lastStatus = st
            }

            val effectiveEnabled = if (handles.isNotEmpty() && enabled) anyEnabled else enabled
            _state.value = cur.copy(
                masterEnabled = effectiveEnabled,
                targetGainDb = if (effectiveEnabled) nextDb else TargetGainDb(0.0f),
                targetGainMb = if (effectiveEnabled) nextMb else TargetGainMillibels(0),
                activeStatus = if (handles.isEmpty()) {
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

    fun onThirdPartySessionOpened(pkgName: String, rawSessionId: Int, nowMs: Long = System.currentTimeMillis()) {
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
                // Idempotent duplicate open: update timestamp/gain in place without re-creating handle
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
        registry.activeHandles().forEach { handle ->
            val st = handle.setTargetGainMillibels(targetMb.millibels)
            if (targetMb.millibels > 0) {
                handle.setEnabled(true)
            }
            if (st == AudioEffectStatus.UPDATE_FAILED) {
                _state.value = _state.value.copy(activeStatus = AudioEffectStatus.UPDATE_FAILED)
            }
        }
        registry.snapshot().forEach { entry ->
            registry.updateEntry(entry.packageIdentity, entry.sessionId) {
                it.copy(appliedGainDb = targetDb.db)
            }
        }
        _state.value = _state.value.copy(activeSessions = registry.snapshot())
    }

    fun awaitIdleForTest(timeoutMs: Long = 1000L): Boolean {
        val future = controlExecutor.submit { }
        return runCatching { future.get(timeoutMs, TimeUnit.MILLISECONDS); true }.getOrDefault(false)
    }

    fun shutdown() {
        shutdown = true
        controlExecutor.execute {
            registry.releaseAll()
            _state.value = _state.value.copy(
                masterEnabled = false,
                activeStatus = AudioEffectStatus.RELEASED,
                activeSessions = emptyList(),
            )
        }
        controlExecutor.shutdown()
        runCatching { controlExecutor.awaitTermination(800, TimeUnit.MILLISECONDS) }
    }
}
