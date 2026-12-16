package com.horus.audiocompanion.audio.anc

/**
 * External safety interlock state supplied on the non-real-time control path to [HorusAdaptivePolicyController].
 */
data class AdaptivePolicyInterlocks(
    val audioRouteAvailable: Boolean = true,
    val micPermissionGranted: Boolean = true,
    val analyzerRunning: Boolean = true,
    val clippingDetected: Boolean = false,
    val lowSnrOrCaptureFailed: Boolean = false,
)

enum class AdaptivePolicyStateReason {
    OPT_IN_DISABLED,
    ACTIVE_SCENE_POLICY,
    COOLDOWN_RATE_LIMITED,
    HOLDING_NON_STABLE_SCENE,
    FAILSAFE_CLIPPING,
    FAILSAFE_ROUTE_LOST,
    FAILSAFE_MIC_PERMISSION_REVOKED,
    FAILSAFE_ANALYZER_STOPPED,
    FAILSAFE_INVALID_SNAPSHOT,
}

/**
 * Bounded, opt-in control-path recommendation produced by [HorusAdaptivePolicyController].
 *
 * Invariants:
 * - Never alters Phase 1B locked Transparency defaults (`NS=OFF`, `AEC=OFF`, `48 kHz`).
 * - Never escalates overall gain (`overallGainDeltaDb <= 0.0f`).
 * - All EQ deltas strictly bounded within `[-3.0 dB, +3.0 dB]`.
 * - Masking level strictly bounded within `[0.0, 0.25]` (below `AdaptiveMaskingEngine.MAX_HEARING_SAFE_LEVEL = 0.35`).
 */
data class AdaptivePolicyOutput(
    val active: Boolean = false,
    val reason: AdaptivePolicyStateReason = AdaptivePolicyStateReason.OPT_IN_DISABLED,
    val appliedScene: SpectralScene? = null,
    val lowShelfDeltaDb: Float = 0.0f,
    val midPresenceDeltaDb: Float = 0.0f,
    val highShelfDeltaDb: Float = 0.0f,
    val overallGainDeltaDb: Float = 0.0f,
    val suggestedMaskingLevel: Float = 0.0f,
    val transparencyNsEnabled: Boolean = false,
    val transparencyAecEnabled: Boolean = false,
    val sampleRateHz: Int = 48_000,
    val lastTransitionMonotonicMs: Long? = null,
    val absoluteSplStatus: String = "UNVERIFIED",
) {
    companion object {
        val NEUTRAL = AdaptivePolicyOutput()
    }
}

/**
 * P4 — Bounded Opt-In Adaptive Policy Controller with Hard Safety Interlocks & Cooldown Rate Limiting.
 *
 * Threading & Safety Contract:
 * - Runs strictly on the non-real-time control path (NEVER on the audio callback thread).
 * - Strictly opt-in (`enabled = false` by default); when disabled, always returns [AdaptivePolicyOutput.NEUTRAL].
 * - Translates ONLY [SceneStabilityState.STABLE] decisions from [OffThreadSpectralSceneClassifier].
 * - Enforces deterministic monotonic-clock cooldown between policy transitions.
 * - Immediately falls back to neutral (bypassing cooldown) on clipping, route loss, mic permission
 *   revocation, analyzer teardown, or invalid snapshot, recovering only after interlocks clear
 *   AND a fresh [SceneStabilityState.STABLE] decision arrives.
 */
class HorusAdaptivePolicyController(
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    companion object {
        const val DEFAULT_COOLDOWN_MS = 2_500L
        const val MAX_EQ_DELTA_DB = 3.0f
        const val MAX_OVERALL_GAIN_DELTA_DB = 0.0f // Strictly forbids automatic gain escalation
        const val MAX_SUGGESTED_MASKING_LEVEL = 0.25f
        const val LOCKED_SAMPLE_RATE_HZ = 48_000
    }

    init {
        require(cooldownMs >= 0L) { "cooldownMs must be >= 0" }
    }

    private val lock = Any()
    private var optInEnabled: Boolean = false
    private var currentOutput: AdaptivePolicyOutput = AdaptivePolicyOutput.NEUTRAL
    private var lastTransitionMs: Long? = null
    private var awaitingRecoveryStable: Boolean = false

    fun isOptInEnabled(): Boolean = synchronized(lock) { optInEnabled }

    fun setOptInEnabled(enabled: Boolean) = synchronized(lock) {
        if (optInEnabled == enabled) return
        optInEnabled = enabled
        if (!enabled) {
            currentOutput = AdaptivePolicyOutput.NEUTRAL
            lastTransitionMs = null
            awaitingRecoveryStable = false
        }
    }

    fun currentOutput(): AdaptivePolicyOutput = synchronized(lock) { currentOutput }

    fun reset() = synchronized(lock) {
        optInEnabled = false
        currentOutput = AdaptivePolicyOutput.NEUTRAL
        lastTransitionMs = null
        awaitingRecoveryStable = false
    }

    fun evaluate(
        decision: SpectralSceneDecision,
        interlocks: AdaptivePolicyInterlocks = AdaptivePolicyInterlocks(),
    ): AdaptivePolicyOutput = synchronized(lock) {
        if (!optInEnabled) {
            currentOutput = AdaptivePolicyOutput.NEUTRAL
            return currentOutput
        }

        // 1. Immediate fail-safe interlocks (ALWAYS bypass cooldown -> immediate neutral)
        val failsafeReason = checkFailsafeInterlocks(decision, interlocks)
        if (failsafeReason != null) {
            awaitingRecoveryStable = true
            lastTransitionMs = null
            currentOutput = AdaptivePolicyOutput.NEUTRAL.copy(
                active = false,
                reason = failsafeReason,
            )
            return currentOutput
        }

        // 2. Act ONLY on STABLE P2 scene decisions
        if (decision.stabilityState != SceneStabilityState.STABLE) {
            val held = if (awaitingRecoveryStable || !currentOutput.active) {
                AdaptivePolicyOutput.NEUTRAL.copy(
                    active = false,
                    reason = AdaptivePolicyStateReason.HOLDING_NON_STABLE_SCENE,
                )
            } else {
                currentOutput.copy(reason = AdaptivePolicyStateReason.HOLDING_NON_STABLE_SCENE)
            }
            currentOutput = held
            return held
        }

        val nowMs = monotonicClockMs()
        val candidate = buildBoundedRecommendation(
            scene = decision.scene,
            lowSnrOrCaptureFailed = interlocks.lowSnrOrCaptureFailed,
            transitionTimeMs = nowMs,
        )

        // 3. Recovery from prior interlock or first activation
        if (awaitingRecoveryStable || !currentOutput.active) {
            awaitingRecoveryStable = false
            lastTransitionMs = nowMs
            currentOutput = candidate
            return candidate
        }

        // 4. Same scene (re-clamp if lowSnrOrCaptureFailed changed without resetting cooldown)
        if (currentOutput.appliedScene == decision.scene) {
            val updated = candidate.copy(lastTransitionMonotonicMs = lastTransitionMs)
            currentOutput = updated
            return updated
        }

        // 5. Cooldown rate limit for scene-to-scene transitions
        val prevMs = lastTransitionMs
        if (prevMs != null && (nowMs - prevMs) < cooldownMs) {
            val rateLimited = currentOutput.copy(
                reason = AdaptivePolicyStateReason.COOLDOWN_RATE_LIMITED,
            )
            currentOutput = rateLimited
            return rateLimited
        }

        lastTransitionMs = nowMs
        currentOutput = candidate
        return candidate
    }

    private fun checkFailsafeInterlocks(
        decision: SpectralSceneDecision,
        interlocks: AdaptivePolicyInterlocks,
    ): AdaptivePolicyStateReason? = when {
        !interlocks.micPermissionGranted -> AdaptivePolicyStateReason.FAILSAFE_MIC_PERMISSION_REVOKED
        !interlocks.audioRouteAvailable -> AdaptivePolicyStateReason.FAILSAFE_ROUTE_LOST
        !interlocks.analyzerRunning -> AdaptivePolicyStateReason.FAILSAFE_ANALYZER_STOPPED
        interlocks.clippingDetected || decision.stabilityState == SceneStabilityState.CLIPPED_OR_INVALID ->
            AdaptivePolicyStateReason.FAILSAFE_CLIPPING
        !decision.confidence.isFinite() ||
            !decision.dominantMarginDb.isFinite() ||
            decision.absoluteSplStatus != "UNVERIFIED" ->
            AdaptivePolicyStateReason.FAILSAFE_INVALID_SNAPSHOT
        else -> null
    }

    private fun buildBoundedRecommendation(
        scene: SpectralScene,
        lowSnrOrCaptureFailed: Boolean,
        transitionTimeMs: Long,
    ): AdaptivePolicyOutput {
        // Bounded scene presets: strictly within [-3.0, +3.0] dB EQ, 0.0 dB overall gain delta,
        // and <= 0.25 masking floor. If lowSnrOrCaptureFailed is true, forbid ANY positive EQ boost too!
        val raw = when (scene) {
            SpectralScene.QUIET_OR_IDLE -> Triple(0.0f, 0.0f, 0.0f) to 0.0f
            SpectralScene.LOW_BAND_RUMBLE -> Triple(-2.5f, 1.0f, 0.0f) to 0.12f
            SpectralScene.MID_SPEECH_BAND -> Triple(-1.0f, 2.0f, 0.0f) to 0.0f
            SpectralScene.HIGH_BAND_HISS -> Triple(0.0f, 0.5f, -2.0f) to 0.08f
            SpectralScene.ULTRA_HIGH_HISS -> Triple(0.0f, 0.0f, -2.5f) to 0.06f
            SpectralScene.BROADBAND_BALANCED -> Triple(-0.5f, 0.5f, -0.5f) to 0.10f
        }
        val (eq, rawMask) = raw
        val maxPosEq = if (lowSnrOrCaptureFailed) 0.0f else MAX_EQ_DELTA_DB
        val lowEq = eq.first.coerceIn(-MAX_EQ_DELTA_DB, maxPosEq)
        val midEq = eq.second.coerceIn(-MAX_EQ_DELTA_DB, maxPosEq)
        val highEq = eq.third.coerceIn(-MAX_EQ_DELTA_DB, maxPosEq)
        val mask = if (lowSnrOrCaptureFailed) 0.0f else rawMask.coerceIn(0.0f, MAX_SUGGESTED_MASKING_LEVEL)

        return AdaptivePolicyOutput(
            active = true,
            reason = AdaptivePolicyStateReason.ACTIVE_SCENE_POLICY,
            appliedScene = scene,
            lowShelfDeltaDb = lowEq,
            midPresenceDeltaDb = midEq,
            highShelfDeltaDb = highEq,
            overallGainDeltaDb = 0.0f.coerceAtMost(MAX_OVERALL_GAIN_DELTA_DB),
            suggestedMaskingLevel = mask,
            transparencyNsEnabled = false,
            transparencyAecEnabled = false,
            sampleRateHz = LOCKED_SAMPLE_RATE_HZ,
            lastTransitionMonotonicMs = transitionTimeMs,
            absoluteSplStatus = "UNVERIFIED",
        )
    }
}
