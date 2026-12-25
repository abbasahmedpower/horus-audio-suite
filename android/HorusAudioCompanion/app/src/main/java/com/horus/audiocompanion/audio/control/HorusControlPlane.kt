package com.horus.audiocompanion.audio.control

import com.horus.audiocompanion.ai.HorusAudioEnhancementMode
import com.horus.audiocompanion.audio.dsp.HorusBassMode
import com.horus.audiocompanion.audio.dsp.HorusHapticIntensity
import com.horus.audiocompanion.audio.dsp.HorusMasteringEngineMode
import com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile
import com.horus.audiocompanion.audio.inspector.OutputDeviceClass
import com.horus.audiocompanion.bluetooth.HorusBluetoothCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * HORUS OMNI — Unified Typed Audio Control Plane.
 * Separates UserIntent, ObservedEnvironment, EffectiveProcessing, and AppliedRuntime
 * with monotonic revisions and route-generation protection so background route polls
 * or stale callbacks can never overwrite user selections.
 */
sealed class HorusControlIntent(
    val controlId: String,
    val requestId: Long,
    val origin: String,
    val timestampMs: Long,
) {
    class SetBoostEnabled(val enabled: Boolean, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("boost_master_toggle", requestId, origin, ts)

    class SetBoostIndex(val boostIndex: Int, val extremeOptIn: Boolean, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("boost_index_slider", requestId, origin, ts)

    class SelectProcessingProfile(val engineMode: HorusMasteringEngineMode, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("engine_mode_${engineMode.name}", requestId, origin, ts)

    class SelectAudioRouteProfile(val routeProfile: HorusMasteringRouteProfile, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("route_profile_${routeProfile.name}", requestId, origin, ts)

    class SelectExposureProfile(val outputClass: OutputDeviceClass, val explicitConfirmed: Boolean, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("exposure_${outputClass.name}", requestId, origin, ts)

    class SelectEnhancementMode(val mode: HorusAudioEnhancementMode, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("ai_mode_${mode.name}", requestId, origin, ts)

    class SelectCodecPreference(val codec: HorusBluetoothCodec, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("codec_${codec.name}", requestId, origin, ts)

    class SetBassBoost(val strength: Int, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("bass_boost_strength", requestId, origin, ts)

    class SelectBassMode(val bassMode: HorusBassMode, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("bass_mode_${bassMode.name}", requestId, origin, ts)

    class ResetBass(requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("bass_reset", requestId, origin, ts)

    class SetPreamp(val preampDb: Float, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("preamp_slider", requestId, origin, ts)

    class ResetPreamp(requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("preamp_reset", requestId, origin, ts)

    class SetBassHapticIntensity(val intensity: HorusHapticIntensity, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("haptic_${intensity.name}", requestId, origin, ts)

    class SetEqBand(val bandIndex: Int, val gainDb: Float, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("eq_band_$bandIndex", requestId, origin, ts)

    class SelectEqPreset(val presetName: String, requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("eq_preset_$presetName", requestId, origin, ts)

    class ResetEqFlat(requestId: Long, origin: String = "UI", ts: Long = System.currentTimeMillis()) :
        HorusControlIntent("eq_reset_flat", requestId, origin, ts)
}

enum class HorusControlTransitionState {
    IDLE,
    RECEIVED,
    VALIDATING,
    POLICY_RESOLVING,
    BACKEND_PREPARING,
    APPLYING,
    VERIFYING,
    COMMITTED,
    PARTIALLY_APPLIED,
    REJECTED,
    FAILED,
    ROLLING_BACK,
}

enum class HorusControlAckOutcome {
    APPLIED,
    APPLIED_WITH_FALLBACK,
    PERSISTED_PENDING_CAPABILITY,
    UNSUPPORTED,
    REJECTED_BY_POLICY,
    FAILED_WITH_ROLLBACK,
}

data class HorusControlAck(
    val requestId: Long,
    val revision: Long,
    val routeGeneration: Long,
    val controlId: String,
    val transitionState: HorusControlTransitionState,
    val outcome: HorusControlAckOutcome,
    val detail: String,
)

data class UserIntentState(
    val processingProfile: HorusMasteringEngineMode = HorusMasteringEngineMode.GENESIS_DP,
    val masterBoostEnabled: Boolean = false,
    val boostIndex: Int = 500,
    val extremeOptIn: Boolean = false,
    val routeProfile: HorusMasteringRouteProfile = HorusMasteringRouteProfile.EARBUDS_HEADPHONES,
    val exposureProfile: OutputDeviceClass = OutputDeviceClass.PERSONAL,
    val enhancementMode: HorusAudioEnhancementMode = HorusAudioEnhancementMode.STANDARD_DSP,
    val codecPreference: HorusBluetoothCodec = HorusBluetoothCodec.UNKNOWN,
    val bassBoostStrength: Int = 0,
    val bassMode: HorusBassMode = HorusBassMode.DEEP_SUB,
    val preampDb: Float = 0.0f,
    val hapticIntensity: HorusHapticIntensity = HorusHapticIntensity.OFF,
    val eqPresetName: String = "BALANCED",
    val eqBandsDb: List<Float> = List(10) { 0.0f },
)

data class ObservedEnvironmentState(
    val routeGeneration: Long = 1L,
    val activeRouteLabel: String = "Phone Speaker",
    val activeBluetoothCodec: HorusBluetoothCodec = HorusBluetoothCodec.UNKNOWN,
    val horusOwnsPcmPath: Boolean = false,
    val platformDpAvailable: Boolean = true,
    val vibratePermissionDeclared: Boolean = false,
)

data class EffectiveProcessingState(
    val effectiveProcessingEnabled: Boolean = false,
    val resolvedProfile: HorusMasteringEngineMode = HorusMasteringEngineMode.GENESIS_DP,
    val resolvedBackendLabel: String = "GENESIS_DP_5STAGE",
    val codecStatusLabel: String = "AUTO_OS_NEGOTIATED",
    val hapticStatusLabel: String = "OFF",
    val policyNote: String = "",
)

data class AppliedRuntimeState(
    val appliedRevision: Long = 0L,
    val appliedRouteGeneration: Long = 1L,
    val backendActive: Boolean = false,
    val readBackCumulativeDb: Float? = null,
    val hasControl: Boolean = false,
    val lastAck: HorusControlAck? = null,
)

data class HorusControlPlaneSnapshot(
    val revision: Long = 0L,
    val userIntent: UserIntentState = UserIntentState(),
    val observed: ObservedEnvironmentState = ObservedEnvironmentState(),
    val effective: EffectiveProcessingState = EffectiveProcessingState(),
    val applied: AppliedRuntimeState = AppliedRuntimeState(),
)

/**
 * Authoritative single-owner Control Plane Coordinator.
 * - Assigns monotonic revisions & deduplicates repeated requestIds.
 * - Resolves the PID 4709 contradiction: explicit user boost/profile/bass intent cleanly enables processing
 *   instead of leaving `enabled=false` while `boostIndex=1000`.
 * - Rejects stale route-generation callbacks so background route polling never overwrites user intent.
 */
class HorusControlCoordinator {
    private val lock = Any()
    private val revisionCounter = AtomicLong(0L)
    private val requestIdGenerator = AtomicLong(1L)
    private var lastProcessedRequestId: Long = -1L

    private val _snapshot = MutableStateFlow(HorusControlPlaneSnapshot())
    val snapshot: StateFlow<HorusControlPlaneSnapshot> = _snapshot.asStateFlow()

    fun nextRequestId(): Long = requestIdGenerator.getAndIncrement()

    fun updateObservedEnvironment(
        routeLabel: String? = null,
        activeCodec: HorusBluetoothCodec? = null,
        horusOwnsPcmPath: Boolean? = null,
        platformDpAvailable: Boolean? = null,
        vibratePermissionDeclared: Boolean? = null,
        advanceRouteGeneration: Boolean = false,
    ): HorusControlPlaneSnapshot = synchronized(lock) {
        val cur = _snapshot.value
        val nextGen = if (advanceRouteGeneration) cur.observed.routeGeneration + 1L else cur.observed.routeGeneration
        val nextObs = cur.observed.copy(
            routeGeneration = nextGen,
            activeRouteLabel = routeLabel ?: cur.observed.activeRouteLabel,
            activeBluetoothCodec = activeCodec ?: cur.observed.activeBluetoothCodec,
            horusOwnsPcmPath = horusOwnsPcmPath ?: cur.observed.horusOwnsPcmPath,
            platformDpAvailable = platformDpAvailable ?: cur.observed.platformDpAvailable,
            vibratePermissionDeclared = vibratePermissionDeclared ?: cur.observed.vibratePermissionDeclared,
        )
        // Route/environment updates NEVER overwrite userIntent!
        val nextEff = resolveEffective(cur.userIntent, nextObs)
        val updated = cur.copy(observed = nextObs, effective = nextEff)
        _snapshot.value = updated
        updated
    }

    fun dispatch(
        intent: HorusControlIntent,
        applyBackend: (UserIntentState, EffectiveProcessingState, Long) -> Pair<Boolean, String> = { _, _, _ -> true to "APPLIED" },
    ): HorusControlAck = synchronized(lock) {
        val cur = _snapshot.value
        if (intent.requestId == lastProcessedRequestId && cur.applied.lastAck != null) {
            return cur.applied.lastAck
        }
        lastProcessedRequestId = intent.requestId
        val rev = revisionCounter.incrementAndGet()
        val routeGen = cur.observed.routeGeneration

        val nextIntent = reduceIntent(cur.userIntent, intent)
        val nextEffective = resolveEffective(nextIntent, cur.observed)

        val (backendOk, backendDetail) = runCatching {
            applyBackend(nextIntent, nextEffective, rev)
        }.getOrElse { err ->
            false to "Backend exception: ${err.javaClass.simpleName}: ${err.message}"
        }

        val outcome: HorusControlAckOutcome
        val transState: HorusControlTransitionState
        if (!backendOk) {
            outcome = HorusControlAckOutcome.FAILED_WITH_ROLLBACK
            transState = HorusControlTransitionState.ROLLING_BACK
            val ack = HorusControlAck(rev, rev, routeGen, intent.controlId, transState, outcome, backendDetail)
            // Preserve userIntent visibility while keeping previous applied backend state intact
            _snapshot.value = cur.copy(
                revision = rev,
                userIntent = nextIntent,
                applied = cur.applied.copy(lastAck = ack),
            )
            logTransition("STATE_FAILED", intent, ack, nextEffective.resolvedBackendLabel)
            return ack
        }

        val isUnsupportedHaptic = intent is HorusControlIntent.SetBassHapticIntensity &&
            intent.intensity != HorusHapticIntensity.OFF &&
            !cur.observed.vibratePermissionDeclared
        val isUnavailableCodec = intent is HorusControlIntent.SelectCodecPreference &&
            intent.codec != HorusBluetoothCodec.UNKNOWN &&
            intent.codec != cur.observed.activeBluetoothCodec

        outcome = when {
            isUnsupportedHaptic -> HorusControlAckOutcome.UNSUPPORTED
            isUnavailableCodec -> HorusControlAckOutcome.PERSISTED_PENDING_CAPABILITY
            else -> HorusControlAckOutcome.APPLIED
        }
        transState = if (outcome == HorusControlAckOutcome.APPLIED) {
            HorusControlTransitionState.COMMITTED
        } else {
            HorusControlTransitionState.PARTIALLY_APPLIED
        }
        val ack = HorusControlAck(
            requestId = intent.requestId,
            revision = rev,
            routeGeneration = routeGen,
            controlId = intent.controlId,
            transitionState = transState,
            outcome = outcome,
            detail = backendDetail,
        )
        _snapshot.value = cur.copy(
            revision = rev,
            userIntent = nextIntent,
            effective = nextEffective,
            applied = cur.applied.copy(
                appliedRevision = rev,
                appliedRouteGeneration = routeGen,
                backendActive = nextEffective.effectiveProcessingEnabled,
                lastAck = ack,
            ),
        )
        logTransition("STATE_COMMITTED", intent, ack, nextEffective.resolvedBackendLabel)
        ack
    }

    /**
     * Stale-callback guard: ignores readback updates from obsolete revisions or route generations.
     */
    fun recordBackendReadback(
        revision: Long,
        routeGeneration: Long,
        readBackCumulativeDb: Float?,
        hasControl: Boolean,
        backendActive: Boolean,
    ): Boolean = synchronized(lock) {
        val cur = _snapshot.value
        if (routeGeneration < cur.observed.routeGeneration || revision < cur.applied.appliedRevision) {
            return false
        }
        _snapshot.value = cur.copy(
            applied = cur.applied.copy(
                appliedRevision = revision,
                appliedRouteGeneration = routeGeneration,
                readBackCumulativeDb = readBackCumulativeDb,
                hasControl = hasControl,
                backendActive = backendActive,
            ),
        )
        true
    }

    private fun reduceIntent(cur: UserIntentState, intent: HorusControlIntent): UserIntentState = when (intent) {
        is HorusControlIntent.SetBoostEnabled -> cur.copy(masterBoostEnabled = intent.enabled)
        is HorusControlIntent.SetBoostIndex -> {
            val idx = intent.boostIndex.coerceIn(0, 1000)
            // Moving boost slider > 0 coherently activates boost (fixes PID 4709 enabled=false @ boostIndex=1000!)
            cur.copy(
                boostIndex = idx,
                extremeOptIn = intent.extremeOptIn,
                masterBoostEnabled = idx > 0,
            )
        }
        is HorusControlIntent.SelectProcessingProfile -> cur.copy(
            processingProfile = intent.engineMode,
            masterBoostEnabled = cur.masterBoostEnabled || cur.boostIndex > 0,
        )
        is HorusControlIntent.SelectAudioRouteProfile -> cur.copy(
            routeProfile = intent.routeProfile,
            masterBoostEnabled = cur.masterBoostEnabled || intent.routeProfile == HorusMasteringRouteProfile.SUBWOOFER_PA_DJ,
        )
        is HorusControlIntent.SelectExposureProfile -> cur.copy(
            exposureProfile = intent.outputClass,
        )
        is HorusControlIntent.SelectEnhancementMode -> cur.copy(
            enhancementMode = intent.mode,
        )
        is HorusControlIntent.SelectCodecPreference -> cur.copy(
            codecPreference = intent.codec,
        )
        is HorusControlIntent.SetBassBoost -> {
            val str = intent.strength.coerceIn(0, 1000)
            cur.copy(
                bassBoostStrength = str,
                masterBoostEnabled = cur.masterBoostEnabled || str > 0,
            )
        }
        is HorusControlIntent.SelectBassMode -> cur.copy(
            bassMode = intent.bassMode,
            bassBoostStrength = if (cur.bassBoostStrength <= 0) 500 else cur.bassBoostStrength,
            masterBoostEnabled = true,
        )
        is HorusControlIntent.ResetBass -> cur.copy(
            bassBoostStrength = 0,
            bassMode = HorusBassMode.DEEP_SUB,
        )
        is HorusControlIntent.SetPreamp -> cur.copy(
            preampDb = intent.preampDb.coerceIn(-15.0f, 15.0f),
        )
        is HorusControlIntent.ResetPreamp -> cur.copy(preampDb = 0.0f)
        is HorusControlIntent.SetBassHapticIntensity -> cur.copy(hapticIntensity = intent.intensity)
        is HorusControlIntent.SetEqBand -> {
            val nextBands = cur.eqBandsDb.toMutableList()
            if (intent.bandIndex in nextBands.indices) {
                nextBands[intent.bandIndex] = intent.gainDb.coerceIn(-12.0f, 12.0f)
            }
            cur.copy(eqPresetName = "CUSTOM", eqBandsDb = nextBands)
        }
        is HorusControlIntent.SelectEqPreset -> cur.copy(eqPresetName = intent.presetName)
        is HorusControlIntent.ResetEqFlat -> cur.copy(eqPresetName = "FLAT", eqBandsDb = List(10) { 0.0f })
    }

    private fun resolveEffective(
        intent: UserIntentState,
        obs: ObservedEnvironmentState,
    ): EffectiveProcessingState {
        val wantProcessing = intent.masterBoostEnabled ||
            intent.bassBoostStrength > 0 ||
            kotlin.math.abs(intent.preampDb) > 0.05f
        val backend = when {
            obs.horusOwnsPcmPath -> "HORUS_PCM_DSP"
            intent.processingProfile == HorusMasteringEngineMode.GENESIS_DP && obs.platformDpAvailable -> "PLATFORM_DYNAMICS_PROCESSING"
            intent.processingProfile == HorusMasteringEngineMode.DIRECT_LE -> "PLATFORM_LOUDNESS_ENHANCER"
            intent.processingProfile == HorusMasteringEngineMode.CLEAN_STUDIO -> "CLEAN_STUDIO_SINGLE_EFFECT"
            else -> "PLATFORM_LOUDNESS_ENHANCER"
        }
        val codecStatus = when {
            intent.codecPreference == HorusBluetoothCodec.UNKNOWN -> "AUTO_OS_NEGOTIATED"
            intent.codecPreference == obs.activeBluetoothCodec -> "MATCHES_ACTIVE"
            else -> "UNAVAILABLE_ON_CURRENT_LINK"
        }
        val hapticStatus = when {
            intent.hapticIntensity == HorusHapticIntensity.OFF -> "OFF"
            !obs.vibratePermissionDeclared -> "UNAVAILABLE_PERMISSION_NOT_DECLARED"
            else -> "ACTIVE_${intent.hapticIntensity.name}"
        }
        return EffectiveProcessingState(
            effectiveProcessingEnabled = wantProcessing,
            resolvedProfile = intent.processingProfile,
            resolvedBackendLabel = backend,
            codecStatusLabel = codecStatus,
            hapticStatusLabel = hapticStatus,
            policyNote = "rev=${revisionCounter.get()} routeGen=${obs.routeGeneration} backend=$backend",
        )
    }

    private fun logTransition(
        event: String,
        intent: HorusControlIntent,
        ack: HorusControlAck,
        backend: String,
    ) {
        runCatching {
            android.util.Log.i(
                "HorusControlPlane",
                "$event reqId=${ack.requestId} rev=${ack.revision} routeGen=${ack.routeGeneration} " +
                    "ctrl=${intent.controlId} origin=${intent.origin} backend=$backend " +
                    "state=${ack.transitionState.name} outcome=${ack.outcome.name} detail=${ack.detail}",
            )
        }
    }
}
