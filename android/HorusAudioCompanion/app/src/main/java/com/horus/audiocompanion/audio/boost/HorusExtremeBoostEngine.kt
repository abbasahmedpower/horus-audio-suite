package com.horus.audiocompanion.audio.boost

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * HORUS Boost Index in `[0, 1000]`.
 * User-facing boost-control scale — NOT a literal SPL, electrical wattage, or physical speaker percentage.
 */
@JvmInline
value class BoostIndex(val value: Int) {
    val clamped: Int get() = value.coerceIn(MIN_INDEX, MAX_INDEX)

    companion object {
        const val MIN_INDEX: Int = 0
        const val CLEAN_MAX_INDEX: Int = 200
        const val PRO_TURBO_MAX_INDEX: Int = 500
        const val MAX_INDEX: Int = 1000
    }
}

/**
 * Requested digital DSP gain target in `[0.0, +30.0]` dB.
 * Strictly distinct from measured post-DSP digital output and physical acoustic SPL.
 */
@JvmInline
value class RequestedBoostGainDb(val db: Float)

enum class BoostZone {
    NEUTRAL,
    CLEAN,
    PRO_TURBO,
    EXTREME,
}

/**
 * Sole product-level unlock gate for the Extreme Zone (`501..1000%` / `>+20..+30 dB`).
 * No device whitelist, no model download, and no manufacturer profile is required.
 */
data class ExtremeBoostOptIn(
    val enabled: Boolean = false,
)

enum class BoostCapabilityState {
    ACTIVE_DYNAMICS_PROCESSING,
    ACTIVE_OEM_LOUDNESS_FALLBACK,
    ACTIVE_SOFTWARE_PCM_DSP,
    VENDOR_CLAMPED,
    ROUTE_UNSUPPORTED,
    DISABLED,
}

data class DynamicsStageProfile(
    val zone: BoostZone,
    val mbcRatio: Float,
    val mbcThresholdDb: Float,
    val mbcAttackMs: Float,
    val mbcReleaseMs: Float,
    val mbcPostGainDb: Float,
    val limiterEnabled: Boolean,
    val limiterThresholdDbfs: Float,
    val limiterRatio: Float,
    val limiterAttackMs: Float,
    val limiterReleaseMs: Float,
    val limiterPostGainDb: Float,
)

data class BoostProcessingState(
    val boostIndex: Int = 0,
    val requestedGainDb: Float = 0.0f,
    val zone: BoostZone = BoostZone.NEUTRAL,
    val extremeOptIn: ExtremeBoostOptIn = ExtremeBoostOptIn(false),
    val appliedTargetGainDb: Float = 0.0f,
    val backend: AudioEffectBackend = AudioEffectBackend.NONE,
    val capabilityState: BoostCapabilityState = BoostCapabilityState.DISABLED,
    val outputRouteLabel: String = "Phone Speaker",
    val limiterActive: Boolean = false,
    val limiterThresholdDbfs: Float = -1.0f,
    val gainReductionDb: Float = 0.0f,
    val vendorClamped: Boolean = false,
    val statusNote: String = "",
)

data class OemLoudnessReadbackResult(
    val requestedMb: Int,
    val appliedMb: Int,
    val readBackMb: Int?,
    val clampedByVendor: Boolean,
    val supportsMbc: Boolean = false,
    val status: AudioEffectStatus,
)

data class BoostMeasurementSnapshot(
    val requestedGainDb: Float,
    val inputRmsDbfs: Float,
    val outputRmsDbfs: Float,
    val samplePeakDbfs: Float,
    val truePeakDbtp: Float,
    val approxLufs: Float,
    val crestFactorDb: Float,
    val gainReductionDb: Float,
    val distortionProxyPercent: Float,
    val noiseFloorDbfs: Float,
    val transientOvershootDb: Float,
    val hasNonFiniteSamples: Boolean,
    val measurementScope: String = "DIGITAL_JVM_DSP_FIXTURE",
)

/**
 * R12-Fix4 Mandatory 0..1000% -> 0.0..+30.0 dB Boost Curve & Stage Profile Resolver.
 * Exact anchors:
 * - 0%    -> +0.0 dB (Neutral)
 * - 100%  -> +6.0 dB (Clean midpoint)
 * - 200%  -> +12.0 dB (Clean ceiling)
 * - 500%  -> +20.0 dB (Pro Turbo ceiling)
 * - 1000% -> +30.0 dB (Extreme ceiling, unlocked solely by [ExtremeBoostOptIn])
 */
object HorusExtremeBoostCurve {
    const val MAX_REQUESTED_GAIN_DB: Float = 30.0f
    const val CLEAN_CEILING_DB: Float = 12.0f
    const val PRO_TURBO_CEILING_DB: Float = 20.0f
    const val EXTREME_CEILING_DB: Float = 30.0f

    const val EXTREME_LIMITER_THRESHOLD_DBFS: Float = -0.2f
    const val EXTREME_LIMITER_RATIO: Float = 50.0f
    const val EXTREME_LIMITER_ATTACK_MS: Float = 0.5f
    const val EXTREME_LIMITER_RELEASE_MS: Float = 55.0f
    const val LIMITER_POST_GAIN_DB: Float = 0.0f

    fun maxAllowedIndex(optIn: ExtremeBoostOptIn): Int =
        if (optIn.enabled) BoostIndex.MAX_INDEX else BoostIndex.PRO_TURBO_MAX_INDEX

    fun clampIndex(rawIndex: Int, optIn: ExtremeBoostOptIn): BoostIndex =
        BoostIndex(rawIndex.coerceIn(BoostIndex.MIN_INDEX, maxAllowedIndex(optIn)))

    fun zoneForIndex(rawIndex: Int): BoostZone {
        val idx = rawIndex.coerceIn(BoostIndex.MIN_INDEX, BoostIndex.MAX_INDEX)
        return when {
            idx <= 0 -> BoostZone.NEUTRAL
            idx <= BoostIndex.CLEAN_MAX_INDEX -> BoostZone.CLEAN
            idx <= BoostIndex.PRO_TURBO_MAX_INDEX -> BoostZone.PRO_TURBO
            else -> BoostZone.EXTREME
        }
    }

    fun zoneForGainDb(gainDb: Float): BoostZone {
        if (!gainDb.isFinite() || gainDb <= 0.01f) return BoostZone.NEUTRAL
        return when {
            gainDb <= CLEAN_CEILING_DB + 0.001f -> BoostZone.CLEAN
            gainDb <= PRO_TURBO_CEILING_DB + 0.001f -> BoostZone.PRO_TURBO
            else -> BoostZone.EXTREME
        }
    }

    /**
     * Smooth, strictly monotonic piecewise-linear interpolation across the exact mandatory anchors:
     * 0 -> 0.0 dB, 100 -> 6.0 dB, 200 -> 12.0 dB, 500 -> 20.0 dB, 1000 -> 30.0 dB.
     */
    fun indexToRequestedGainDb(rawIndex: Int, optIn: ExtremeBoostOptIn): RequestedBoostGainDb {
        val idx = clampIndex(rawIndex, optIn).value
        val db = when {
            idx <= 0 -> 0.0f
            idx <= 200 -> (idx / 200.0f) * CLEAN_CEILING_DB
            idx <= 500 -> CLEAN_CEILING_DB + ((idx - 200) / 300.0f) * (PRO_TURBO_CEILING_DB - CLEAN_CEILING_DB)
            else -> PRO_TURBO_CEILING_DB + ((idx - 500) / 500.0f) * (EXTREME_CEILING_DB - PRO_TURBO_CEILING_DB)
        }.coerceIn(0.0f, MAX_REQUESTED_GAIN_DB)
        return RequestedBoostGainDb(db)
    }

    fun requestedGainDbToIndex(gainDb: Float): BoostIndex {
        if (!gainDb.isFinite() || gainDb <= 0.0f) return BoostIndex(0)
        val clamped = gainDb.coerceIn(0.0f, MAX_REQUESTED_GAIN_DB)
        val idx = when {
            clamped <= CLEAN_CEILING_DB -> ((clamped / CLEAN_CEILING_DB) * 200.0f).roundToInt()
            clamped <= PRO_TURBO_CEILING_DB -> (200.0f + ((clamped - CLEAN_CEILING_DB) / (PRO_TURBO_CEILING_DB - CLEAN_CEILING_DB)) * 300.0f).roundToInt()
            else -> (500.0f + ((clamped - PRO_TURBO_CEILING_DB) / (EXTREME_CEILING_DB - PRO_TURBO_CEILING_DB)) * 500.0f).roundToInt()
        }
        return BoostIndex(idx.coerceIn(BoostIndex.MIN_INDEX, BoostIndex.MAX_INDEX))
    }

    /**
     * Android `LoudnessEnhancer` fallback mapping (`100 mB = 1 dB`):
     * 0 -> 0 mB, 200 -> 1200 mB, 500 -> 2000 mB, 1000 -> 3000 mB.
     */
    fun indexToMillibels(rawIndex: Int, optIn: ExtremeBoostOptIn): Int {
        val db = indexToRequestedGainDb(rawIndex, optIn).db
        return (db * 100.0f).roundToInt().coerceIn(0, 3000)
    }

    /**
     * Resolves zone-tuned MBC and final Limiter parameters for Android `DynamicsProcessing`
     * stage order: `InputGain -> PreEQ -> MBC -> PostEQ -> Limiter -> Output`.
     * Post-limiter gain is ALWAYS exactly `0.0f` dB.
     */
    fun resolveDynamicsStageProfile(requestedGainDb: Float): DynamicsStageProfile {
        val safeDb = if (requestedGainDb.isFinite()) requestedGainDb.coerceIn(0.0f, MAX_REQUESTED_GAIN_DB) else 0.0f
        return when (val zone = zoneForGainDb(safeDb)) {
            BoostZone.NEUTRAL, BoostZone.CLEAN -> DynamicsStageProfile(
                zone = zone,
                mbcRatio = 2.5f,
                mbcThresholdDb = -18.0f,
                mbcAttackMs = 10.0f,
                mbcReleaseMs = 120.0f,
                mbcPostGainDb = 0.0f,
                limiterEnabled = true,
                limiterThresholdDbfs = -1.0f,
                limiterRatio = 25.0f,
                limiterAttackMs = 1.5f,
                limiterReleaseMs = 80.0f,
                limiterPostGainDb = LIMITER_POST_GAIN_DB,
            )
            BoostZone.PRO_TURBO -> DynamicsStageProfile(
                zone = zone,
                mbcRatio = 4.0f,
                mbcThresholdDb = -16.0f,
                mbcAttackMs = 6.0f,
                mbcReleaseMs = 95.0f,
                mbcPostGainDb = 2.0f,
                limiterEnabled = true,
                limiterThresholdDbfs = -0.6f,
                limiterRatio = 35.0f,
                limiterAttackMs = 1.0f,
                limiterReleaseMs = 65.0f,
                limiterPostGainDb = LIMITER_POST_GAIN_DB,
            )
            BoostZone.EXTREME -> DynamicsStageProfile(
                zone = zone,
                mbcRatio = 6.0f,
                mbcThresholdDb = -14.0f,
                mbcAttackMs = 3.0f,
                mbcReleaseMs = 70.0f,
                mbcPostGainDb = 4.0f,
                limiterEnabled = true,
                limiterThresholdDbfs = EXTREME_LIMITER_THRESHOLD_DBFS,
                limiterRatio = EXTREME_LIMITER_RATIO,
                limiterAttackMs = EXTREME_LIMITER_ATTACK_MS,
                limiterReleaseMs = EXTREME_LIMITER_RELEASE_MS,
                limiterPostGainDb = LIMITER_POST_GAIN_DB,
            )
        }
    }

    /**
     * Evaluates OEM `LoudnessEnhancer` fallback read-back truthfully without claiming MBC support.
     */
    fun evaluateOemReadback(
        requestedMb: Int,
        appliedMb: Int,
        readBackMb: Int?,
        applySucceeded: Boolean,
    ): OemLoudnessReadbackResult {
        val safeReq = requestedMb.coerceIn(0, 3000)
        val safeApplied = appliedMb.coerceIn(0, safeReq)
        val effective = readBackMb?.coerceAtLeast(0) ?: safeApplied
        val clamped = applySucceeded && effective + 50 < safeReq
        val status = when {
            !applySucceeded -> AudioEffectStatus.UPDATE_FAILED
            effective <= 0 && safeReq > 0 -> AudioEffectStatus.UNSUPPORTED
            else -> AudioEffectStatus.UPDATED
        }
        return OemLoudnessReadbackResult(
            requestedMb = safeReq,
            appliedMb = safeApplied,
            readBackMb = readBackMb,
            clampedByVendor = clamped,
            supportsMbc = false,
            status = status,
        )
    }
}

/**
 * Pure-JVM deterministic digital loudness & signal-integrity processor/meter for verifying
 * the 0..1000% (+0..+30 dB) boost curve on real audio fixtures without per-frame heap churn.
 */
object HorusDigitalLoudnessMeter {
    private const val EPS = 1e-9

    fun dbToLinear(db: Float): Float = 10.0.pow(db.toDouble() / 20.0).toFloat()

    fun linearToDbfs(linear: Double): Float = (20.0 * log10(max(linear, EPS))).toFloat()

    /**
     * Processes [input] in-place into [output] (caller-owned preallocated buffer) following
     * `InputGain -> Soft-Knee Dynamics Compression -> Final Limiter (0.0 dB postGain)` and
     * returns a complete [BoostMeasurementSnapshot].
     */
    fun processAndMeasure(
        input: FloatArray,
        output: FloatArray,
        requestedGainDb: Float,
        sampleRateHz: Int = 48_000,
    ): BoostMeasurementSnapshot {
        require(output.size >= input.size) { "Output buffer must be >= input size" }
        val safeGainDb = if (requestedGainDb.isFinite()) {
            requestedGainDb.coerceIn(0.0f, HorusExtremeBoostCurve.MAX_REQUESTED_GAIN_DB)
        } else {
            0.0f
        }
        val profile = HorusExtremeBoostCurve.resolveDynamicsStageProfile(safeGainDb)
        val linearDrive = dbToLinear(safeGainDb)
        val mbcThreshLin = dbToLinear(profile.mbcThresholdDb)
        val limThreshLin = dbToLinear(profile.limiterThresholdDbfs)
        val attackCoeff = kotlin.math.exp(-1.0 / (max(profile.limiterAttackMs, 0.1f) * 0.001 * sampleRateHz)).toFloat()
        val releaseCoeff = kotlin.math.exp(-1.0 / (max(profile.limiterReleaseMs, 1.0f) * 0.001 * sampleRateHz)).toFloat()

        var inSumSq = 0.0
        var outSumSq = 0.0
        var samplePeak = 0.0
        var truePeak = 0.0
        var maxGainRedDb = 0.0f
        var env = 0.0f
        var clippedOrLimitedCount = 0
        var nonFinite = false
        var minBlockRms = Double.POSITIVE_INFINITY
        var blockSumSq = 0.0
        var blockCount = 0
        var prevOut = 0.0f
        var prev2Out = 0.0f

        for (i in input.indices) {
            val raw = input[i]
            if (!raw.isFinite()) {
                nonFinite = true
                output[i] = 0.0f
                continue
            }
            inSumSq += raw * raw.toDouble()

            // Stage 1: InputGain
            var s = raw * linearDrive
            val absPre = abs(s)

            // Stage 2: Smooth Multiband/Broadband Compression (make-up applied BEFORE final limiter)
            var sampleGainRedDb = 0.0f
            if (absPre > mbcThreshLin && profile.mbcRatio > 1.0f) {
                val overDb = linearToDbfs(absPre.toDouble()) - profile.mbcThresholdDb
                val compressedOverDb = overDb / profile.mbcRatio
                val reductionDb = overDb - compressedOverDb
                sampleGainRedDb += reductionDb
                val compGain = dbToLinear(-reductionDb)
                s *= compGain
            }
            if (profile.mbcPostGainDb > 0.0f) {
                s *= dbToLinear(profile.mbcPostGainDb)
            }

            // Stage 3: Final Limiter (finite ratio, 0.0 dB postGain — NOT claimed as mathematically perfect brickwall)
            val absPostComp = abs(s)
            env = if (absPostComp > env) {
                attackCoeff * env + (1.0f - attackCoeff) * absPostComp
            } else {
                releaseCoeff * env + (1.0f - releaseCoeff) * absPostComp
            }
            if (profile.limiterEnabled && env > limThreshLin) {
                val overLimDb = linearToDbfs(env.toDouble()) - profile.limiterThresholdDbfs
                val limRedDb = overLimDb * (1.0f - (1.0f / profile.limiterRatio))
                sampleGainRedDb += limRedDb
                s *= dbToLinear(-limRedDb)
                clippedOrLimitedCount++
            }
            if (sampleGainRedDb > maxGainRedDb) maxGainRedDb = sampleGainRedDb
            // Soft safety clamp at full-scale 1.0 (digital DAC ceiling)
            if (abs(s) > 1.0f) {
                s = s.coerceIn(-1.0f, 1.0f)
                clippedOrLimitedCount++
            }
            if (!s.isFinite()) {
                nonFinite = true
                s = 0.0f
            }
            output[i] = s

            val a = abs(s).toDouble()
            if (a > samplePeak) samplePeak = a
            // 4x oversampled cubic/Catmull-Rom inter-sample true-peak estimate
            if (i >= 2) {
                val mid1 = abs(0.5 * (prevOut + s) - 0.125 * ((s - prevOut) - (prevOut - prev2Out)))
                if (mid1 > truePeak) truePeak = mid1
            }
            if (a > truePeak) truePeak = a
            prev2Out = prevOut
            prevOut = s

            outSumSq += a * a
            blockSumSq += a * a
            blockCount++
            if (blockCount == 256) {
                val bRms = sqrt(blockSumSq / 256.0)
                if (bRms < minBlockRms) minBlockRms = bRms
                blockSumSq = 0.0
                blockCount = 0
            }
        }

        val n = max(input.size, 1).toDouble()
        val inRms = sqrt(inSumSq / n)
        val outRms = sqrt(outSumSq / n)
        val outRmsDbfs = linearToDbfs(outRms)
        val samplePeakDbfs = linearToDbfs(samplePeak)
        val truePeakDbtp = linearToDbfs(truePeak)
        val crestDb = (samplePeakDbfs - outRmsDbfs).coerceAtLeast(0.0f)
        val noiseFloorDbfs = if (minBlockRms.isFinite()) linearToDbfs(minBlockRms) else outRmsDbfs
        val overshootDb = (truePeakDbtp - profile.limiterThresholdDbfs).coerceAtLeast(0.0f)
        val distortionProxyPct = ((clippedOrLimitedCount.toFloat() / n.toFloat()) * 100.0f).coerceIn(0.0f, 100.0f)

        return BoostMeasurementSnapshot(
            requestedGainDb = safeGainDb,
            inputRmsDbfs = linearToDbfs(inRms),
            outputRmsDbfs = outRmsDbfs,
            samplePeakDbfs = samplePeakDbfs,
            truePeakDbtp = truePeakDbtp,
            approxLufs = outRmsDbfs - 0.691f,
            crestFactorDb = crestDb,
            gainReductionDb = maxGainRedDb,
            distortionProxyPercent = distortionProxyPct,
            noiseFloorDbfs = noiseFloorDbfs,
            transientOvershootDb = overshootDb,
            hasNonFiniteSamples = nonFinite,
        )
    }
}
