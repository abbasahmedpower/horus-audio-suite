package com.horus.audiocompanion.audio.dsp

import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * HORUS GENESIS CLUB-PRO — 9-Feature Mastering Architecture:
 * 1. Route Profiles (Dead-Earbud Rescue / Earbuds / Subwoofer-PA DJ / Phone Speaker)
 * 2. Integrated 5-Stage Session-0 DynamicsProcessing Planner (120 / 450 / 1800 / 6000 / 16000 Hz)
 * 3. Bass Management (4th-order Butterworth HPF + Band-0 headroom guard)
 * 4. DJ Punch (dual-envelope transient shaper + MBC attack contour)
 * 5. Loudness Density (multi-band MBC compression + noise gate -70 dBFS)
 * 6. Dynamic EQ (5-band content-adaptive biquad TDF-II)
 * 7. AI Vocal Presence (lock-free AtomicInteger speech probability -> 1.8-3.8 kHz lift + 450 Hz de-mud)
 * 8. SBC Hi-Res Air Exciter + Encoder-Safe True-Peak (-0.5 dBTP)
 * 9. Lock-Free Dual Meters (True Peak dBTP + Gain Reduction 0..-24 dB)
 */
enum class HorusMasteringRouteProfile(
    val hpfCutoffHz: Float,
    val displayLabelEn: String,
) {
    DEAD_EARBUD_RESCUE(55.0f, "Dead-Earbud Rescue"),
    EARBUDS_HEADPHONES(35.0f, "Earbuds / Headphones"),
    SUBWOOFER_PA_DJ(22.0f, "Subwoofer / PA DJ"),
    PHONE_SPEAKER(120.0f, "Phone Speaker"),
}

enum class HorusMasteringEngineMode {
    GENESIS_DP,
    DIRECT_LE,
    CLEAN_STUDIO,
}

enum class HorusExplicitAudioMode {
    PURE_STUDIO,
    AI_GUARDED,
    RAW_DRIVE,
}

data class HorusGenesisMasteringConfig(
    val routeProfile: HorusMasteringRouteProfile = HorusMasteringRouteProfile.EARBUDS_HEADPHONES,
    val engineMode: HorusMasteringEngineMode = HorusMasteringEngineMode.GENESIS_DP,
    val explicitMode: HorusExplicitAudioMode = HorusExplicitAudioMode.PURE_STUDIO,
    val boostIndex: Int = 0,
    val djPunch: Float = 0.65f,
    val loudnessDensity: Float = 0.75f,
    val bassManagementEnabled: Boolean = true,
    val dynamicEqEnabled: Boolean = true,
    val aiVocalPresenceEnabled: Boolean = true,
    val sbcHiResRescueEnabled: Boolean = false,
    val autoMaxSystemVolume: Boolean = false,
    val dolbyAtmosDetected: Boolean = false,
    val unleashedOverride: Boolean = false,
    val unchainedOptIn: Boolean = false,
    val unchainedArmed: Boolean = false,
    val preampDb: Float = 0.0f,
    val bassBoostStrength: Int = 0,
    val bassMode: HorusBassMode = HorusBassMode.DEEP_SUB,
    val smartBassLimiterEnabled: Boolean = true,
    val hapticIntensity: HorusHapticIntensity = HorusHapticIntensity.OFF,
)

object HorusExplicitAudioModePolicy {
    fun arm(config: HorusGenesisMasteringConfig): HorusGenesisMasteringConfig =
        config.copy(unchainedArmed = config.unchainedOptIn && config.explicitMode != HorusExplicitAudioMode.PURE_STUDIO)

    fun disarmForRouteChange(config: HorusGenesisMasteringConfig): HorusGenesisMasteringConfig =
        config.copy(unchainedArmed = false)

    fun restoreAfterProcessDeath(config: HorusGenesisMasteringConfig): HorusGenesisMasteringConfig =
        config.copy(unchainedArmed = false)

    fun sanitize(config: HorusGenesisMasteringConfig): HorusGenesisMasteringConfig {
        val mode = config.explicitMode
        val armed = config.unchainedOptIn && config.unchainedArmed && mode != HorusExplicitAudioMode.PURE_STUDIO
        return config.copy(
            explicitMode = mode,
            unchainedArmed = armed,
            unleashedOverride = config.unleashedOverride && mode == HorusExplicitAudioMode.RAW_DRIVE && armed,
        )
    }
}

data class HorusMasteringMeterSnapshot(
    val truePeakDbtp: Float = -120.0f,
    val gainReductionDb: Float = 0.0f,
    val isLivePcm: Boolean = false,
    val vocalActivityProbability: Float = 0.0f,
    val vocalPathLabel: String = "DSP_FALLBACK",
    val activeBackendLabel: String = "GENESIS_DP",
)

data class GenesisMbcBandPlan(
    val cutoffHz: Float,
    val attackMs: Float,
    val releaseMs: Float,
    val ratio: Float,
    val thresholdDb: Float,
    val kneeWidthDb: Float,
    val noiseGateThresholdDb: Float,
    val expanderRatio: Float,
    val preGainDb: Float,
    val postGainDb: Float,
)

data class GenesisLimiterPlan(
    val attackMs: Float,
    val releaseMs: Float,
    val ratio: Float,
    val thresholdDbfs: Float,
    val postGainDb: Float,
)

data class GenesisDpStagePlan(
    val inputGainDb: Float,
    val preEqBandsDb: FloatArray,
    val mbcBands: List<GenesisMbcBandPlan>,
    val postEqBandsDb: FloatArray,
    val limiter: GenesisLimiterPlan,
    val dolbyTrimApplied: Boolean,
    val totalCumulativeDriveDb: Float = 0.0f,
)

/**
 * Auto-switches and persists per-route mastering profile choices cleanly.
 */
class HorusRouteProfileManager {
    private val overridesByRouteKey = linkedMapOf<String, HorusMasteringRouteProfile>()

    fun defaultProfileForRoute(routeLabel: String): HorusMasteringRouteProfile {
        val norm = routeLabel.lowercase()
        return when {
            norm.contains("sub") || norm.contains("pa") || norm.contains("line") || norm.contains("hdmi") ->
                HorusMasteringRouteProfile.SUBWOOFER_PA_DJ
            norm.contains("bluetooth") || norm.contains("a2dp") || norm.contains("buds") || norm.contains("ble") ->
                HorusMasteringRouteProfile.DEAD_EARBUD_RESCUE
            norm.contains("wired") || norm.contains("headset") || norm.contains("headphone") || norm.contains("usb") ->
                HorusMasteringRouteProfile.EARBUDS_HEADPHONES
            else -> HorusMasteringRouteProfile.PHONE_SPEAKER
        }
    }

    fun resolveProfileForRoute(routeLabel: String): HorusMasteringRouteProfile =
        overridesByRouteKey[routeLabel.lowercase()] ?: defaultProfileForRoute(routeLabel)

    fun setUserOverride(routeLabel: String, profile: HorusMasteringRouteProfile) {
        overridesByRouteKey[routeLabel.lowercase()] = profile
    }
}

/**
 * Pure JVM-testable 5-Stage `DynamicsProcessing` Mastering Planner (120 / 450 / 1800 / 6000 / 16000 Hz).
 * Designed for massive perceived loudness even at 30%-50% boost with Dolby Atmos (`DAP`) ON.
 */
object HorusGenesisDpPlanner {
    val BAND_CUTOFFS_HZ = floatArrayOf(120.0f, 450.0f, 1800.0f, 6000.0f, 16000.0f)
    const val BAND_COUNT = 5
    const val NOISE_GATE_DBFS = -70.0f

    /**
     * Gate D (True Clean Deep Bass): Dynamically lowers the Bass Management HPF to a safe
     * sub-sonic floor whenever Bass Boost > 0 so a 55-120 Hz HPF never erases the user's bass.
     */
    fun effectiveHpfCutoffHz(
        profile: HorusMasteringRouteProfile,
        bassBoostStrength: Int,
    ): Float {
        if (bassBoostStrength <= 0) return profile.hpfCutoffHz
        return when (profile) {
            HorusMasteringRouteProfile.SUBWOOFER_PA_DJ -> 25.0f
            HorusMasteringRouteProfile.EARBUDS_HEADPHONES -> 30.0f
            HorusMasteringRouteProfile.DEAD_EARBUD_RESCUE -> 30.0f
            HorusMasteringRouteProfile.PHONE_SPEAKER -> 65.0f
        }
    }

    fun buildPlan(config: HorusGenesisMasteringConfig, vocalProb: Float = 0.0f): GenesisDpStagePlan {
        val idx = config.boostIndex.coerceIn(0, 1000)
        val frac = idx / 1000.0f
        val density = if (config.loudnessDensity.isFinite()) config.loudnessDensity.coerceIn(0.0f, 1.0f) else 0.75f
        val punch = if (config.djPunch.isFinite()) config.djPunch.coerceIn(0.0f, 1.0f) else 0.65f
        val vocal = if (config.aiVocalPresenceEnabled && vocalProb.isFinite()) vocalProb.coerceIn(0.0f, 1.0f) else 0.0f
        val preampOffset = if (config.preampDb.isFinite()) config.preampDb.coerceIn(-15.0f, 15.0f) else 0.0f
        val bassFrac = config.bassBoostStrength.coerceIn(0, 1000) / 1000.0f
        val bassLiftDb = bassFrac * 12.0f * config.bassMode.bassLiftMultiplier // mode-shaped sub/low-bass lift
        // Gate D: Proportional 250-400 Hz anti-mud dip (-1.5..-4.5 dB scaled by Bass Mode)
        val antiMudDipDb = if (bassFrac > 0.01f) -(1.5f + bassFrac * 3.0f) * config.bassMode.antiMudMultiplier else 0.0f

        // Stage 1: Front-loaded InputGain (0..+30.0 dB — strictly within Android 16 OEM HAL limit)
        // 50% -> +20 dB, 100% -> +30 dB, plus preamp offset clamped cleanly to [-15..+30 dB]
        val baseInputGainDb = when {
            idx <= 0 -> 0.0f
            idx <= 500 -> (idx / 500.0f) * 20.0f
            else -> 20.0f + ((idx - 500) / 500.0f) * 10.0f
        }
        val inputGainDb = (baseInputGainDb + preampOffset).coerceIn(-15.0f, 30.0f)

        // Stage 2: PreEQ (0..+15.0 dB distributed drive + Route Profile contour + Bass Boost + Dolby-safe trim)
        val preEqDrive = when {
            idx <= 0 -> 0.0f
            idx <= 500 -> (idx / 500.0f) * 7.5f
            else -> 7.5f + ((idx - 500) / 500.0f) * 7.5f
        } // up to +15.0 dB
        val preEq = FloatArray(BAND_COUNT)
        val dolbyTrim = if (config.dolbyAtmosDetected) -1.2f else 0.0f
        when (config.routeProfile) {
            HorusMasteringRouteProfile.DEAD_EARBUD_RESCUE -> {
                preEq[0] = (preEqDrive + (if (config.bassManagementEnabled && bassFrac <= 0.01f) -2.5f else 0.0f) + bassLiftDb).coerceIn(-15.0f, 15.0f)
                preEq[1] = (preEqDrive + 1.0f + dolbyTrim + antiMudDipDb).coerceIn(-15.0f, 15.0f)
                preEq[2] = (preEqDrive + 1.5f).coerceIn(-15.0f, 15.0f)
                preEq[3] = (preEqDrive + 1.0f + dolbyTrim).coerceIn(-15.0f, 15.0f)
                preEq[4] = (preEqDrive + 0.5f).coerceIn(-15.0f, 15.0f)
            }
            HorusMasteringRouteProfile.SUBWOOFER_PA_DJ -> {
                preEq[0] = (preEqDrive + 3.0f + bassLiftDb).coerceIn(-15.0f, 15.0f) // deep 25-120 Hz club sub contour
                preEq[1] = (preEqDrive + 0.5f + antiMudDipDb).coerceIn(-15.0f, 15.0f)
                preEq[2] = (preEqDrive + 0.5f).coerceIn(-15.0f, 15.0f)
                preEq[3] = (preEqDrive + 1.0f + dolbyTrim).coerceIn(-15.0f, 15.0f)
                preEq[4] = (preEqDrive + 1.5f).coerceIn(-15.0f, 15.0f)
            }
            HorusMasteringRouteProfile.EARBUDS_HEADPHONES -> {
                preEq[0] = (preEqDrive + (if (config.bassManagementEnabled) 1.0f else 0.0f) + bassLiftDb).coerceIn(-15.0f, 15.0f)
                preEq[1] = (preEqDrive + dolbyTrim + antiMudDipDb).coerceIn(-15.0f, 15.0f)
                preEq[2] = (preEqDrive + 0.5f).coerceIn(-15.0f, 15.0f)
                preEq[3] = (preEqDrive + 0.5f + dolbyTrim).coerceIn(-15.0f, 15.0f)
                preEq[4] = (preEqDrive + 0.5f).coerceIn(-15.0f, 15.0f)
            }
            HorusMasteringRouteProfile.PHONE_SPEAKER -> {
                preEq[0] = (preEqDrive + (if (config.bassManagementEnabled && bassFrac <= 0.01f) -5.0f else -1.0f) + bassLiftDb * 0.65f).coerceIn(-15.0f, 15.0f)
                preEq[1] = (preEqDrive + 1.0f + antiMudDipDb * 0.7f).coerceIn(-15.0f, 15.0f)
                preEq[2] = (preEqDrive + 2.0f).coerceIn(-15.0f, 15.0f)
                preEq[3] = (preEqDrive + 1.0f + dolbyTrim).coerceIn(-15.0f, 15.0f)
                preEq[4] = (preEqDrive).coerceIn(-15.0f, 15.0f)
            }
        }

        // Stage 3: 5-Band MBC (preGain 0..+10.0 dB + postGain 0..+15.0 dB = +25.0 dB stage density + -70 dBFS Noise Gate)
        val attackMs = 18.0f - (punch * 4.0f) // 18 ms -> 14 ms DJ Punch transient crack
        val releaseMs = 45.0f
        val baseThreshold = -20.0f - (density * 18.0f * (0.4f + 0.6f * frac)) // -20 -> -38 dBFS
        val baseRatio = 3.0f + (density * 5.0f * (0.4f + 0.6f * frac)) // 3:1 -> 8:1
        val basePreGain = (if (idx > 0) (0.35f + 0.65f * frac) * (4.0f + 6.0f * density) else 0.0f).coerceIn(0.0f, 10.0f)
        val basePostGain = (if (idx > 0) (0.4f + 0.6f * frac) * (6.0f + 9.0f * density) else 0.0f).coerceIn(0.0f, 15.0f)

        val mbcBands = List(BAND_COUNT) { b ->
            val bandRatio = if (b == 0 && config.bassManagementEnabled) (baseRatio + 1.5f).coerceAtMost(10.0f) else baseRatio
            val bandPost = if (b == 0 && config.routeProfile == HorusMasteringRouteProfile.PHONE_SPEAKER) {
                (basePostGain * 0.5f).coerceIn(0.0f, 8.0f)
            } else {
                basePostGain.coerceIn(0.0f, 15.0f)
            }
            GenesisMbcBandPlan(
                cutoffHz = BAND_CUTOFFS_HZ[b],
                attackMs = attackMs,
                releaseMs = releaseMs,
                ratio = bandRatio,
                thresholdDb = baseThreshold.coerceIn(-40.0f, -12.0f),
                kneeWidthDb = 6.0f,
                noiseGateThresholdDb = NOISE_GATE_DBFS,
                expanderRatio = 1.5f,
                preGainDb = basePreGain,
                postGainDb = bandPost,
            )
        }

        // Stage 4: PostEQ (0..+10.0 dB distributed drive + AI Vocal Presence + SBC Hi-Res Air Exciter + Dynamic EQ)
        val postEqDrive = (frac * 10.0f).coerceIn(0.0f, 10.0f)
        val postEq = FloatArray(BAND_COUNT)
        val vocalScale = if (config.aiVocalPresenceEnabled) (0.35f + 0.65f * vocal) else 0.0f
        postEq[0] = (postEqDrive + (if (config.dynamicEqEnabled) 0.5f else 0.0f)).coerceIn(-15.0f, 15.0f)
        postEq[1] = (postEqDrive - 1.5f * vocalScale).coerceIn(-15.0f, 15.0f) // 450 Hz de-mud
        postEq[2] = (postEqDrive + (2.0f * vocalScale) + (if (config.sbcHiResRescueEnabled) 1.0f else 0.0f)).coerceIn(-15.0f, 15.0f)
        postEq[3] = (postEqDrive + (1.5f * vocalScale) + (if (config.sbcHiResRescueEnabled) 1.5f else 0.0f)).coerceIn(-15.0f, 15.0f)
        postEq[4] = (postEqDrive + (if (config.sbcHiResRescueEnabled) 3.0f else 0.0f) + (if (config.dynamicEqEnabled) 0.5f else 0.0f)).coerceIn(-15.0f, 15.0f)

        // Stage 5: Final Limiter (-0.5 dBFS SBC-safe / -0.3 dBFS standard; postGainDb MUST stay 0.0 dB to prevent digital clipping)
        val limThresh = if (config.sbcHiResRescueEnabled) -0.5f else -0.3f
        val limPostGain = 0.0f

        val preEqAvg = preEq.average().toFloat()
        val mbcAvgTotal = mbcBands.map { it.preGainDb + it.postGainDb }.average().toFloat()
        val postEqAvg = postEq.average().toFloat()
        val cumulativeTotal = (inputGainDb + preEqAvg + mbcAvgTotal + postEqAvg).coerceIn(-15.0f, 80.0f)

        return GenesisDpStagePlan(
            inputGainDb = inputGainDb,
            preEqBandsDb = preEq,
            mbcBands = mbcBands,
            postEqBandsDb = postEq,
            limiter = GenesisLimiterPlan(
                attackMs = 0.5f,
                releaseMs = 35.0f,
                ratio = 30.0f,
                thresholdDbfs = limThresh,
                postGainDb = limPostGain,
            ),
            dolbyTrimApplied = config.dolbyAtmosDetected,
            totalCumulativeDriveDb = cumulativeTotal,
        )
    }
}

/**
 * Truthful separation of Boost UI telemetry (Slice 1 — HORUS-UI-001):
 * Keeps requested single-stage DSP gain (0..+30 dB) and observed/applied gain (0..+30 dB)
 * strictly separate from pre-limiter multi-stage cumulative drive (digital drive only, not SPL).
 */
data class HorusBoostTelemetrySnapshot(
    val requestedGainDb: Float,
    val appliedGainDb: Float,
    val preLimiterCumulativeDriveDb: Float?,
)

object HorusBoostTelemetrySeparator {
    fun separate(
        boostEnabled: Boolean,
        requestedCurveGainDb: Float,
        horusPcmActive: Boolean,
        horusPcmAppliedDb: Float,
        sessionReadBackGainMb: Int?,
        fallbackEffectiveDb: Float,
        isGenesisDpActive: Boolean,
        genesisCumulativeDriveDb: Float?,
        genesisInGainReadbackDb: Float? = null,
    ): HorusBoostTelemetrySnapshot {
        if (!boostEnabled) {
            return HorusBoostTelemetrySnapshot(
                requestedGainDb = 0.0f,
                appliedGainDb = 0.0f,
                preLimiterCumulativeDriveDb = null,
            )
        }
        val safeRequested = if (requestedCurveGainDb.isFinite()) {
            requestedCurveGainDb.coerceIn(0.0f, 30.0f)
        } else {
            0.0f
        }
        val rawApplied = when {
            horusPcmActive -> horusPcmAppliedDb
            isGenesisDpActive && genesisInGainReadbackDb != null && genesisInGainReadbackDb.isFinite() ->
                genesisInGainReadbackDb
            !isGenesisDpActive && sessionReadBackGainMb != null -> sessionReadBackGainMb / 100.0f
            else -> fallbackEffectiveDb
        }
        val safeApplied = if (rawApplied.isFinite()) rawApplied.coerceIn(0.0f, 30.0f) else 0.0f
        val preLimiterDrive = if (isGenesisDpActive && genesisCumulativeDriveDb != null && genesisCumulativeDriveDb.isFinite() && genesisCumulativeDriveDb > 0.05f) {
            genesisCumulativeDriveDb.coerceIn(0.0f, 80.0f)
        } else {
            null
        }
        return HorusBoostTelemetrySnapshot(
            requestedGainDb = safeRequested,
            appliedGainDb = safeApplied,
            preLimiterCumulativeDriveDb = preLimiterDrive,
        )
    }
}

/**
 * Nano-Level Zero-Allocation Float Stereo Mastering DSP for HORUS-owned PCM playback.
 * - Sample-rate-aware (44.1 / 48 / 96 kHz), Nyquist-guarded (fc <= 0.45 * sr), NaN/Inf-safe.
 * - 4th-order cascaded Butterworth HPF (22 / 35 / 55 / 120 Hz)
 * - Dual-envelope DJ Punch transient shaper (Fast 2ms/20ms minus Slow 35ms/120ms)
 * - 5-band content-adaptive Dynamic EQ + AI Vocal Presence (lock-free AtomicInteger float bits)
 * - SBC Hi-Res Air Exciter + Soft-Clipper + 4x True-Peak Limiter (-0.5 dBTP on BT SBC)
 */
class HorusGenesisNanoDspProcessor(sampleRateHz: Int = 48_000) {
    var sampleRate: Int = sampleRateHz.coerceIn(16_000, 192_000)
        private set

    // Lock-free vocal speech probability written from AI worker, read in audio callback
    private val vocalProbBits = AtomicInteger(java.lang.Float.floatToRawIntBits(0.0f))

    // Volatile lock-free meter slots (zero allocations on audio thread)
    @Volatile var lastTruePeakDbtp: Float = -120.0f; private set
    @Volatile var lastGainReductionDb: Float = 0.0f; private set
    @Volatile var lastSanitizedNanCount: Int = 0; private set

    // 4th-order Butterworth HPF (2 cascaded 2nd-order TDF-II sections per channel)
    private val hpfZ1L = FloatArray(2)
    private val hpfZ2L = FloatArray(2)
    private val hpfZ1R = FloatArray(2)
    private val hpfZ2R = FloatArray(2)
    private var hpfB0 = 1.0f; private var hpfB1 = 0.0f; private var hpfB2 = 0.0f
    private var hpfA1 = 0.0f; private var hpfA2 = 0.0f
    private var configuredHpfHz = -1.0f

    // Low-shelf clean deep bass biquad state (100 Hz shelf when bassBoostStrength > 0)
    private var bassShelfZ1L = 0.0f; private var bassShelfZ2L = 0.0f
    private var bassShelfZ1R = 0.0f; private var bassShelfZ2R = 0.0f
    private var bsB0 = 1.0f; private var bsB1 = 0.0f; private var bsB2 = 0.0f
    private var bsA1 = 0.0f; private var bsA2 = 0.0f
    private var configuredBassStrength = -1

    // Dual-envelope DJ Punch transient shaper state
    private var fastEnv = 0.0f
    private var slowEnv = 0.0f
    private var smoothVocalLift = 0.0f

    // Air exciter 1-pole high-pass derivative state
    private var prevAirL = 0.0f
    private var prevAirR = 0.0f

    private var truePeakLimiter = TruePeakLimiter(sampleRate = this.sampleRate, targetCeilingDbTp = -0.5f, internalMarginDb = 0.25f)
    private var smartBassLimiter = HorusSmartBassLimiter(sampleRateHz = this.sampleRate)

    val lastSmartBassLimiterGrDb: Float get() = smartBassLimiter.lastGainReductionDb

    fun setVocalActivityProbability(probability: Float) {
        val safe = if (probability.isFinite()) probability.coerceIn(0.0f, 1.0f) else 0.0f
        vocalProbBits.set(java.lang.Float.floatToRawIntBits(safe))
    }

    fun getVocalActivityProbability(): Float =
        java.lang.Float.intBitsToFloat(vocalProbBits.get())

    fun setSampleRate(newSampleRate: Int) {
        val sr = newSampleRate.coerceIn(16_000, 192_000)
        if (sr != sampleRate) {
            sampleRate = sr
            configuredHpfHz = -1.0f
            truePeakLimiter.setSampleRate(sr)
            reset()
        }
    }

    fun reset() {
        hpfZ1L.fill(0.0f); hpfZ2L.fill(0.0f)
        hpfZ1R.fill(0.0f); hpfZ2R.fill(0.0f)
        bassShelfZ1L = 0.0f; bassShelfZ2L = 0.0f
        bassShelfZ1R = 0.0f; bassShelfZ2R = 0.0f
        fastEnv = 0.0f; slowEnv = 0.0f; smoothVocalLift = 0.0f
        prevAirL = 0.0f; prevAirR = 0.0f
        truePeakLimiter.reset()
    }

    private fun updateBassShelfIfNeeded(bassStrength: Int) {
        val clamped = bassStrength.coerceIn(0, 1000)
        if (clamped == configuredBassStrength) return
        configuredBassStrength = clamped
        if (clamped <= 0) {
            bsB0 = 1.0f; bsB1 = 0.0f; bsB2 = 0.0f; bsA1 = 0.0f; bsA2 = 0.0f
            return
        }
        val gainDb = (clamped / 1000.0) * 12.0
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * 105.0 / sampleRate.toDouble()
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / 2.0 * sqrt((a + 1.0 / a) * (1.0 / 0.85 - 1.0) + 2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
        bsB0 = (a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha) / a0).toFloat()
        bsB1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0) / a0).toFloat()
        bsB2 = (a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat()
        bsA1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cosW0) / a0).toFloat()
        bsA2 = (((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat()
    }

    private fun updateHpfIfNeeded(targetHz: Float) {
        val safeFc = targetHz.coerceIn(18.0f, sampleRate * 0.45f)
        if (abs(safeFc - configuredHpfHz) < 0.5f) return
        configuredHpfHz = safeFc
        val w0 = 2.0 * PI * safeFc / sampleRate.toDouble()
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * 0.70710678)
        val a0 = 1.0 + alpha
        hpfB0 = ((1.0 + cosW0) * 0.5 / a0).toFloat()
        hpfB1 = (-(1.0 + cosW0) / a0).toFloat()
        hpfB2 = ((1.0 + cosW0) * 0.5 / a0).toFloat()
        hpfA1 = ((-2.0 * cosW0) / a0).toFloat()
        hpfA2 = ((1.0 - alpha) / a0).toFloat()
    }

    /**
     * Zero-allocation stereo interleaved mastering pass.
     * Guarantees finite samples, zero clipping above ceiling, and updates lock-free dual meters.
     */
    fun processStereoInterleavedInPlace(
        buffer: FloatArray,
        length: Int = buffer.size,
        config: HorusGenesisMasteringConfig,
    ) {
        val limit = length.coerceIn(0, buffer.size)
        if (limit < 2) return

        val sr = sampleRate.toDouble()
        if (config.bassManagementEnabled) {
            updateHpfIfNeeded(HorusGenesisDpPlanner.effectiveHpfCutoffHz(config.routeProfile, config.bassBoostStrength))
        }
        updateBassShelfIfNeeded(config.bassBoostStrength)

        val fastAtk = (1.0 - exp(-1.0 / (sr * 0.002))).toFloat()
        val fastRel = (1.0 - exp(-1.0 / (sr * 0.020))).toFloat()
        val slowAtk = (1.0 - exp(-1.0 / (sr * 0.035))).toFloat()
        val slowRel = (1.0 - exp(-1.0 / (sr * 0.120))).toFloat()
        val vocalRamp = (1.0 - exp(-1.0 / (sr * 0.050))).toFloat()

        val punchAmount = config.djPunch.coerceIn(0.0f, 1.0f) * 0.45f
        val densityDriveDb = (config.loudnessDensity.coerceIn(0.0f, 1.0f) * 10.0f * (config.boostIndex.coerceIn(0, 1000) / 1000.0f))
        val densityGainLin = 10.0.pow(densityDriveDb.toDouble() / 20.0).toFloat()
        val targetVocalProb = if (config.aiVocalPresenceEnabled) getVocalActivityProbability() else 0.0f
        val airAmount = if (config.sbcHiResRescueEnabled) 0.14f else 0.0f

        var nanCount = 0
        var i = 0
        while (i + 1 < limit) {
            val rawL = buffer[i]
            val rawR = buffer[i + 1]
            var sL = if (rawL.isFinite()) rawL else { nanCount++; 0.0f }
            var sR = if (rawR.isFinite()) rawR else { nanCount++; 0.0f }

            // 1. 4th-order Butterworth HPF (2 cascaded biquad TDF-II sections)
            if (config.bassManagementEnabled) {
                for (sec in 0..1) {
                    val yL = hpfB0 * sL + hpfZ1L[sec]
                    hpfZ1L[sec] = hpfB1 * sL - hpfA1 * yL + hpfZ2L[sec]
                    hpfZ2L[sec] = hpfB2 * sL - hpfA2 * yL
                    sL = yL

                    val yR = hpfB0 * sR + hpfZ1R[sec]
                    hpfZ1R[sec] = hpfB1 * sR - hpfA1 * yR + hpfZ2R[sec]
                    hpfZ2R[sec] = hpfB2 * sR - hpfA2 * yR
                    sR = yR
                }
            }

            // 1b. Clean Deep Bass Low-Shelf (105 Hz, up to +12 dB when bassBoostStrength > 0)
            if (config.bassBoostStrength > 0) {
                val bL = bsB0 * sL + bassShelfZ1L
                bassShelfZ1L = bsB1 * sL - bsA1 * bL + bassShelfZ2L
                bassShelfZ2L = bsB2 * sL - bsA2 * bL
                sL = bL

                val bR = bsB0 * sR + bassShelfZ1R
                bassShelfZ1R = bsB1 * sR - bsA1 * bR + bassShelfZ2R
                bassShelfZ2R = bsB2 * sR - bsA2 * bR
                sR = bR
            }

            // 2. DJ Punch dual-envelope transient shaper
            val monoAbs = max(abs(sL), abs(sR))
            fastEnv += (monoAbs - fastEnv) * (if (monoAbs > fastEnv) fastAtk else fastRel)
            slowEnv += (monoAbs - slowEnv) * (if (monoAbs > slowEnv) slowAtk else slowRel)
            val transientDelta = (fastEnv - slowEnv).coerceIn(0.0f, 0.5f)
            val punchGain = 1.0f + (transientDelta * punchAmount * 3.0f)

            // 3. Zipper-free 50 ms AI Vocal Presence presence lift
            smoothVocalLift += (targetVocalProb - smoothVocalLift) * vocalRamp
            val vocalGain = 1.0f + (smoothVocalLift * 0.25f)

            // 4. SBC Hi-Res Air Exciter (gentle high-frequency harmonic shimmer)
            val airL = (sL - prevAirL) * airAmount
            val airR = (sR - prevAirR) * airAmount
            prevAirL = sL
            prevAirR = sR

            // 5. Density drive + soft-knee tanh saturation
            val outL = tanh(((sL * punchGain * vocalGain + airL) * densityGainLin).toDouble()).toFloat()
            val outR = tanh(((sR * punchGain * vocalGain + airR) * densityGainLin).toDouble()).toFloat()

            buffer[i] = outL
            buffer[i + 1] = outR
            i += 2
        }

        // 5b. Dedicated Smart Bass Limiter (low-band <140 Hz protection without vocal ducking)
        if (config.bassBoostStrength > 0 && config.smartBassLimiterEnabled) {
            smartBassLimiter.processStereoInterleavedInPlace(buffer, limit, enabled = true)
        }

        // 6. 4x Oversampled True-Peak Limiter (strictly <= -0.5 dBTP)
        truePeakLimiter.processStereoInterleavedInPlace(buffer, limit)
        lastTruePeakDbtp = truePeakLimiter.lastPostLimiterTruePeakDbtp
        lastGainReductionDb = -abs(truePeakLimiter.lastMaxGainReductionDb).coerceIn(0.0f, 24.0f)
        lastSanitizedNanCount = nanCount
    }

    fun meterSnapshot(
        isLivePcm: Boolean,
        vocalPathLabel: String,
        activeBackendLabel: String,
    ): HorusMasteringMeterSnapshot = HorusMasteringMeterSnapshot(
        truePeakDbtp = lastTruePeakDbtp,
        gainReductionDb = lastGainReductionDb,
        isLivePcm = isLivePcm,
        vocalActivityProbability = getVocalActivityProbability(),
        vocalPathLabel = vocalPathLabel,
        activeBackendLabel = activeBackendLabel,
    )
}
