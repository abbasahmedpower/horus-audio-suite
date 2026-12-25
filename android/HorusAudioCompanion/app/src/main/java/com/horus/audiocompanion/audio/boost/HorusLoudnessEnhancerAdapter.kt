package com.horus.audiocompanion.audio.boost

import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import com.horus.audiocompanion.audio.HorusDspMath
import com.horus.audiocompanion.audio.dsp.HorusGenesisDpPlanner
import com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig
import com.horus.audiocompanion.audio.dsp.HorusMasteringEngineMode
import com.horus.audiocompanion.engine.HorusLog
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Clean-room Android LoudnessEnhancer adapter:
 * - Normal priority only (never Integer.MAX_VALUE).
 * - Requires nonzero valid sessionId (never treats session 0 as global proof).
 * - Updates gain in place without re-creating the effect on slider drags.
 * - Releases exactly once.
 */
class HorusLoudnessEnhancerHandle(
    private val sessionId: AudioSessionId,
    private val enhancer: LoudnessEnhancer,
    private val onControlLost: (AudioSessionId) -> Unit,
    override val backendType: AudioEffectBackend = AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER,
) : HorusEffectHandle {
    private val effectLock = Any()
    @Volatile private var released = false
    private var lastKnownGoodGenesisConfig: HorusGenesisMasteringConfig? = null
    private var lastReadBackMb: Int? = null
    private var lastVendorClamped: Boolean = false

    init {
        runCatching {
            enhancer.setControlStatusListener { _, controlGranted ->
                if (!controlGranted) {
                    HorusLog.log("HorusLoudness", "Control lost for session=${sessionId.id}")
                    onControlLost(sessionId)
                }
            }
        }
    }

    override fun setTargetGainMillibels(mb: Int): AudioEffectStatus {
        if (released) return AudioEffectStatus.RELEASED
        val cappedMb = HorusBoostPolicy.dbToMillibelsFor(
            requestedDb = mb / 100.0f,
            tier = BoostPolicyTier.LAB,
            backend = backendType,
        ).millibels
        return try {
            enhancer.setTargetGain(cappedMb)
            val rb = runCatching { enhancer.targetGain.toInt() }.getOrNull()
            lastReadBackMb = rb
            lastVendorClamped = rb != null && rb + 50 < cappedMb
            AudioEffectStatus.UPDATED
        } catch (t: Throwable) {
            HorusLog.log("HorusLoudness", "setTargetGain($cappedMb) failed: ${t.javaClass.simpleName}: ${t.message}")
            AudioEffectStatus.UPDATE_FAILED
        }
    }

    override fun setEnabled(enabled: Boolean): AudioEffectStatus {
        if (released) return AudioEffectStatus.RELEASED
        return try {
            val res = enhancer.setEnabled(enabled)
            if (res == AudioEffect.SUCCESS && enhancer.enabled == enabled) {
                if (enabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
            } else {
                AudioEffectStatus.CONTROL_NOT_GRANTED
            }
        } catch (t: Throwable) {
            HorusLog.log("HorusLoudness", "setEnabled($enabled) failed: ${t.javaClass.simpleName}: ${t.message}")
            AudioEffectStatus.UPDATE_FAILED
        }
    }

    override fun hasControl(): Boolean = if (released) false else runCatching { enhancer.hasControl() }.getOrDefault(false)

    override fun readBackTargetGainMillibels(): Int? = if (released) null else lastReadBackMb

    override fun isVendorClamped(): Boolean = !released && lastVendorClamped

    override fun activeEffectCount(): Int = if (released) 0 else 1

    override fun appliedEqAllBandGainMb(): Int = 0

    override fun release(): AudioEffectStatus {
        if (released) return AudioEffectStatus.RELEASED
        released = true
        runCatching { enhancer.setControlStatusListener(null) }
        runCatching { enhancer.enabled = false }
        runCatching { enhancer.release() }
        runCatching { android.util.Log.i("HorusLoudness", "RELEASED sid=${sessionId.id}") }
        return AudioEffectStatus.RELEASED
    }
}

/**
 * Pure JVM-testable gain staging & EQ band mapping for [HorusMultiStageEffectHandle].
 */
object HorusMultiStageDspMapper {
    private val NIGHT_MODE_HF_ROLLOFF_DB = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, -1.5f, -4.0f, -6.0f)
    private val MBC_CUTOFFS_HZ = floatArrayOf(250.0f, 4000.0f, 20000.0f)

    // R12-Fix1 AIDL-safe band counts and protective brickwall limiter constants
    const val DP_EQ_BAND_COUNT: Int = 10
    const val DP_MBC_BAND_COUNT: Int = 3
    const val MBC_BOOST_POST_GAIN_DB: Float = 0.0f
    const val LIMITER_THRESHOLD_DB: Float = -1.0f
    const val LIMITER_ATTACK_MS: Float = 1.5f
    const val LIMITER_RELEASE_MS: Float = 80.0f
    const val LIMITER_RATIO: Float = 25.0f
    const val LIMITER_POST_GAIN_DB: Float = 0.0f
    const val LE_FALLBACK_SOFT_CAP_DB: Float = 18.0f
    const val UNLEASHED_MAX_PROBE_MB: Int = 6000
    const val UNLEASHED_EQ_PRIORITY: Int = 100

    data class OverdriveStagePlan(
        val loudnessEnhancerMb: Int,
        val eqAllBandGainMb: Int,
        val bassStrength: Short,
        val leEnabled: Boolean,
        val eqEnabled: Boolean,
        val bassEnabled: Boolean,
        val activeEffectCount: Int,
    )

    /**
     * HORUS UNLEASHED 3-Tier Overdrive Gain Staging:
     * - CLEAN_STUDIO: 0..500 -> 0..2000 mB, single effect.
     * - EXTREME_DIRECT: 0..1000 -> probes up to 6000 mB (2000..6000 mB above 500), single LoudnessEnhancer.
     * - UNLEASHED_OVERDRIVE: LoudnessEnhancer up to 6000 mB + Equalizer all-band up to eqMaxBandMb (+1500 mB)
     *   + optional BassBoost (0..1000).
     */
    fun computeOverdriveStagePlan(
        boostIndex: Int,
        powerTier: HorusBoostPowerTier,
        enabled: Boolean,
        eqMaxBandMb: Int = 1500,
        bassOverdriveEnabled: Boolean = false,
        bassStrength: Int = 0,
    ): OverdriveStagePlan {
        if (!enabled || boostIndex <= 0) {
            return OverdriveStagePlan(0, 0, 0, false, false, false, 0)
        }
        val idx = boostIndex.coerceIn(0, 1000)
        return when (powerTier) {
            HorusBoostPowerTier.CLEAN_STUDIO -> {
                val cleanIdx = idx.coerceAtMost(500)
                val mb = HorusExtremeBoostCurve.indexToMillibels(cleanIdx, ExtremeBoostOptIn(false))
                OverdriveStagePlan(mb, 0, 0, mb > 0, false, false, if (mb > 0) 1 else 0)
            }
            HorusBoostPowerTier.EXTREME_DIRECT -> {
                val mb = if (idx <= 500) {
                    HorusExtremeBoostCurve.indexToMillibels(idx, ExtremeBoostOptIn(false))
                } else {
                    2000 + (((idx - 500) * (UNLEASHED_MAX_PROBE_MB - 2000)) / 500)
                }.coerceIn(0, UNLEASHED_MAX_PROBE_MB)
                OverdriveStagePlan(mb, 0, 0, mb > 0, false, false, if (mb > 0) 1 else 0)
            }
            HorusBoostPowerTier.UNLEASHED_OVERDRIVE -> {
                val mb = if (idx <= 500) {
                    HorusExtremeBoostCurve.indexToMillibels(idx, ExtremeBoostOptIn(false))
                } else {
                    2000 + (((idx - 500) * (UNLEASHED_MAX_PROBE_MB - 2000)) / 500)
                }.coerceIn(0, UNLEASHED_MAX_PROBE_MB)
                val maxEq = eqMaxBandMb.coerceIn(0, 3000)
                val eqMb = ((idx / 1000.0f) * maxEq).roundToInt().coerceIn(0, maxEq)
                val eqOn = eqMb > 0
                val bassClamped = if (bassOverdriveEnabled) bassStrength.coerceIn(0, 1000).toShort() else 0.toShort()
                val bassOn = bassOverdriveEnabled && bassClamped > 0
                val count = (if (mb > 0) 1 else 0) + (if (eqOn) 1 else 0) + (if (bassOn) 1 else 0)
                OverdriveStagePlan(mb, eqMb, bassClamped, mb > 0, eqOn, bassOn, count)
            }
        }
    }

    data class StageGains(
        val dpInputGainDb: Float,
        val loudnessEnhancerMb: Int,
        val dpEnabled: Boolean,
        val leEnabled: Boolean,
        val eqEnabled: Boolean,
        val bassEnabled: Boolean,
        val bassStrength: Short,
    )

    /**
     * R12-Fix1 Single Clean Gain Staging:
     * - NEVER stacks LoudnessEnhancer gain after DynamicsProcessing on the same session.
     * - Primary Mode (hasDp == true): 100% of boost + Pre-EQ + Bass + MBC + protective -1.0 dB
     *   brickwall Limiter runs inside ONE single DynamicsProcessing instance (LE/EQ/Bass = OFF).
     * - OEM Fallback Mode (hasDp == false && hasLe == true): ONE single LoudnessEnhancer with
     *   a smooth anti-clipping perceptual curve.
     */
    @JvmOverloads
    fun computeStageGains(
        params: HorusExternalDspParams,
        hasDp: Boolean,
        hasLe: Boolean,
        hasEq: Boolean,
        hasBass: Boolean,
        allowFull30DbLeFallback: Boolean = false,
    ): StageGains {
        if (params.muted) {
            return StageGains(
                dpInputGainDb = -96.0f,
                loudnessEnhancerMb = 0,
                dpEnabled = hasDp,
                leEnabled = false,
                eqEnabled = false,
                bassEnabled = false,
                bassStrength = 0,
            )
        }
        val totalBoostDb = if (params.boostEnabled && params.targetGainDb.isFinite()) {
            params.targetGainDb.coerceIn(0.0f, HorusBoostPolicy.HARD_CEILING_DB)
        } else {
            0.0f
        }
        val preamp = if (params.preampDb.isFinite()) params.preampDb.coerceIn(-12.0f, 12.0f) else 0.0f
        val bassClamped = params.bassStrength.coerceIn(0, 1000).toShort()

        if (hasDp) {
            val dpBoostDb = totalBoostDb.coerceIn(0.0f, 48.0f)
            val dpActive = dpBoostDb > 0.05f || params.nightModeEnabled || abs(preamp) > 0.05f ||
                hasActiveEq(params) || bassClamped > 0
            return StageGains(
                dpInputGainDb = (preamp + dpBoostDb).coerceIn(-48.0f, 48.0f),
                loudnessEnhancerMb = 0,
                dpEnabled = dpActive,
                leEnabled = false,
                eqEnabled = false,
                bassEnabled = false,
                bassStrength = bassClamped,
            )
        }

        // OEM Fallback / API 34+ Primary Mode: single LoudnessEnhancer (0..3000 mB when full 30 dB path active)
        val leBoostDb = if (hasLe && totalBoostDb > 0.05f) {
            if (allowFull30DbLeFallback) {
                totalBoostDb.coerceIn(0.0f, HorusExtremeBoostCurve.MAX_REQUESTED_GAIN_DB)
            } else if (totalBoostDb <= 12.0f) {
                totalBoostDb
            } else {
                (12.0f + (totalBoostDb - 12.0f) * 0.25f).coerceIn(0.0f, LE_FALLBACK_SOFT_CAP_DB)
            }
        } else {
            0.0f
        }
        val leMb = (leBoostDb * 100.0f).roundToInt()
        val leActive = hasLe && leMb > 0
        val eqActive = hasEq && (hasActiveEq(params) || params.nightModeEnabled)
        val bassActive = hasBass && bassClamped > 0

        return StageGains(
            dpInputGainDb = 0.0f,
            loudnessEnhancerMb = leMb,
            dpEnabled = false,
            leEnabled = leActive,
            eqEnabled = eqActive,
            bassEnabled = bassActive,
            bassStrength = bassClamped,
        )
    }

    fun effectiveTenBandsDb(params: HorusExternalDspParams): FloatArray {
        val out = FloatArray(10)
        val makeupBoostDb = if (params.boostEnabled && params.targetGainDb > 24.0f) {
            ((params.targetGainDb - 24.0f) * 0.125f).coerceIn(0.0f, 12.0f)
        } else {
            0.0f
        }
        for (i in 0 until 10) {
            val base = if (!params.eqBypass && i < params.eqBandsDb.size && params.eqBandsDb[i].isFinite()) {
                params.eqBandsDb[i].coerceIn(-12.0f, 12.0f)
            } else {
                0.0f
            }
            val night = if (params.nightModeEnabled) NIGHT_MODE_HF_ROLLOFF_DB[i] else 0.0f
            out[i] = (base + night + makeupBoostDb).coerceIn(-15.0f, 15.0f)
        }
        return out
    }

    fun interpolateBandGainDb(freqHz: Float, tenBandsDb: FloatArray): Float {
        val freqs = HorusDspMath.BAND_FREQUENCIES_HZ
        if (freqHz <= freqs.first()) return tenBandsDb.first()
        if (freqHz >= freqs.last()) return tenBandsDb.last()
        val logF = ln(freqHz.toDouble())
        for (i in 0 until freqs.size - 1) {
            val f0 = freqs[i]
            val f1 = freqs[i + 1]
            if (freqHz in f0..f1) {
                val t = ((logF - ln(f0.toDouble())) / (ln(f1.toDouble()) - ln(f0.toDouble()))).toFloat()
                return tenBandsDb[i] + t * (tenBandsDb[i + 1] - tenBandsDb[i])
            }
        }
        return 0.0f
    }

    fun mbcCutoffHz(bandIndex: Int): Float = MBC_CUTOFFS_HZ[bandIndex.coerceIn(0, 2)]

    internal fun hasActiveEq(params: HorusExternalDspParams): Boolean =
        !params.eqBypass && params.eqBandsDb.any { it.isFinite() && abs(it) > 0.05f }
}

/**
 * Unified Multi-Stage Android AudioEffect Handle:
 * - Stage 1: DynamicsProcessing (API 28+): inputGain + 3-band MBC + -1.0 dBTP Limiter + Night Mode DRC
 * - Stage 2: LoudnessEnhancer: smooth supplemental gain up to user ceiling
 * - Stage 3: Equalizer + BassBoost: real-time 10-band EQ mapping + 0..1000 Bass Boost
 */
class HorusMultiStageEffectHandle(
    private val sessionId: AudioSessionId,
    private val dp: DynamicsProcessing?,
    private val enhancer: LoudnessEnhancer?,
    private val equalizer: Equalizer?,
    private val bassBoost: BassBoost?,
    private val onControlLost: (AudioSessionId) -> Unit,
    override val backendType: AudioEffectBackend,
) : HorusEffectHandle {
    private val effectLock = Any()
    @Volatile private var released = false
    private var lastKnownGoodGenesisConfig: HorusGenesisMasteringConfig? = null
    private var lastReadBackMb: Int? = null
    private var lastVendorClamped: Boolean = false
    private var lastAppliedEqAllBandMb: Int = 0
    private var lastActiveEffectCount: Int = 0
    private var currentParams = HorusExternalDspParams()

    // R12-Fix1 Minimal-IPC delta cache so slider drags send 1 Binder call instead of 15+
    private var lastDpInputGainDb: Float = Float.NaN
    private var lastDpEnabled: Boolean? = null
    private var lastDpLimiterConfigured: Boolean = false
    private var lastDpLimiterZoneKey: Int = Int.MIN_VALUE
    private var lastDpMbcStateKey: Int = Int.MIN_VALUE
    private var lastDpPreEqHash: Int = Int.MIN_VALUE
    private var lastGenesisHash: Int = Int.MIN_VALUE
    private var lastAppliedEngineMode: HorusMasteringEngineMode? = null
    private var lastLeMb: Int = Int.MIN_VALUE
    private var lastLeEnabled: Boolean? = null
    private var lastEqHash: Int = Int.MIN_VALUE
    private var lastEqEnabled: Boolean? = null
    private var lastBassStrength: Short = (-1).toShort()
    private var lastBassEnabled: Boolean? = null

    init {
        val controlListener = AudioEffect.OnControlStatusChangeListener { _, controlGranted ->
            if (!controlGranted && !released) {
                HorusLog.log("HorusLoudness", "Control lost on sid=${sessionId.id}")
                onControlLost(sessionId)
            }
        }
        val enableListener = AudioEffect.OnEnableStatusChangeListener { _, enabled ->
            if (!released && !enabled && currentParams.hasActiveProcessing) {
                HorusLog.log("HorusLoudness", "External enable revoked on sid=${sessionId.id}; requesting reclaim")
                onControlLost(sessionId)
            }
        }
        runCatching {
            enhancer?.setControlStatusListener(controlListener)
            enhancer?.setEnableStatusListener(enableListener)
        }
        runCatching { equalizer?.setControlStatusListener(controlListener) }
        runCatching { bassBoost?.setControlStatusListener(controlListener) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                dp?.setControlStatusListener(controlListener)
                dp?.setEnableStatusListener(enableListener)
            }
        }
    }

    override fun setTargetGainMillibels(mb: Int): AudioEffectStatus = synchronized(effectLock) {
        if (released) return AudioEffectStatus.RELEASED
        val cappedDb = HorusBoostPolicy.clampGainDbFor(
            requestedDb = mb / 100.0f,
            tier = BoostPolicyTier.LAB,
            backend = backendType,
        ).db
        currentParams = currentParams.copy(targetGainDb = cappedDb)
        return applyInternal(currentParams, returnUpdateStatus = true)
    }

    override fun setEnabled(enabled: Boolean): AudioEffectStatus = synchronized(effectLock) {
        if (released) return AudioEffectStatus.RELEASED
        currentParams = currentParams.copy(boostEnabled = enabled)
        return applyInternal(currentParams, returnUpdateStatus = false)
    }

    override fun applyDspParams(params: HorusExternalDspParams): AudioEffectStatus = synchronized(effectLock) {
        if (released) return AudioEffectStatus.RELEASED
        val cappedDb = HorusBoostPolicy.clampGainDbFor(
            requestedDb = params.targetGainDb,
            tier = BoostPolicyTier.LAB,
            backend = backendType,
        ).db
        currentParams = params.copy(targetGainDb = cappedDb, eqBandsDb = params.eqBandsDb.copyOf())
        return applyInternal(currentParams, returnUpdateStatus = false)
    }

    private fun applyInternal(params: HorusExternalDspParams, returnUpdateStatus: Boolean): AudioEffectStatus {
        val dpLocal = dp
        val leLocal = enhancer
        val eqLocal = equalizer
        val bassLocal = bassBoost
        val stages = HorusMultiStageDspMapper.computeStageGains(
            params = params,
            hasDp = dpLocal != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P,
            hasLe = leLocal != null,
            hasEq = eqLocal != null,
            hasBass = bassLocal != null,
            allowFull30DbLeFallback = leLocal != null && dpLocal == null,
        )
        val powerTier = AndroidLoudnessEnhancerFactory.activePowerTier
        val overdriveMode = dpLocal == null && (
            powerTier == HorusBoostPowerTier.EXTREME_DIRECT ||
                powerTier == HorusBoostPowerTier.UNLEASHED_OVERDRIVE
            )
        val eqMaxRangeMb = if (eqLocal != null) {
            runCatching { eqLocal.bandLevelRange[1].toInt() }.getOrDefault(1500)
        } else {
            1500
        }
        val overdrivePlan = if (overdriveMode) {
            HorusMultiStageDspMapper.computeOverdriveStagePlan(
                boostIndex = AndroidLoudnessEnhancerFactory.lastRequestedBoostIndex,
                powerTier = powerTier,
                enabled = params.boostEnabled && !params.muted,
                eqMaxBandMb = eqMaxRangeMb,
                bassOverdriveEnabled = AndroidLoudnessEnhancerFactory.unleashedBassOverdriveEnabled,
                bassStrength = if (params.bassStrength > 0) params.bassStrength else 850,
            )
        } else {
            null
        }
        val tenBands = HorusMultiStageDspMapper.effectiveTenBandsDb(params)

        var anyEnabled = false
        var anyFailed = false
        var activeEffects = 0

        // Stage 1: Single DynamicsProcessing (5-Stage Genesis Mastering OR R12-Fix1 standard)
        if (dpLocal != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val genesisCfg = AndroidLoudnessEnhancerFactory.genesisMasteringConfig
            val prevTierName = lastAppliedEngineMode?.name ?: "NONE"
            if (lastAppliedEngineMode != genesisCfg.engineMode) {
                // Invalidate all cross-mode delta caches so every stage writes fresh values on tier switch
                lastGenesisHash = Int.MIN_VALUE
                lastDpInputGainDb = Float.NaN
                lastDpPreEqHash = Int.MIN_VALUE
                lastDpMbcStateKey = Int.MIN_VALUE
                lastDpLimiterConfigured = false
                lastDpLimiterZoneKey = Int.MIN_VALUE
                lastAppliedEngineMode = genesisCfg.engineMode
            }
            if (genesisCfg.engineMode == HorusMasteringEngineMode.GENESIS_DP) {
                runCatching {
                    val effectiveIdx = if (params.boostEnabled && !params.muted) {
                        val storedIdx = AndroidLoudnessEnhancerFactory.lastRequestedBoostIndex.coerceIn(0, 1000)
                        if (storedIdx > 0) {
                            storedIdx
                        } else {
                            ((params.targetGainDb / 30.0f) * 1000.0f).roundToInt().coerceIn(0, 1000)
                        }
                    } else {
                        0
                    }
                    val planCfg = genesisCfg.copy(
                        boostIndex = effectiveIdx,
                        dolbyAtmosDetected = AndroidLoudnessEnhancerFactory.lastGenesisDolbyDetected,
                        preampDb = params.preampDb.coerceIn(-15.0f, 15.0f),
                        bassBoostStrength = params.bassStrength.coerceIn(0, 1000),
                    )
                    val vocalProb = AndroidLoudnessEnhancerFactory.genesisVocalProbability
                    val plan = HorusGenesisDpPlanner.buildPlan(planCfg, vocalProb)
                    val suppressedForOwnedPcm = sessionId.id == 0 && AndroidLoudnessEnhancerFactory.suppressSessionZeroForOwnedPcm
                    val eqActive = HorusMultiStageDspMapper.hasActiveEq(params) || params.nightModeEnabled
                    val dpWantEnabled = !suppressedForOwnedPcm && (
                        params.muted || (params.boostEnabled && effectiveIdx > 0) ||
                            abs(planCfg.preampDb) > 0.05f || planCfg.bassBoostStrength > 0 || eqActive
                        )
                    val eqHash = tenBands.contentHashCode()
                    val genHash = planCfg.hashCode() * 31 + (vocalProb * 100).roundToInt() * 17 +
                        eqHash * 13 + (if (params.muted) 7 else 0) + (if (dpWantEnabled) 3 else 0)
                    if (genHash != lastGenesisHash) {
                        val inGain = when {
                            params.muted -> -96.0f
                            !dpWantEnabled -> 0.0f
                            else -> plan.inputGainDb
                        }
                        dpLocal.setInputGainAllChannelsTo(inGain)

                        var preEqBand0Written = 0.0f
                        val preEq = DynamicsProcessing.Eq(true, dpWantEnabled, HorusGenesisDpPlanner.BAND_COUNT)
                        for (b in 0 until HorusGenesisDpPlanner.BAND_COUNT) {
                            val cutoff = HorusGenesisDpPlanner.BAND_CUTOFFS_HZ[b]
                            val userEqDb = if (dpWantEnabled && eqActive) {
                                HorusMultiStageDspMapper.interpolateBandGainDb(cutoff, tenBands)
                            } else {
                                0.0f
                            }
                            val bandGain = if (dpWantEnabled) {
                                (plan.preEqBandsDb[b] + userEqDb).coerceIn(-15.0f, 15.0f)
                            } else {
                                0.0f
                            }
                            if (b == 0) preEqBand0Written = bandGain
                            preEq.setBand(
                                b,
                                DynamicsProcessing.EqBand(dpWantEnabled, cutoff, bandGain),
                            )
                        }
                        dpLocal.setPreEqAllChannelsTo(preEq)

                        val mbc = DynamicsProcessing.Mbc(true, dpWantEnabled, HorusGenesisDpPlanner.BAND_COUNT)
                        for (b in 0 until HorusGenesisDpPlanner.BAND_COUNT) {
                            val mb = plan.mbcBands[b]
                            mbc.setBand(
                                b,
                                DynamicsProcessing.MbcBand(
                                    dpWantEnabled,
                                    mb.cutoffHz,
                                    mb.attackMs,
                                    mb.releaseMs,
                                    mb.ratio,
                                    mb.thresholdDb,
                                    mb.kneeWidthDb,
                                    mb.noiseGateThresholdDb,
                                    mb.expanderRatio,
                                    if (dpWantEnabled) mb.preGainDb else 0.0f,
                                    if (dpWantEnabled) mb.postGainDb else 0.0f,
                                ),
                            )
                        }
                        dpLocal.setMbcAllChannelsTo(mbc)

                        val postEq = DynamicsProcessing.Eq(true, dpWantEnabled, HorusGenesisDpPlanner.BAND_COUNT)
                        for (b in 0 until HorusGenesisDpPlanner.BAND_COUNT) {
                            postEq.setBand(
                                b,
                                DynamicsProcessing.EqBand(
                                    dpWantEnabled,
                                    HorusGenesisDpPlanner.BAND_CUTOFFS_HZ[b],
                                    if (dpWantEnabled) plan.postEqBandsDb[b] else 0.0f,
                                ),
                            )
                        }
                        dpLocal.setPostEqAllChannelsTo(postEq)

                        val lim = plan.limiter
                        dpLocal.setLimiterAllChannelsTo(
                            DynamicsProcessing.Limiter(
                                true,
                                dpWantEnabled,
                                0,
                                lim.attackMs,
                                lim.releaseMs,
                                lim.ratio,
                                lim.thresholdDbfs,
                                if (dpWantEnabled) lim.postGainDb else 0.0f,
                            ),
                        )
                        lastGenesisHash = genHash
                        lastKnownGoodGenesisConfig = planCfg
                        runCatching {
                            android.util.Log.i(
                                "HorusBoost",
                                "LIVE_HOT_APPLY sid=${sessionId.id} prevTier=$prevTierName newTier=${genesisCfg.engineMode.name} " +
                                    "route=${planCfg.routeProfile.name} inputGainDb=${"%.1f".format(inGain)} " +
                                    "preEqBand0Db=${"%.1f".format(preEqBand0Written)} bassDb=${planCfg.bassBoostStrength} " +
                                    "eqHash=$eqHash reappliedLive=true",
                            )
                        }
                    }

                    // Gate 1 (AUD-03): Truthful Session-0 contention detection (never mask external booster conflict as DISABLED)
                    val dpHasCtrl = runCatching { dpLocal.hasControl() }.getOrDefault(false)
                    if (dpWantEnabled && !dpHasCtrl) {
                        anyFailed = true
                        runCatching {
                            android.util.Log.w(
                                "HorusBoost",
                                "GENESIS_DP_CONTROL_CONFLICT sid=${sessionId.id} hasControl=false (external booster or OEM effect holds Session 0)",
                            )
                        }
                    }
                    if (lastDpEnabled != dpWantEnabled) {
                        val res = dpLocal.setEnabled(dpWantEnabled)
                        if (dpWantEnabled && res == AudioEffect.SUCCESS && dpLocal.enabled) {
                            lastDpEnabled = true
                            anyEnabled = true
                        } else if (!dpWantEnabled && res == AudioEffect.SUCCESS) {
                            lastDpEnabled = false
                        } else {
                            anyFailed = true
                        }
                    } else if (dpWantEnabled && dpLocal.enabled) {
                        anyEnabled = true
                    }

                    val inGainRb = runCatching { dpLocal.getInputGainByChannelIndex(0) }.getOrNull() ?: plan.inputGainDb
                    val preEqRbAvg = runCatching {
                        val eq = dpLocal.getPreEqByChannelIndex(0)
                        (0 until HorusGenesisDpPlanner.BAND_COUNT).map { eq.getBand(it).gain }.average().toFloat()
                    }.getOrNull() ?: plan.preEqBandsDb.average().toFloat()
                    val mbcRbTotal = runCatching {
                        val m = dpLocal.getMbcByChannelIndex(0)
                        (0 until HorusGenesisDpPlanner.BAND_COUNT).map { m.getBand(it).preGain + m.getBand(it).postGain }.average().toFloat()
                    }.getOrNull() ?: plan.mbcBands.map { it.preGainDb + it.postGainDb }.average().toFloat()
                    val postEqRbAvg = runCatching {
                        val peq = dpLocal.getPostEqByChannelIndex(0)
                        (0 until HorusGenesisDpPlanner.BAND_COUNT).map { peq.getBand(it).gain }.average().toFloat()
                    }.getOrNull() ?: plan.postEqBandsDb.average().toFloat()
                    val limPostRb = runCatching { dpLocal.getLimiterByChannelIndex(0).postGain }.getOrNull() ?: plan.limiter.postGainDb
                    val totalCumulativeRb = if (dpWantEnabled && !params.muted) {
                        (inGainRb + preEqRbAvg + mbcRbTotal + postEqRbAvg + limPostRb).coerceIn(-15.0f, 86.0f)
                    } else {
                        0.0f
                    }
                    AndroidLoudnessEnhancerFactory.lastGenesisInGainReadbackDb = inGainRb
                    AndroidLoudnessEnhancerFactory.lastGenesisLimPostReadbackDb = limPostRb
                    AndroidLoudnessEnhancerFactory.lastGenesisTotalCumulativeDb = totalCumulativeRb
                    AndroidLoudnessEnhancerFactory.lastGenesisRequestedCumulativeDb = if (dpWantEnabled && !params.muted) plan.totalCumulativeDriveDb else 0.0f
                    AndroidLoudnessEnhancerFactory.lastGenesisStageBreakdown =
                        "In+${"%.1f".format(inGainRb)} | Pre+${"%.1f".format(preEqRbAvg)} | MBC+${"%.1f".format(mbcRbTotal)} | Post+${"%.1f".format(postEqRbAvg)} | Lim+${"%.1f".format(limPostRb)}"
                    lastReadBackMb = (totalCumulativeRb * 100.0f).roundToInt()
                    lastVendorClamped = false
                    runCatching {
                        android.util.Log.i(
                            "HorusBoost",
                            "GENESIS_DP_APPLIED sid=${sessionId.id} profile=${planCfg.routeProfile.name} " +
                                "route=${AndroidLoudnessEnhancerFactory.genesisActiveRouteLabel} " +
                                "codec=${AndroidLoudnessEnhancerFactory.genesisActiveCodecLabel} " +
                                "dolbyDetected=${plan.dolbyTrimApplied} " +
                                "totalCumDb=${"%.1f".format(totalCumulativeRb)} " +
                                "stages=[${AndroidLoudnessEnhancerFactory.lastGenesisStageBreakdown}] " +
                                "preamp=${"%.1f".format(planCfg.preampDb)} bass=${planCfg.bassBoostStrength} " +
                                "enabled=${dpLocal.enabled} hasControl=${dpLocal.hasControl()}",
                        )
                    }
                }.onFailure { t ->
                    anyFailed = true
                    // Gate B Transactional Rollback: revert to last known-good Genesis config on any HAL exception
                    lastKnownGoodGenesisConfig?.let { rollbackCfg ->
                        AndroidLoudnessEnhancerFactory.genesisMasteringConfig = rollbackCfg
                        lastGenesisHash = Int.MIN_VALUE
                    }
                    HorusLog.log("HorusLoudness", "GENESIS_DP apply failed sid=${sessionId.id} (rolled back): ${t.javaClass.simpleName}: ${t.message}")
                    runCatching { android.util.Log.w("HorusBoost", "GENESIS_DP_APPLY_FAILED_ROLLBACK sid=${sessionId.id} err=${t.javaClass.simpleName}: ${t.message}") }
                }
            } else {
                runCatching {
                val dpCfg = runCatching { dpLocal.config }.getOrNull()
                val actualPreEqBands = dpCfg?.preEqBandCount ?: HorusMultiStageDspMapper.DP_EQ_BAND_COUNT
                val actualMbcBands = dpCfg?.mbcBandCount ?: HorusMultiStageDspMapper.DP_MBC_BAND_COUNT
                val actualPostEqBands = if (dpCfg?.isPostEqInUse == true) dpCfg.postEqBandCount else 0

                if (lastDpInputGainDb != stages.dpInputGainDb) {
                    dpLocal.setInputGainAllChannelsTo(stages.dpInputGainDb)
                    lastDpInputGainDb = stages.dpInputGainDb
                }

                // Zero Post-EQ explicitly whenever running non-Genesis mode on a Post-EQ-capable DP
                if (actualPostEqBands > 0) {
                    val zeroPostEq = DynamicsProcessing.Eq(true, false, actualPostEqBands)
                    for (b in 0 until actualPostEqBands) {
                        val cutoff = HorusGenesisDpPlanner.BAND_CUTOFFS_HZ.getOrElse(b) { 20000.0f }
                        zeroPostEq.setBand(b, DynamicsProcessing.EqBand(false, cutoff, 0.0f))
                    }
                    dpLocal.setPostEqAllChannelsTo(zeroPostEq)
                }

                val useDpPreEq = HorusMultiStageDspMapper.hasActiveEq(params) || params.nightModeEnabled || params.bassStrength > 0
                val preEqHash = (if (useDpPreEq) 1 else 0) * 31 + params.bassStrength * 17 + tenBands.contentHashCode() + actualPreEqBands * 7
                var preEqBand0Written = 0.0f
                if (preEqHash != lastDpPreEqHash) {
                    val bassFrac = (params.bassStrength.coerceIn(0, 1000) / 1000.0f)
                    val preEq = DynamicsProcessing.Eq(true, useDpPreEq, actualPreEqBands)
                    for (i in 0 until actualPreEqBands) {
                        val cutoff = if (actualPreEqBands == HorusGenesisDpPlanner.BAND_COUNT) {
                            HorusGenesisDpPlanner.BAND_CUTOFFS_HZ[i]
                        } else {
                            HorusDspMath.PLATFORM_EQ_CUTOFF_HZ.getOrElse(i) { 16000.0f }
                        }
                        val bassLift = when (i) { 0 -> 8.0f * bassFrac; 1 -> 6.0f * bassFrac; 2 -> 3.0f * bassFrac; else -> 0f }
                        val eqVal = if (actualPreEqBands == tenBands.size) tenBands[i] else HorusMultiStageDspMapper.interpolateBandGainDb(cutoff, tenBands)
                        val bandGain = if (useDpPreEq) (eqVal + bassLift).coerceIn(-15.0f, 15.0f) else 0.0f
                        if (i == 0) preEqBand0Written = bandGain
                        preEq.setBand(i, DynamicsProcessing.EqBand(useDpPreEq, cutoff, bandGain))
                    }
                    dpLocal.setPreEqAllChannelsTo(preEq)
                    lastDpPreEqHash = preEqHash
                }

                val mbcInUse = params.nightModeEnabled || (params.boostEnabled && params.targetGainDb > 0.1f)
                val stageProfile = HorusExtremeBoostCurve.resolveDynamicsStageProfile(params.targetGainDb)
                val mbcKey = (if (mbcInUse) 4 else 0) + (if (params.nightModeEnabled) 1 else 0) + stageProfile.zone.ordinal * 8 + actualMbcBands * 31
                if (mbcKey != lastDpMbcStateKey) {
                    val mbc = DynamicsProcessing.Mbc(true, mbcInUse, actualMbcBands)
                    for (b in 0 until actualMbcBands) {
                        val cutoff = if (actualMbcBands == HorusGenesisDpPlanner.BAND_COUNT) {
                            HorusGenesisDpPlanner.BAND_CUTOFFS_HZ[b]
                        } else {
                            HorusMultiStageDspMapper.mbcCutoffHz(b)
                        }
                        val band = if (params.nightModeEnabled) {
                            DynamicsProcessing.MbcBand(
                                true,
                                cutoff,
                                8.0f,
                                180.0f,
                                6.0f,
                                -32.0f,
                                8.0f,
                                -75.0f,
                                1.0f,
                                0.0f,
                                4.0f,
                            )
                        } else {
                            DynamicsProcessing.MbcBand(
                                mbcInUse,
                                cutoff,
                                stageProfile.mbcAttackMs,
                                stageProfile.mbcReleaseMs,
                                stageProfile.mbcRatio,
                                stageProfile.mbcThresholdDb,
                                6.0f,
                                -85.0f,
                                1.0f,
                                0.0f,
                                if (mbcInUse) stageProfile.mbcPostGainDb else 0.0f,
                            )
                        }
                        mbc.setBand(b, band)
                    }
                    dpLocal.setMbcAllChannelsTo(mbc)
                    lastDpMbcStateKey = mbcKey
                }

                val limiterZoneKey = stageProfile.zone.ordinal
                if (!lastDpLimiterConfigured || lastDpLimiterZoneKey != limiterZoneKey) {
                    val limiter = DynamicsProcessing.Limiter(
                        true,
                        stageProfile.limiterEnabled,
                        0,
                        stageProfile.limiterAttackMs,
                        stageProfile.limiterReleaseMs,
                        stageProfile.limiterRatio,
                        stageProfile.limiterThresholdDbfs,
                        stageProfile.limiterPostGainDb,
                    )
                    dpLocal.setLimiterAllChannelsTo(limiter)
                    lastDpLimiterConfigured = true
                    lastDpLimiterZoneKey = limiterZoneKey
                }

                if (lastDpEnabled != stages.dpEnabled) {
                    val res = dpLocal.setEnabled(stages.dpEnabled)
                    if (stages.dpEnabled && res == AudioEffect.SUCCESS && dpLocal.enabled) {
                        lastDpEnabled = true
                        anyEnabled = true
                    } else if (!stages.dpEnabled && res == AudioEffect.SUCCESS) {
                        lastDpEnabled = false
                    } else {
                        anyFailed = true
                    }
                } else if (stages.dpEnabled && dpLocal.enabled) {
                    anyEnabled = true
                }
                val cleanRb = if (stages.dpEnabled && !params.muted) stages.dpInputGainDb else 0.0f
                AndroidLoudnessEnhancerFactory.lastGenesisInGainReadbackDb = cleanRb
                AndroidLoudnessEnhancerFactory.lastGenesisLimPostReadbackDb = 0.0f
                AndroidLoudnessEnhancerFactory.lastGenesisTotalCumulativeDb = cleanRb
                AndroidLoudnessEnhancerFactory.lastGenesisRequestedCumulativeDb = cleanRb
                AndroidLoudnessEnhancerFactory.lastGenesisStageBreakdown =
                    "CleanIn+${"%.1f".format(cleanRb)} | PreEQ=${if (useDpPreEq) "ON" else "OFF"} | PostEQ=0.0"
                lastReadBackMb = (cleanRb * 100.0f).roundToInt()
                runCatching {
                    android.util.Log.i(
                        "HorusBoost",
                        "LIVE_HOT_APPLY sid=${sessionId.id} prevTier=$prevTierName newTier=${genesisCfg.engineMode.name} " +
                            "route=${genesisCfg.routeProfile.name} inputGainDb=${"%.1f".format(stages.dpInputGainDb)} " +
                            "preEqBand0Db=${"%.1f".format(preEqBand0Written)} bassDb=${params.bassStrength} " +
                            "eqHash=${tenBands.contentHashCode()} reappliedLive=true",
                    )
                }
            }.onFailure { t ->
                anyFailed = true
                HorusLog.log("HorusLoudness", "DP apply failed sid=${sessionId.id}: ${t.javaClass.simpleName}: ${t.message}")
            }
            }
        }

        // Stage 2: LoudnessEnhancer (API 34+ primary / Extreme Direct up to 6000 mB / Unleashed Overdrive)
        if (leLocal != null) {
            runCatching {
                val targetLeMb = overdrivePlan?.loudnessEnhancerMb ?: stages.loudnessEnhancerMb
                val targetLeEnabled = overdrivePlan?.leEnabled ?: stages.leEnabled
                var appliedMb = targetLeMb
                if (appliedMb != lastLeMb) {
                    val directOk = runCatching { leLocal.setTargetGain(appliedMb) }.isSuccess
                    if (!directOk && appliedMb > 0) {
                        var lo = 0
                        var hi = appliedMb
                        var best = 0
                        while (lo <= hi) {
                            val mid = lo + (hi - lo) / 2
                            if (runCatching { leLocal.setTargetGain(mid) }.isSuccess) {
                                best = mid
                                lo = mid + 100
                            } else {
                                hi = mid - 100
                            }
                        }
                        appliedMb = best
                        runCatching { leLocal.setTargetGain(appliedMb) }
                    }
                    lastLeMb = appliedMb
                    val readBackMb = runCatching { leLocal.targetGain.toInt() }.getOrNull()
                    val clamped = readBackMb != null && readBackMb + 50 < targetLeMb
                    lastReadBackMb = readBackMb ?: appliedMb
                    lastVendorClamped = clamped
                    runCatching {
                        android.util.Log.i(
                            "HorusBoost",
                            "LIVE_HOT_APPLY sid=${sessionId.id} prevTier=$powerTier newTier=${AndroidLoudnessEnhancerFactory.genesisMasteringConfig.engineMode.name} " +
                                "route=${AndroidLoudnessEnhancerFactory.genesisMasteringConfig.routeProfile.name} " +
                                "inputGainDb=${"%.1f".format(appliedMb / 100.0f)} preEqBand0Db=0.0 bassDb=${params.bassStrength} " +
                                "eqHash=${tenBands.contentHashCode()} reappliedLive=true readBackMb=$readBackMb clamped=$clamped",
                        )
                    }
                }
                if (lastLeEnabled != targetLeEnabled) {
                    val res = leLocal.setEnabled(targetLeEnabled)
                    if (targetLeEnabled && res == AudioEffect.SUCCESS && leLocal.enabled) {
                        lastLeEnabled = true
                        anyEnabled = true
                    } else if (!targetLeEnabled && res == AudioEffect.SUCCESS) {
                        lastLeEnabled = false
                    } else if (targetLeEnabled) {
                        anyFailed = true
                    }
                } else if (targetLeEnabled && leLocal.enabled) {
                    anyEnabled = true
                }
                if (targetLeEnabled && runCatching { leLocal.enabled }.getOrDefault(false)) {
                    activeEffects++
                }
            }.onFailure { t ->
                anyFailed = true
                HorusLog.log("HorusLoudness", "LE apply failed sid=${sessionId.id}: ${t.javaClass.simpleName}: ${t.message}")
            }
        }

        // Stage 3 (UNLEASHED_OVERDRIVE only): Equalizer all-band +1500 mB & optional BassBoost
        if (eqLocal != null && overdrivePlan != null && powerTier == HorusBoostPowerTier.UNLEASHED_OVERDRIVE) {
            runCatching {
                val bandCount = eqLocal.numberOfBands.toInt()
                val range = eqLocal.bandLevelRange
                val eqLevel = overdrivePlan.eqAllBandGainMb.coerceIn(range[0].toInt(), range[1].toInt()).toShort()
                for (b in 0 until bandCount) {
                    eqLocal.setBandLevel(b.toShort(), eqLevel)
                }
                val res = eqLocal.setEnabled(overdrivePlan.eqEnabled)
                val readBackBand0 = if (bandCount > 0) runCatching { eqLocal.getBandLevel(0).toInt() }.getOrDefault(0) else 0
                val eqIsOn = runCatching { eqLocal.enabled }.getOrDefault(false)
                lastEqEnabled = eqIsOn
                lastAppliedEqAllBandMb = if (eqIsOn) readBackBand0 else 0
                if (overdrivePlan.eqEnabled && res == AudioEffect.SUCCESS && eqIsOn) {
                    anyEnabled = true
                    activeEffects++
                }
                runCatching {
                    android.util.Log.i(
                        "HorusBoost",
                        "UNLEASHED_EQ sid=${sessionId.id} bands=$bandCount maxRangeMb=${range[1]} reqMb=$eqLevel readBackBand0Mb=$readBackBand0 res=$res enabled=$eqIsOn hasControl=${eqLocal.hasControl()}",
                    )
                }
            }.onFailure { t ->
                runCatching { android.util.Log.w("HorusBoost", "UNLEASHED_EQ_APPLY_FAILED sid=${sessionId.id} err=${t.javaClass.simpleName}: ${t.message}") }
            }
        } else {
            lastAppliedEqAllBandMb = 0
        }
        if (bassLocal != null && overdrivePlan != null && powerTier == HorusBoostPowerTier.UNLEASHED_OVERDRIVE) {
            runCatching {
                if (overdrivePlan.bassEnabled) {
                    bassLocal.setStrength(overdrivePlan.bassStrength)
                }
                val res = bassLocal.setEnabled(overdrivePlan.bassEnabled)
                val bassIsOn = runCatching { bassLocal.enabled }.getOrDefault(false)
                lastBassEnabled = bassIsOn
                if (overdrivePlan.bassEnabled && res == AudioEffect.SUCCESS && bassIsOn) {
                    anyEnabled = true
                    activeEffects++
                }
                runCatching {
                    android.util.Log.i(
                        "HorusBoost",
                        "UNLEASHED_BASS sid=${sessionId.id} reqStrength=${overdrivePlan.bassStrength} res=$res enabled=$bassIsOn hasControl=${bassLocal.hasControl()}",
                    )
                }
            }.onFailure { t ->
                runCatching { android.util.Log.w("HorusBoost", "UNLEASHED_BASS_APPLY_FAILED sid=${sessionId.id} err=${t.javaClass.simpleName}: ${t.message}") }
            }
        }
        if (dpLocal != null && runCatching { dpLocal.enabled }.getOrDefault(false)) {
            activeEffects++
        }
        lastActiveEffectCount = activeEffects

        // Stage 3a: Equalizer (non-Unleashed fallback ONLY when DynamicsProcessing is absent)
        if (eqLocal != null && !(overdrivePlan != null && powerTier == HorusBoostPowerTier.UNLEASHED_OVERDRIVE)) {
            runCatching {
                val eqHash = tenBands.contentHashCode()
                if (stages.eqEnabled && eqHash != lastEqHash) {
                    val count = eqLocal.numberOfBands.toInt().coerceAtLeast(0)
                    val range = eqLocal.bandLevelRange
                    val minMb = range.getOrNull(0)?.toInt() ?: -1500
                    val maxMb = range.getOrNull(1)?.toInt() ?: 1500
                    for (b in 0 until count) {
                        val centerHz = eqLocal.getCenterFreq(b.toShort()) / 1000.0f
                        val gainDb = HorusMultiStageDspMapper.interpolateBandGainDb(centerHz, tenBands)
                        val mb = (gainDb * 100.0f).roundToInt().coerceIn(minMb, maxMb).toShort()
                        eqLocal.setBandLevel(b.toShort(), mb)
                    }
                    lastEqHash = eqHash
                }
                if (lastEqEnabled != stages.eqEnabled) {
                    val res = eqLocal.setEnabled(stages.eqEnabled)
                    if (stages.eqEnabled && res == AudioEffect.SUCCESS && eqLocal.enabled) {
                        lastEqEnabled = true
                        anyEnabled = true
                    } else if (!stages.eqEnabled && res == AudioEffect.SUCCESS) {
                        lastEqEnabled = false
                    }
                } else if (stages.eqEnabled && eqLocal.enabled) {
                    anyEnabled = true
                }
            }.onFailure { t ->
                HorusLog.log("HorusLoudness", "EQ apply failed sid=${sessionId.id}: ${t.message}")
            }
        }

        // Stage 3b: BassBoost (non-Unleashed fallback ONLY when DynamicsProcessing is absent)
        if (bassLocal != null && !(overdrivePlan != null && powerTier == HorusBoostPowerTier.UNLEASHED_OVERDRIVE)) {
            runCatching {
                if (stages.bassEnabled && lastBassStrength != stages.bassStrength) {
                    bassLocal.setStrength(stages.bassStrength)
                    lastBassStrength = stages.bassStrength
                }
                if (lastBassEnabled != stages.bassEnabled) {
                    val res = bassLocal.setEnabled(stages.bassEnabled)
                    if (stages.bassEnabled && res == AudioEffect.SUCCESS && bassLocal.enabled) {
                        lastBassEnabled = true
                        anyEnabled = true
                    } else if (!stages.bassEnabled && res == AudioEffect.SUCCESS) {
                        lastBassEnabled = false
                    }
                } else if (stages.bassEnabled && bassLocal.enabled) {
                    anyEnabled = true
                }
            }.onFailure { t ->
                HorusLog.log("HorusLoudness", "BassBoost apply failed sid=${sessionId.id}: ${t.message}")
            }
        }

        val wantAny = params.muted || stages.dpEnabled || stages.leEnabled || stages.eqEnabled || stages.bassEnabled
        if (returnUpdateStatus) {
            val res = if (anyFailed && !anyEnabled) AudioEffectStatus.UPDATE_FAILED else AudioEffectStatus.UPDATED
            logBoostApply(stages, dpLocal != null, leLocal != null, res)
            return res
        }
        val ctrlNow = hasControl()
        val finalStatus = when {
            !wantAny -> AudioEffectStatus.DISABLED
            anyEnabled && !ctrlNow -> AudioEffectStatus.CONTROL_NOT_GRANTED
            anyEnabled -> AudioEffectStatus.ENABLED
            anyFailed -> AudioEffectStatus.CONTROL_NOT_GRANTED
            else -> AudioEffectStatus.DISABLED
        }
        logBoostApply(stages, dpLocal != null, leLocal != null, finalStatus)
        return finalStatus
    }

    private fun logBoostApply(
        stages: HorusMultiStageDspMapper.StageGains,
        hasDp: Boolean,
        hasLe: Boolean,
        status: AudioEffectStatus,
    ) {
        val backend = when {
            hasDp -> "DynamicsProcessing"
            hasLe -> "LoudnessEnhancer"
            else -> "NONE"
        }
        val appliedVal = if (hasDp) "${"%.1f".format(stages.dpInputGainDb)}dB" else "${lastLeMb}mB"
        runCatching {
            android.util.Log.i(
                "HorusBoost",
                "APPLY sid=${sessionId.id} backend=$backend enabled=${stages.dpEnabled || stages.leEnabled} " +
                    "applied=$appliedVal hasControl=${hasControl()} status=$status",
            )
        }
    }

    override fun hasControl(): Boolean {
        if (released) return false
        val leCtrl = runCatching { enhancer?.hasControl() == true }.getOrDefault(false)
        val dpCtrl = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { dp?.hasControl() == true }.getOrDefault(false)
        } else false
        val eqCtrl = runCatching { equalizer?.hasControl() == true }.getOrDefault(false)
        return leCtrl || dpCtrl || eqCtrl
    }

    override fun readBackTargetGainMillibels(): Int? = if (released) null else lastReadBackMb

    override fun isVendorClamped(): Boolean = !released && lastVendorClamped

    override fun activeEffectCount(): Int = if (released) 0 else lastActiveEffectCount

    override fun appliedEqAllBandGainMb(): Int = if (released) 0 else lastAppliedEqAllBandMb

    override fun release(): AudioEffectStatus = synchronized(effectLock) {
        if (released) return AudioEffectStatus.RELEASED
        released = true
        runCatching { enhancer?.setControlStatusListener(null); enhancer?.enabled = false; enhancer?.release() }
        runCatching { equalizer?.setControlStatusListener(null); equalizer?.enabled = false; equalizer?.release() }
        runCatching { bassBoost?.setControlStatusListener(null); bassBoost?.enabled = false; bassBoost?.release() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { dp?.setControlStatusListener(null); dp?.enabled = false; dp?.release() }
        }
        runCatching { android.util.Log.i("HorusLoudness", "RELEASED_STACK sid=${sessionId.id}") }
        return AudioEffectStatus.RELEASED
    }
}

enum class SessionZeroBackendMode {
    AUTO,
    DYNAMICS_PROCESSING,
    LOUDNESS_ENHANCER,
}

class AndroidLoudnessEnhancerFactory : HorusAudioEffectFactory {
    companion object {
        // R12-BOOST-LIVE-FIX: Modest positive priority (never Int.MAX_VALUE) to hold control cleanly
        // against default priority-0 effects while remaining strictly single-effect per session.
        const val DEFAULT_DP_PRIORITY: Int = 10

        @Volatile
        var preferredBackendMode: SessionZeroBackendMode = SessionZeroBackendMode.AUTO

        @Volatile
        var activePowerTier: HorusBoostPowerTier = HorusBoostPowerTier.CLEAN_STUDIO

        @Volatile
        var unleashedBassOverdriveEnabled: Boolean = false

        @Volatile
        var lastRequestedBoostIndex: Int = 0

        @Volatile
        var lastProbedHalMaxGainMb: Int? = null

        @Volatile
        var genesisMasteringConfig: HorusGenesisMasteringConfig = HorusGenesisMasteringConfig()

        @Volatile
        var genesisVocalProbability: Float = 0.0f

        @Volatile
        var genesisActiveCodecLabel: String = "UNKNOWN"

        @Volatile
        var genesisActiveRouteLabel: String = "Phone Speaker"

        @Volatile
        var lastGenesisInGainReadbackDb: Float? = null

        @Volatile
        var lastGenesisLimPostReadbackDb: Float? = null

        @Volatile
        var lastGenesisTotalCumulativeDb: Float? = null

        @Volatile
        var lastGenesisRequestedCumulativeDb: Float = 0.0f

        @Volatile
        var lastGenesisStageBreakdown: String = ""

        @Volatile
        var lastGenesisDolbyDetected: Boolean = false

        @Volatile
        var suppressSessionZeroForOwnedPcm: Boolean = false

        /**
         * Read-only Dolby Atmos (`DAP`) detection via public `AudioEffect.queryEffects()`.
         * Never disables or fights Dolby — used strictly to apply Dolby-coexistence PreEQ trim.
         */
        fun detectDolbyAtmosEffect(): Boolean = runCatching {
            val descriptors = AudioEffect.queryEffects() ?: return false
            descriptors.any { d ->
                val name = d.name?.lowercase().orEmpty()
                val impl = d.implementor?.lowercase().orEmpty()
                name.contains("dap") || name.contains("dolby") || impl.contains("dolby")
            }
        }.getOrDefault(false)

        /**
         * Probes the true platform HAL maximum target gain for LoudnessEnhancer in 100 mB steps
         * up to [maxProbeMb] (default 6000 mB / +60 dB) and restores [restoreMb] cleanly.
         */
        fun probeLoudnessEnhancerHalCeiling(
            enhancer: LoudnessEnhancer,
            maxProbeMb: Int = HorusMultiStageDspMapper.UNLEASHED_MAX_PROBE_MB,
            stepMb: Int = 100,
            restoreMb: Int = 0,
        ): Int {
            var maxReadBack = 0
            var probe = 3000
            while (probe <= maxProbeMb) {
                val ok = runCatching {
                    enhancer.setTargetGain(probe)
                    enhancer.targetGain.toInt()
                }.getOrNull()
                if (ok != null && ok > maxReadBack) {
                    maxReadBack = ok
                } else if (ok == null) {
                    break
                }
                probe += stepMb
            }
            runCatching { enhancer.setTargetGain(restoreMb) }
            lastProbedHalMaxGainMb = maxReadBack
            runCatching {
                android.util.Log.i("HorusBoost", "HAL_CEILING_PROBE maxProbeMb=$maxProbeMb maxReadBackMb=$maxReadBack")
            }
            return maxReadBack
        }

        /**
         * Phase 0.1 (C3) + Phase 2 clean-room policy:
         * On Android 14+ (API >= 34, e.g., HyperOS 3.0 / Redmi Note 13 Pro), AUTO prefers ONE single
         * LoudnessEnhancer(0) (0..3000 mB with getTargetGain() read-back) because AOSP LoudnessEnhancer
         * runs insert-first in AudioFlinger's MIXER thread without Android 14+ DynamicsProcessing
         * offload/attenuation quirks. API 28..33 keeps DynamicsProcessing primary.
         */
        fun shouldPreferLoudnessEnhancerInAuto(apiLevel: Int): Boolean =
            apiLevel >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    }

    override fun createForSession(
        sessionId: AudioSessionId,
        onControlLost: (AudioSessionId) -> Unit,
    ): Result<HorusEffectHandle> {
        if (!sessionId.isValidNonZero) {
            return Result.failure(IllegalArgumentException("Session ID must be nonzero (${sessionId.id})"))
        }
        return createMultiStageStack(
            sessionId = sessionId,
            backendType = AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER,
            onControlLost = onControlLost,
        )
    }

    override fun createVerifiedGlobalSessionZero(
        onControlLost: (AudioSessionId) -> Unit,
    ): Result<HorusEffectHandle> {
        return createMultiStageStack(
            sessionId = AudioSessionId(0),
            backendType = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
            onControlLost = onControlLost,
        )
    }

    /**
     * R12-Fix1 Single-Effect Session Allocation (eliminates 6-effect Session 0 stacking):
     * - Primary Mode (API 28+): Creates ONE single DynamicsProcessing (10-band Pre-EQ + 3-band MBC + Limiter).
     *   If it succeeds and holds control, NO LoudnessEnhancer/Equalizer/BassBoost are created alongside it.
     * - OEM Fallback Mode (Vivo/OnePlus or DP creation/control failure): Releases DP cleanly and falls back
     *   to ONE single LoudnessEnhancer so gain is never stacked across two competing engines.
     */
    private fun createMultiStageStack(
        sessionId: AudioSessionId,
        backendType: AudioEffectBackend,
        onControlLost: (AudioSessionId) -> Unit,
    ): Result<HorusEffectHandle> {
        val sid = sessionId.id
        var dp: DynamicsProcessing? = null
        var le: LoudnessEnhancer? = null
        var primaryError: Throwable? = null

        val mode = preferredBackendMode
        val genesisMode = genesisMasteringConfig.engineMode
        val wantGenesisDp = genesisMode == HorusMasteringEngineMode.GENESIS_DP &&
            mode != SessionZeroBackendMode.LOUDNESS_ENHANCER &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        val preferLeOnApi34Plus = !wantGenesisDp && (
            genesisMode == HorusMasteringEngineMode.DIRECT_LE ||
                (mode == SessionZeroBackendMode.AUTO && shouldPreferLoudnessEnhancerInAuto(Build.VERSION.SDK_INT))
            )
        val tryDp = (wantGenesisDp || (!preferLeOnApi34Plus && mode != SessionZeroBackendMode.LOUDNESS_ENHANCER)) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        if (tryDp) {
            if (wantGenesisDp) {
                lastGenesisDolbyDetected = detectDolbyAtmosEffect()
                val genesisPriorities = intArrayOf(Int.MAX_VALUE, 100, 0)
                var usedPriority = 0
                for (prio in genesisPriorities) {
                    val candidate = runCatching {
                        val cfg = DynamicsProcessing.Config.Builder(
                            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                            2,
                            true,
                            HorusGenesisDpPlanner.BAND_COUNT,
                            true,
                            HorusGenesisDpPlanner.BAND_COUNT,
                            true,
                            HorusGenesisDpPlanner.BAND_COUNT,
                            true,
                        ).build()
                        DynamicsProcessing(prio, sid, cfg)
                    }.onFailure { err ->
                        primaryError = err
                        runCatching { android.util.Log.w("HorusBoost", "GENESIS_DP_CREATE_FAILED sid=$sid prio=$prio err=${err.javaClass.simpleName}: ${err.message}") }
                    }.getOrNull()
                    if (candidate != null) {
                        dp = candidate
                        usedPriority = prio
                        break
                    }
                }
                if (dp != null) {
                    val dpHasCtrl = runCatching { dp.hasControl() }.getOrDefault(false)
                    runCatching {
                        android.util.Log.i(
                            "HorusBoost",
                            "GENESIS_DP_CREATED sid=$sid prio=$usedPriority dolbyDetected=$lastGenesisDolbyDetected hasControl=$dpHasCtrl",
                        )
                    }
                    if (!dpHasCtrl) {
                        runCatching { android.util.Log.w("HorusBoost", "GENESIS_DP_NO_CONTROL sid=$sid fallback=LoudnessEnhancer") }
                        runCatching { dp.release() }
                        dp = null
                    }
                }
            } else {
                dp = runCatching {
                    val cfg = DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        2,
                        true,
                        HorusMultiStageDspMapper.DP_EQ_BAND_COUNT,
                        true,
                        HorusMultiStageDspMapper.DP_MBC_BAND_COUNT,
                        false,
                        0,
                        true,
                    ).build()
                    DynamicsProcessing(DEFAULT_DP_PRIORITY, sid, cfg)
                }.onFailure { err ->
                    primaryError = err
                    HorusLog.log("HorusEffectFactory", "DP_CREATE_FAILED sid=$sid err=${err.javaClass.simpleName}: ${err.message}")
                    runCatching { android.util.Log.w("HorusBoost", "DP_CREATE_FAILED sid=$sid err=${err.javaClass.simpleName}: ${err.message}") }
                }.getOrNull()

                if (dp != null) {
                    val dpHasCtrl = runCatching { dp.hasControl() }.getOrDefault(false)
                    if (!dpHasCtrl && mode == SessionZeroBackendMode.AUTO) {
                        HorusLog.log("HorusEffectFactory", "DP_NO_CONTROL sid=$sid — releasing DP and falling back to single LoudnessEnhancer")
                        runCatching { android.util.Log.w("HorusBoost", "DP_NO_CONTROL sid=$sid fallback=LoudnessEnhancer") }
                        runCatching { dp.release() }
                        dp = null
                    }
                }
            }
        }

        // Only allocate single LoudnessEnhancer when DynamicsProcessing is unavailable, lacks control, or user selected LE
        if (dp == null && mode != SessionZeroBackendMode.DYNAMICS_PROCESSING) {
            le = runCatching { LoudnessEnhancer(sid) }
                .onFailure { err ->
                    primaryError = primaryError ?: err
                    HorusLog.log("HorusEffectFactory", "LE_FALLBACK_CREATE_FAILED sid=$sid err=${err.javaClass.simpleName}: ${err.message}")
                    runCatching { android.util.Log.w("HorusBoost", "LE_FALLBACK_CREATE_FAILED sid=$sid err=${err.javaClass.simpleName}: ${err.message}") }
                }
                .getOrNull()
        }

        if (dp == null && le == null) {
            val err = primaryError ?: UnsupportedOperationException("No AudioEffect supported on session $sid")
            HorusLog.log("HorusEffectFactory", "Single-engine create failed sid=$sid: ${err.javaClass.simpleName}: ${err.message}")
            return Result.failure(err)
        }

        // Probe real HAL ceiling once on LoudnessEnhancer when Extreme Direct or Unleashed Overdrive is active
        if (le != null && (activePowerTier == HorusBoostPowerTier.EXTREME_DIRECT || activePowerTier == HorusBoostPowerTier.UNLEASHED_OVERDRIVE) && lastProbedHalMaxGainMb == null) {
            probeLoudnessEnhancerHalCeiling(le, restoreMb = 0)
        }

        // UNLEASHED_OVERDRIVE explicit user opt-in: attach Equalizer (priority 100, fallback 0) + optional BassBoost
        var eq: Equalizer? = null
        var bass: BassBoost? = null
        if (dp == null && le != null && activePowerTier == HorusBoostPowerTier.UNLEASHED_OVERDRIVE) {
            var eqPriorityUsed = HorusMultiStageDspMapper.UNLEASHED_EQ_PRIORITY
            eq = runCatching { Equalizer(HorusMultiStageDspMapper.UNLEASHED_EQ_PRIORITY, sid) }
                .onFailure { err ->
                    runCatching { android.util.Log.w("HorusBoost", "UNLEASHED_EQ_CREATE_P100_FAILED sid=$sid err=${err.javaClass.simpleName}: ${err.message} — retrying priority=0") }
                }
                .getOrNull()
            if (eq == null) {
                eqPriorityUsed = 0
                eq = runCatching { Equalizer(0, sid) }
                    .onFailure { err ->
                        runCatching { android.util.Log.w("HorusBoost", "UNLEASHED_EQ_CREATE_P0_FAILED sid=$sid err=${err.javaClass.simpleName}: ${err.message}") }
                    }
                    .getOrNull()
            }
            if (eq != null) {
                val range = runCatching { eq.bandLevelRange }.getOrNull()
                runCatching {
                    android.util.Log.i(
                        "HorusBoost",
                        "UNLEASHED_EQ_CREATED sid=$sid priority=$eqPriorityUsed bands=${runCatching { eq.numberOfBands }.getOrDefault(0)} " +
                            "rangeMb=[${range?.getOrNull(0)},${range?.getOrNull(1)}] hasControl=${runCatching { eq.hasControl() }.getOrDefault(false)}",
                    )
                }
            }
            if (unleashedBassOverdriveEnabled) {
                bass = runCatching { BassBoost(HorusMultiStageDspMapper.UNLEASHED_EQ_PRIORITY, sid) }
                    .getOrNull()
                    ?: runCatching { BassBoost(0, sid) }
                        .onFailure { err ->
                            runCatching { android.util.Log.w("HorusBoost", "UNLEASHED_BASS_CREATE_FAILED sid=$sid err=${err.javaClass.simpleName}: ${err.message}") }
                        }
                        .getOrNull()
            }
        }

        runCatching {
            android.util.Log.i(
                "HorusBoost",
                "CREATED_ENGINE_STACK sid=$sid tier=$activePowerTier mode=$mode dp=${dp != null} le=${le != null} eq=${eq != null} bass=${bass != null} halMaxMb=$lastProbedHalMaxGainMb",
            )
        }
        return Result.success(
            HorusMultiStageEffectHandle(
                sessionId = sessionId,
                dp = dp,
                enhancer = le,
                equalizer = eq,
                bassBoost = bass,
                onControlLost = onControlLost,
                backendType = backendType,
            ),
        )
    }
}

/**
 * WP-02.01B Dual-Engine Android adapter implementing [OemDualEngineFactory].
 * - Verified against compileSdk 35 android.jar via javap.
 * - Normal priority 0 (never Int.MAX_VALUE).
 * - Attaches BOTH OnControlStatusChangeListener and OnEnableStatusChangeListener.
 * - Keeps DynamicsProcessing and LoudnessEnhancer strictly exclusive per session.
 * - Profile A (Baseline) vs Profile B (Experimental Limiter) differ ONLY in limiter stage.
 * - Structured logging under tag "HorusOemAudio" without private paths, MACs, or raw audio.
 */
class AndroidOemDualEngineFactory : OemDualEngineFactory {

    override fun createDynamicsProcessing(
        sessionId: Int,
        priority: Int,
        profile: ExperimentalLimiterProfile,
        limiterConfig: ExperimentalLimiterConfig?,
        onControlLost: (Int) -> Unit,
        onEnableChanged: (Int, Boolean) -> Unit,
    ): Result<OemSingleEngineHandle> {
        if (sessionId <= 0) {
            return Result.failure(IllegalArgumentException("Session ID must be positive non-zero ($sessionId)"))
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return Result.failure(UnsupportedOperationException("DynamicsProcessing requires API 28+"))
        }
        val includeLimiter = profile == ExperimentalLimiterProfile.PROFILE_B_EXPERIMENTAL_LIMITER
        val validatedLimiter = if (includeLimiter) {
            val cfg = (limiterConfig ?: ExperimentalLimiterConfig()).validate()
            if (cfg.isFailure) return Result.failure(cfg.exceptionOrNull()!!)
            cfg.getOrThrow()
        } else {
            null
        }

        return runCatching {
            val builder = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2,
                false,
                0,
                false,
                0,
                false,
                0,
                includeLimiter,
            )
            if (includeLimiter && validatedLimiter != null) {
                val limiter = DynamicsProcessing.Limiter(
                    true,
                    true,
                    validatedLimiter.linkGroup,
                    validatedLimiter.attackTimeMs,
                    validatedLimiter.releaseTimeMs,
                    validatedLimiter.ratio,
                    validatedLimiter.thresholdDb,
                    validatedLimiter.postGainDb,
                )
                builder.setLimiterAllChannelsTo(limiter)
            }
            val dp = DynamicsProcessing(priority, sessionId, builder.build())
            OemDynamicsProcessingHandle(
                sessionId = sessionId,
                requestedPriority = priority,
                profile = profile,
                limiterConfig = validatedLimiter,
                dp = dp,
                onControlLost = onControlLost,
                onEnableChanged = onEnableChanged,
            )
        }.onFailure { err ->
            HorusLog.log("HorusOemAudio", "DP_CREATE_FAILED sid=$sessionId profile=${profile.name} err=${err.javaClass.simpleName}")
        }
    }

    override fun createLoudnessEnhancer(
        sessionId: Int,
        onControlLost: (Int) -> Unit,
        onEnableChanged: (Int, Boolean) -> Unit,
    ): Result<OemSingleEngineHandle> {
        if (sessionId <= 0) {
            return Result.failure(IllegalArgumentException("Session ID must be positive non-zero ($sessionId)"))
        }
        return runCatching {
            val enhancer = LoudnessEnhancer(sessionId)
            OemLoudnessEnhancerHandle(
                sessionId = sessionId,
                enhancer = enhancer,
                onControlLost = onControlLost,
                onEnableChanged = onEnableChanged,
            )
        }.onFailure { err ->
            HorusLog.log("HorusOemAudio", "LE_CREATE_FAILED sid=$sessionId err=${err.javaClass.simpleName}")
        }
    }
}

private class OemDynamicsProcessingHandle(
    override val sessionId: Int,
    override val requestedPriority: Int,
    override val profile: ExperimentalLimiterProfile,
    override val limiterConfig: ExperimentalLimiterConfig?,
    private val dp: DynamicsProcessing,
    private val onControlLost: (Int) -> Unit,
    private val onEnableChanged: (Int, Boolean) -> Unit,
) : OemSingleEngineHandle {
    override val engineKind: OemEffectEngineKind = OemEffectEngineKind.DYNAMICS_PROCESSING
    override val engineClassName: String = DynamicsProcessing::class.java.name
    @Volatile private var released = false

    init {
        runCatching {
            dp.setControlStatusListener { _, controlGranted ->
                HorusLog.log("HorusOemAudio", "DP_CONTROL sid=$sessionId granted=$controlGranted")
                if (!controlGranted) onControlLost(sessionId)
            }
        }
        runCatching {
            dp.setEnableStatusListener { _, enabled ->
                HorusLog.log("HorusOemAudio", "DP_ENABLE_CHANGED sid=$sessionId enabled=$enabled")
                onEnableChanged(sessionId, enabled)
            }
        }
    }

    override fun applyGainDb(gainDb: Float, enabled: Boolean): OemEngineApplyResult {
        if (released) {
            return OemEngineApplyResult(false, false, false, AudioEffect.ERROR_INVALID_OPERATION, "RELEASED", "Handle released")
        }
        val cappedDb = HorusBoostPolicy.clampGainDbFor(
            requestedDb = gainDb,
            tier = BoostPolicyTier.DEFAULT_SAFE,
            backend = AudioEffectBackend.ANDROID_DYNAMICS_PROCESSING,
        ).db
        val targetEnabled = enabled && cappedDb > 0.05f
        return runCatching {
            dp.setInputGainAllChannelsTo(if (targetEnabled) cappedDb else 0.0f)
            val enableRes = dp.setEnabled(targetEnabled)
            val actualEnabled = runCatching { dp.enabled }.getOrDefault(false)
            val ctrl = runCatching { dp.hasControl() }.getOrDefault(false)
            val applied = enableRes == AudioEffect.SUCCESS && actualEnabled == targetEnabled
            val cfgDesc = "DynamicsProcessing(gainDb=${"%.2f".format(if (targetEnabled) cappedDb else 0.0f)},profile=${profile.name},limiter=${limiterConfig?.summary() ?: "OFF"})"
            HorusLog.log("HorusOemAudio", "DP_APPLY sid=$sessionId res=$enableRes ctrl=$ctrl enabled=$actualEnabled $cfgDesc")
            OemEngineApplyResult(
                applied = applied,
                hasControl = ctrl,
                isEnabled = actualEnabled,
                enableCallResult = enableRes,
                appliedConfiguration = cfgDesc,
                errorReason = if (applied) null else "setEnabled($targetEnabled) returned $enableRes (enabled=$actualEnabled, ctrl=$ctrl)",
            )
        }.getOrElse { err ->
            HorusLog.log("HorusOemAudio", "DP_APPLY_FAILED sid=$sessionId err=${err.javaClass.simpleName}")
            OemEngineApplyResult(false, hasControl(), isEnabled(), AudioEffect.ERROR, "FAILED", err.message ?: err.javaClass.simpleName)
        }
    }

    override fun hasControl(): Boolean = if (released) false else runCatching { dp.hasControl() }.getOrDefault(false)
    override fun isEnabled(): Boolean = if (released) false else runCatching { dp.enabled }.getOrDefault(false)
    override fun isReleased(): Boolean = released

    override fun release() {
        if (released) return
        released = true
        runCatching { dp.setControlStatusListener(null) }
        runCatching { dp.setEnableStatusListener(null) }
        runCatching { dp.enabled = false }
        runCatching { dp.release() }
        HorusLog.log("HorusOemAudio", "DP_RELEASED sid=$sessionId profile=${profile.name}")
    }
}

private class OemLoudnessEnhancerHandle(
    override val sessionId: Int,
    private val enhancer: LoudnessEnhancer,
    private val onControlLost: (Int) -> Unit,
    private val onEnableChanged: (Int, Boolean) -> Unit,
) : OemSingleEngineHandle {
    override val engineKind: OemEffectEngineKind = OemEffectEngineKind.LOUDNESS_ENHANCER
    override val engineClassName: String = LoudnessEnhancer::class.java.name
    override val requestedPriority: Int = OemEngineTelemetry.DEFAULT_EFFECT_PRIORITY
    override val profile: ExperimentalLimiterProfile = ExperimentalLimiterProfile.PROFILE_A_BASELINE
    override val limiterConfig: ExperimentalLimiterConfig? = null
    @Volatile private var released = false

    init {
        runCatching {
            enhancer.setControlStatusListener { _, controlGranted ->
                HorusLog.log("HorusOemAudio", "LE_CONTROL sid=$sessionId granted=$controlGranted")
                if (!controlGranted) onControlLost(sessionId)
            }
        }
        runCatching {
            enhancer.setEnableStatusListener { _, enabled ->
                HorusLog.log("HorusOemAudio", "LE_ENABLE_CHANGED sid=$sessionId enabled=$enabled")
                onEnableChanged(sessionId, enabled)
            }
        }
    }

    override fun applyGainDb(gainDb: Float, enabled: Boolean): OemEngineApplyResult {
        if (released) {
            return OemEngineApplyResult(false, false, false, AudioEffect.ERROR_INVALID_OPERATION, "RELEASED", "Handle released")
        }
        val cappedMb = HorusBoostPolicy.dbToMillibelsFor(
            requestedDb = gainDb,
            tier = BoostPolicyTier.DEFAULT_SAFE,
            backend = AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER,
        ).millibels
        val targetEnabled = enabled && cappedMb > 0
        return runCatching {
            enhancer.setTargetGain(if (targetEnabled) cappedMb else 0)
            val enableRes = enhancer.setEnabled(targetEnabled)
            val actualEnabled = runCatching { enhancer.enabled }.getOrDefault(false)
            val ctrl = runCatching { enhancer.hasControl() }.getOrDefault(false)
            val applied = enableRes == AudioEffect.SUCCESS && actualEnabled == targetEnabled
            val cfgDesc = "LoudnessEnhancer(targetMb=${if (targetEnabled) cappedMb else 0})"
            HorusLog.log("HorusOemAudio", "LE_APPLY sid=$sessionId res=$enableRes ctrl=$ctrl enabled=$actualEnabled $cfgDesc")
            OemEngineApplyResult(
                applied = applied,
                hasControl = ctrl,
                isEnabled = actualEnabled,
                enableCallResult = enableRes,
                appliedConfiguration = cfgDesc,
                errorReason = if (applied) null else "setEnabled($targetEnabled) returned $enableRes (enabled=$actualEnabled, ctrl=$ctrl)",
            )
        }.getOrElse { err ->
            HorusLog.log("HorusOemAudio", "LE_APPLY_FAILED sid=$sessionId err=${err.javaClass.simpleName}")
            OemEngineApplyResult(false, hasControl(), isEnabled(), AudioEffect.ERROR, "FAILED", err.message ?: err.javaClass.simpleName)
        }
    }

    override fun hasControl(): Boolean = if (released) false else runCatching { enhancer.hasControl() }.getOrDefault(false)
    override fun isEnabled(): Boolean = if (released) false else runCatching { enhancer.enabled }.getOrDefault(false)
    override fun isReleased(): Boolean = released

    override fun release() {
        if (released) return
        released = true
        runCatching { enhancer.setControlStatusListener(null) }
        runCatching { enhancer.setEnableStatusListener(null) }
        runCatching { enhancer.enabled = false }
        runCatching { enhancer.release() }
        HorusLog.log("HorusOemAudio", "LE_RELEASED sid=$sessionId")
    }
}
