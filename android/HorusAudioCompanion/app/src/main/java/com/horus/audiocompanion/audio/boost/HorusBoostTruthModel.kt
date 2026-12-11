package com.horus.audiocompanion.audio.boost

/**
 * Authoritative HUABE (HORUS Universal Audio Boost Engine) state machine.
 * Separates requested intent from verified digital/acoustic processing.
 */
enum class HuabeBoostState {
    DISABLED,
    ARMED,
    HORUS_IN_APP_ACTIVE,
    EXTERNAL_SESSION_ACTIVE,
    SYSTEM_ENDPOINT_ACTIVE,
    PARTIAL_SUPPORT,
    SUSPENDED,
    RECOVERING,
    UNSUPPORTED,
    ERROR,
}

/**
 * Granular verification ladder — constructor success or `hasControl()` NEVER skips to VERIFIED.
 */
enum class BoostVerificationStage {
    NONE,
    OBJECT_CREATED,
    CONTROL_ACQUIRED,
    EFFECT_ENABLED,
    TARGET_SESSION_CONFIRMED,
    DIGITAL_OUTPUT_VERIFIED,
    ACOUSTIC_MEASURED,
}

enum class AcousticMeasurementStatus {
    NOT_MEASURED,
    CALIBRATED_COUPLER_MEASURED,
}

/**
 * Single authoritative source of truth for Boost telemetry & state.
 * Strictly separates four independent quantities:
 * 1) requestedGainDb
 * 2) appliedDigitalGainDb (configured DSP gain)
 * 3) limiterGainReductionDb
 * 4) measuredDigitalRmsDeltaDb vs measuredAcousticDeltaDbSpl (never conflated)
 */
data class BoostTruthSnapshot(
    val state: HuabeBoostState = HuabeBoostState.DISABLED,
    val verificationStage: BoostVerificationStage = BoostVerificationStage.NONE,
    val policyTier: BoostPolicyTier = BoostPolicyTier.DEFAULT_SAFE,
    val requestedEnabled: Boolean = false,
    val requestedGainDb: Float = 0.0f,
    val configuredTargetGainMb: Int = 0,
    val appliedDigitalGainDb: Float = 0.0f,
    val limiterGainReductionDb: Float = 0.0f,
    val pcmInputRmsDbfs: Float? = null,
    val pcmOutputRmsDbfs: Float? = null,
    val measuredDigitalRmsDeltaDb: Float? = null,
    val samplePeakDbfs: Float? = null,
    val truePeakDbfs: Float? = null,
    val intersampleOvershootDb: Float? = null,
    val acousticMeasurementStatus: AcousticMeasurementStatus = AcousticMeasurementStatus.NOT_MEASURED,
    val measuredAcousticDeltaDbSpl: Float? = null,
    val activeEngine: String = "NONE",
    val targetSessionId: Int = 0,
    val controlOwned: Boolean = false,
    val effectEnabled: Boolean = false,
    val outputRoute: String = "Phone Speaker",
    val lastTransitionReason: String = "Initialized",
    val lastError: String? = null,
    val lastVerifiedAtMs: Long = 0L,
)

/**
 * Single deterministic measurement point from Test A (HORUS-owned PCM probe).
 */
data class PcmProbePointResult(
    val label: String,
    val signalFreqHz: Double,
    val baselineDbfs: Float,
    val requestedGainDb: Float,
    val inputRmsDbfs: Float,
    val outputRmsDbfs: Float,
    val measuredDigitalDeltaDb: Float,
    val deltaErrorDb: Float,
    val samplePeakDbfs: Float,
    val truePeakDbfs: Float,
    val intersampleOvershootDb: Float,
    val limiterGainReductionDb: Float,
    val clippingDetected: Boolean,
    val processingTimeMs: Double,
    val passed: Boolean,
)

/**
 * Pure JVM-testable sliding-window rate limiter protecting exported AudioEffect session broadcasts
 * against spoofed or high-frequency broadcast storms.
 */
class BroadcastRateLimiter(
    private val maxEventsPerWindow: Int = 12,
    private val windowMs: Long = 10_000L,
) {
    private val timestamps = ArrayDeque<Long>()

    @Synchronized
    fun allow(nowMs: Long = System.currentTimeMillis()): Boolean {
        while (timestamps.isNotEmpty() && nowMs - timestamps.first() > windowMs) {
            timestamps.removeFirst()
        }
        if (timestamps.size >= maxEventsPerWindow) return false
        timestamps.addLast(nowMs)
        return true
    }

    @Synchronized
    fun reset() {
        timestamps.clear()
    }
}
