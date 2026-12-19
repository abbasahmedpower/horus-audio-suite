package com.horus.audiocompanion.audio.boost

import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import com.horus.audiocompanion.audio.HorusDspMath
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
    private var released = false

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

    data class StageGains(
        val dpInputGainDb: Float,
        val loudnessEnhancerMb: Int,
        val dpEnabled: Boolean,
        val leEnabled: Boolean,
        val eqEnabled: Boolean,
        val bassEnabled: Boolean,
        val bassStrength: Short,
    )

    fun computeStageGains(
        params: HorusExternalDspParams,
        hasDp: Boolean,
        hasLe: Boolean,
        hasEq: Boolean,
        hasBass: Boolean,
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

        val (dpBoostDb, leBoostDb) = when {
            hasDp && hasLe && totalBoostDb > 0.1f -> {
                val dpPart = (totalBoostDb * 0.40f).coerceIn(0.0f, 48.0f)
                val lePart = (totalBoostDb - dpPart).coerceIn(0.0f, 72.0f)
                dpPart to lePart
            }
            hasDp -> totalBoostDb.coerceIn(0.0f, 48.0f) to 0.0f
            hasLe -> 0.0f to totalBoostDb.coerceIn(0.0f, HorusBoostPolicy.HARD_CEILING_DB)
            else -> 0.0f to 0.0f
        }

        val dpActive = hasDp && (
            dpBoostDb > 0.05f || params.nightModeEnabled || abs(preamp) > 0.05f ||
                hasActiveEq(params) || params.bassStrength > 0
            )
        val leMb = (leBoostDb * 100.0f).roundToInt()
        val leActive = hasLe && leMb > 0
        val eqActive = hasEq && (hasActiveEq(params) || params.nightModeEnabled || totalBoostDb > 0.05f)
        val bassClamped = params.bassStrength.coerceIn(0, 1000).toShort()
        val bassActive = hasBass && bassClamped > 0

        return StageGains(
            dpInputGainDb = (preamp + dpBoostDb).coerceIn(-48.0f, 48.0f),
            loudnessEnhancerMb = leMb,
            dpEnabled = dpActive,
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
    private var released = false
    private var currentParams = HorusExternalDspParams()

    init {
        val listener = AudioEffect.OnControlStatusChangeListener { _, controlGranted ->
            if (!controlGranted) {
                HorusLog.log("HorusLoudness", "Control lost on sid=${sessionId.id}")
                onControlLost(sessionId)
            }
        }
        runCatching { enhancer?.setControlStatusListener(listener) }
        runCatching { equalizer?.setControlStatusListener(listener) }
        runCatching { bassBoost?.setControlStatusListener(listener) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { dp?.setControlStatusListener(listener) }
        }
    }

    override fun setTargetGainMillibels(mb: Int): AudioEffectStatus {
        if (released) return AudioEffectStatus.RELEASED
        val cappedDb = HorusBoostPolicy.clampGainDbFor(
            requestedDb = mb / 100.0f,
            tier = BoostPolicyTier.LAB,
            backend = backendType,
        ).db
        currentParams = currentParams.copy(targetGainDb = cappedDb)
        return applyInternal(currentParams, returnUpdateStatus = true)
    }

    override fun setEnabled(enabled: Boolean): AudioEffectStatus {
        if (released) return AudioEffectStatus.RELEASED
        currentParams = currentParams.copy(boostEnabled = enabled)
        return applyInternal(currentParams, returnUpdateStatus = false)
    }

    override fun applyDspParams(params: HorusExternalDspParams): AudioEffectStatus {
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
        )
        val tenBands = HorusMultiStageDspMapper.effectiveTenBandsDb(params)

        var anyEnabled = false
        var anyFailed = false

        // Stage 1: DynamicsProcessing (inputGain + 3-band MBC + -1.0 dB Limiter)
        if (dpLocal != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                dpLocal.setInputGainAllChannelsTo(stages.dpInputGainDb)

                // Pre-EQ handles EQ/BassBoost if system Equalizer is absent or lacks control
                val eqHasControl = eqLocal != null && runCatching { eqLocal.hasControl() }.getOrDefault(false)
                val useDpPreEq = !eqHasControl && (
                    HorusMultiStageDspMapper.hasActiveEq(params) || params.nightModeEnabled || params.bassStrength > 0
                    )
                val bassFrac = (params.bassStrength.coerceIn(0, 1000) / 1000.0f)
                val preEq = DynamicsProcessing.Eq(useDpPreEq, useDpPreEq, 10)
                for (i in 0 until 10) {
                    val bassLift = when (i) { 0 -> 8.0f * bassFrac; 1 -> 6.0f * bassFrac; 2 -> 3.0f * bassFrac; else -> 0f }
                    val bandGain = (tenBands[i] + bassLift).coerceIn(-15.0f, 15.0f)
                    preEq.setBand(
                        i,
                        DynamicsProcessing.EqBand(
                            useDpPreEq,
                            HorusDspMath.PLATFORM_EQ_CUTOFF_HZ[i],
                            if (useDpPreEq) bandGain else 0.0f,
                        ),
                    )
                }
                dpLocal.setPreEqAllChannelsTo(preEq)

                val mbcInUse = params.nightModeEnabled || (params.boostEnabled && params.targetGainDb > 0.1f)
                val mbc = DynamicsProcessing.Mbc(mbcInUse, mbcInUse, 3)
                for (b in 0 until 3) {
                    val band = if (params.nightModeEnabled) {
                        DynamicsProcessing.MbcBand(
                            true,
                            HorusMultiStageDspMapper.mbcCutoffHz(b),
                            8.0f,
                            180.0f,
                            6.0f,
                            -32.0f,
                            8.0f,
                            -75.0f,
                            1.0f,
                            0.0f,
                            8.0f,
                        )
                    } else {
                        DynamicsProcessing.MbcBand(
                            mbcInUse,
                            HorusMultiStageDspMapper.mbcCutoffHz(b),
                            10.0f,
                            120.0f,
                            2.5f,
                            -18.0f,
                            6.0f,
                            -85.0f,
                            1.0f,
                            0.0f,
                            2.5f,
                        )
                    }
                    mbc.setBand(b, band)
                }
                dpLocal.setMbcAllChannelsTo(mbc)

                val limiter = DynamicsProcessing.Limiter(
                    true,
                    true,
                    0,
                    1.0f,
                    60.0f,
                    10.0f,
                    -1.0f,
                    0.0f,
                )
                dpLocal.setLimiterAllChannelsTo(limiter)
                val res = dpLocal.setEnabled(stages.dpEnabled)
                if (stages.dpEnabled && res == AudioEffect.SUCCESS && dpLocal.enabled) {
                    anyEnabled = true
                }
            }.onFailure { t ->
                anyFailed = true
                HorusLog.log("HorusLoudness", "DP apply failed sid=${sessionId.id}: ${t.message}")
            }
        }

        // Stage 2: LoudnessEnhancer (with automatic HAL ceiling binary-search fallback)
        if (leLocal != null) {
            runCatching {
                var appliedMb = stages.loudnessEnhancerMb
                val directOk = runCatching { leLocal.setTargetGain(appliedMb) }.isSuccess
                if (!directOk && appliedMb > 0) {
                    var lo = 0
                    var hi = appliedMb
                    var best = 0
                    while (lo <= hi) {
                        val mid = lo + (hi - lo) / 2
                        if (runCatching { leLocal.setTargetGain(mid) }.isSuccess) {
                            best = mid
                            lo = mid + 50
                        } else {
                            hi = mid - 50
                        }
                    }
                    appliedMb = best
                    runCatching { leLocal.setTargetGain(appliedMb) }
                }
                val res = leLocal.setEnabled(stages.leEnabled)
                if (stages.leEnabled && res == AudioEffect.SUCCESS && leLocal.enabled) {
                    anyEnabled = true
                } else if (stages.leEnabled && (res != AudioEffect.SUCCESS || !leLocal.enabled)) {
                    anyFailed = true
                }
            }.onFailure { t ->
                anyFailed = true
                HorusLog.log("HorusLoudness", "LE apply failed sid=${sessionId.id}: ${t.message}")
            }
        }

        // Stage 3a: Equalizer
        if (eqLocal != null) {
            runCatching {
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
                val res = eqLocal.setEnabled(stages.eqEnabled)
                if (stages.eqEnabled && res == AudioEffect.SUCCESS && eqLocal.enabled) {
                    anyEnabled = true
                }
            }.onFailure { t ->
                HorusLog.log("HorusLoudness", "EQ apply failed sid=${sessionId.id}: ${t.message}")
            }
        }

        // Stage 3b: BassBoost
        if (bassLocal != null) {
            runCatching {
                bassLocal.setStrength(stages.bassStrength)
                val res = bassLocal.setEnabled(stages.bassEnabled)
                if (stages.bassEnabled && res == AudioEffect.SUCCESS && bassLocal.enabled) {
                    anyEnabled = true
                }
            }.onFailure { t ->
                HorusLog.log("HorusLoudness", "BassBoost apply failed sid=${sessionId.id}: ${t.message}")
            }
        }

        val wantAny = params.muted || stages.dpEnabled || stages.leEnabled || stages.eqEnabled || stages.bassEnabled
        if (returnUpdateStatus) {
            return if (anyFailed && !anyEnabled) AudioEffectStatus.UPDATE_FAILED else AudioEffectStatus.UPDATED
        }
        return when {
            !wantAny -> AudioEffectStatus.DISABLED
            anyEnabled -> AudioEffectStatus.ENABLED
            anyFailed -> AudioEffectStatus.CONTROL_NOT_GRANTED
            else -> AudioEffectStatus.DISABLED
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

    override fun release(): AudioEffectStatus {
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

class AndroidLoudnessEnhancerFactory : HorusAudioEffectFactory {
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

    private fun createMultiStageStack(
        sessionId: AudioSessionId,
        backendType: AudioEffectBackend,
        onControlLost: (AudioSessionId) -> Unit,
    ): Result<HorusEffectHandle> {
        val sid = sessionId.id
        var dp: DynamicsProcessing? = null
        var le: LoudnessEnhancer? = null
        var eq: Equalizer? = null
        var bb: BassBoost? = null
        var primaryError: Throwable? = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            dp = runCatching {
                val cfg = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    2,
                    true,
                    10,
                    true,
                    3,
                    false,
                    0,
                    true,
                ).build()
                DynamicsProcessing(0, sid, cfg)
            }.onFailure { primaryError = primaryError ?: it }.getOrNull()
        }
        le = runCatching { LoudnessEnhancer(sid) }
            .onFailure { primaryError = primaryError ?: it }
            .getOrNull()
        eq = runCatching { Equalizer(0, sid) }.getOrNull()
        bb = runCatching { BassBoost(0, sid) }.getOrNull()

        if (dp == null && le == null && eq == null && bb == null) {
            val err = primaryError ?: UnsupportedOperationException("No AudioEffect supported on session $sid")
            HorusLog.log("HorusEffectFactory", "MultiStage create failed sid=$sid: ${err.javaClass.simpleName}: ${err.message}")
            return Result.failure(err)
        }

        runCatching {
            android.util.Log.i(
                "HorusLoudness",
                "CREATED_STACK sid=$sid dp=${dp != null}(ctrl=${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) runCatching { dp?.hasControl() }.getOrNull() else false}) " +
                    "le=${le != null}(ctrl=${runCatching { le?.hasControl() }.getOrNull()}) " +
                    "eq=${eq != null}(bands=${runCatching { eq?.numberOfBands }.getOrNull()}) " +
                    "bb=${bb != null}",
            )
        }
        return Result.success(
            HorusMultiStageEffectHandle(
                sessionId = sessionId,
                dp = dp,
                enhancer = le,
                equalizer = eq,
                bassBoost = bb,
                onControlLost = onControlLost,
                backendType = backendType,
            ),
        )
    }
}
