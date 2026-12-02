package com.horus.audiocompanion.audio

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class HorusDspPreset(
    val displayName: String,
    val bandsDb: FloatArray, // 10-band: 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz
    val defaultBoostDb: Float,
) {
    OPEN_FIT_BALANCED(
        "Open Fit Balanced",
        floatArrayOf(1.0f, 1.5f, 1.0f, 0.5f, 0.0f, 0.0f, -0.5f, 0.0f, 1.0f, 1.0f),
        2.0f,
    ),
    SILICONE_TIPS_SEALED(
        "Silicone Tips Sealed",
        floatArrayOf(-1.0f, 0.0f, 0.5f, 0.0f, 0.0f, 0.5f, -1.0f, 0.0f, 1.5f, 1.5f),
        2.0f,
    ),
    DIGITAL_GAIN_HIGH(
        "High Digital Gain (+8 dB)",
        floatArrayOf(1.5f, 2.0f, 1.5f, 0.5f, 0.0f, 0.5f, 0.0f, 0.5f, 1.5f, 1.5f),
        8.0f,
    ),
    GAMING_FPS(
        "Gaming FPS",
        floatArrayOf(-2.0f, -1.0f, 0.0f, 0.5f, 1.0f, 2.0f, 3.0f, 2.5f, 1.5f, 0.5f),
        4.0f,
    ),
    VOCAL_CLARITY(
        "Vocal Clarity",
        floatArrayOf(-2.5f, -1.5f, -0.5f, 0.5f, 1.5f, 2.5f, 2.0f, 1.0f, 0.5f, 0.0f),
        3.0f,
    ),
}

enum class AudioContentType { MUSIC, SPEECH, GAMING, UNKNOWN }

enum class DspBackendType {
    SOFTWARE_PCM_CHAIN,
    PLATFORM_DYNAMICS,
    LOUDNESS_ONLY,
    UNAVAILABLE,
}

data class BiquadCoeffs(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
)

data class DspAppliedConfig(
    val presetName: String,
    val adaptiveRulesEnabled: Boolean,
    val digitalGainDb: Float,
    val summedEqPeakDb: Float,
    val effectivePreampDb: Float,
    val headroomMarginDb: Float,
    val limiterThresholdDb: Float?,
    val limiterActive: Boolean,
    val eqActive: Boolean,
    val backendType: DspBackendType,
    val engineBackendLabel: String,
    val acousticSplStatus: String = "Not Measured (No calibrated coupler)",
)

/**
 * Pure-logic DSP mathematics:
 * - Validates frequencies, gains, Q, NaN/Infinity.
 * - Sums cascaded RBJ biquad transfer functions across log-spaced frequencies + local refinement.
 * - Computes true negative Preamp accounting for summed EQ peak + requested digital gain + headroom.
 */
object HorusDspMath {
    val BAND_FREQUENCIES_HZ = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    const val PLATFORM_LIMITER_THRESHOLD_DB = -1.0f
    const val LIMITER_ATTACK_MS = 5.0f
    const val LIMITER_RELEASE_MS = 120.0f
    const val MAX_CONFIGURABLE_GAIN_DB = 12.0f

    fun clampDigitalGainDb(gainDb: Float): Float {
        require(!gainDb.isNaN() && !gainDb.isInfinite()) { "Digital gain must be finite" }
        return gainDb.coerceIn(0.0f, MAX_CONFIGURABLE_GAIN_DB)
    }

    fun peakingBiquad(freqHz: Double, gainDb: Double, q: Double = 1.41, sampleRate: Double = 48000.0): BiquadCoeffs {
        require(freqHz.isFinite() && freqHz in 10.0..(sampleRate * 0.48)) { "Invalid frequency: $freqHz" }
        require(gainDb.isFinite() && gainDb in -24.0..24.0) { "Invalid gain: $gainDb" }
        require(q.isFinite() && q in 0.1..20.0) { "Invalid Q: $q" }

        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freqHz / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)

        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cosW0
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha / a

        return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    fun evalMagnitudeDb(coeffs: BiquadCoeffs, freqHz: Double, sampleRate: Double = 48000.0): Double {
        val w = 2.0 * PI * freqHz / sampleRate
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)

        val numRe = coeffs.b0 + coeffs.b1 * cosW + coeffs.b2 * cos2W
        val numIm = -(coeffs.b1 * sinW + coeffs.b2 * sin2W)
        val denRe = 1.0 + coeffs.a1 * cosW + coeffs.a2 * cos2W
        val denIm = -(coeffs.a1 * sinW + coeffs.a2 * sin2W)

        val mag = hypot(numRe, numIm) / max(hypot(denRe, denIm), 1e-12)
        return 20.0 * log10(max(mag, 1e-12))
    }

    fun computeSummedEqPeakDb(bandsDb: FloatArray, q: Double = 1.41, sampleRate: Double = 48000.0): Float {
        require(bandsDb.size == BAND_FREQUENCIES_HZ.size) { "Expected 10 EQ bands" }
        val filters = bandsDb.indices.map { i ->
            peakingBiquad(BAND_FREQUENCIES_HZ[i].toDouble(), bandsDb[i].toDouble(), q, sampleRate)
        }
        val logMin = log10(20.0)
        val logMax = log10(20000.0)
        var maxPeak = Double.NEGATIVE_INFINITY
        var peakFreq = 1000.0

        val points = 300
        for (i in 0 until points) {
            val f = 10.0.pow(logMin + (logMax - logMin) * i / (points - 1))
            val db = filters.sumOf { evalMagnitudeDb(it, f, sampleRate) }
            if (db > maxPeak) {
                maxPeak = db
                peakFreq = f
            }
        }
        // Local refinement around peakFreq
        for (k in -20..20) {
            val f = (peakFreq * (1.0 + k * 0.005)).coerceIn(20.0, sampleRate * 0.48)
            val db = filters.sumOf { evalMagnitudeDb(it, f, sampleRate) }
            if (db > maxPeak) maxPeak = db
        }
        return maxPeak.toFloat()
    }

    /**
     * Rule-based adaptive EQ adjustment (explicitly NOT AI/ML inference).
     */
    fun computeRuleBasedAdaptiveBands(
        baseBandsDb: FloatArray,
        contentType: AudioContentType,
        measuredRmsNormalized: Float,
    ): FloatArray {
        val out = baseBandsDb.copyOf()
        val rms = measuredRmsNormalized.coerceIn(0f, 1f)
        if (rms > 0.75f) {
            for (i in out.indices) {
                if (out[i] > 0f) out[i] *= 0.7f
            }
        }
        when (contentType) {
            AudioContentType.SPEECH -> {
                out[5] += 1.5f
                out[6] += 1.5f
            }
            AudioContentType.GAMING -> {
                out[6] += 1.5f
                out[7] += 1.0f
            }
            else -> Unit
        }
        return out
    }

    fun computeSafePreampDb(bandsDb: FloatArray, requestedDigitalGainDb: Float, headroomDb: Float = 1.0f): Pair<Float, Float> {
        val summedPeak = computeSummedEqPeakDb(bandsDb)
        val totalPositive = max(0.0f, summedPeak + requestedDigitalGainDb)
        val preamp = if (totalPositive > 0f) -(totalPositive + headroomDb) else 0.0f
        return summedPeak to preamp
    }
}

/**
 * Capability-aware platform AudioEffect controller bound to a real AudioSession ID.
 * Never fabricates active EQ or Limiter when falling back to LoudnessEnhancer or Unavailable.
 */
class HorusDspEngine(private var audioSessionId: Int = 0) {
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    fun setAudioSessionId(sessionId: Int) {
        audioSessionId = sessionId
    }

    fun applyConfig(
        preset: HorusDspPreset,
        requestedGainDb: Float,
        adaptiveRules: Boolean,
        contentType: AudioContentType = AudioContentType.MUSIC,
        measuredRms: Float = 0.5f,
        headroomMarginDb: Float = 1.0f,
    ): DspAppliedConfig {
        val gain = HorusDspMath.clampDigitalGainDb(requestedGainDb)
        val bands = if (adaptiveRules) {
            HorusDspMath.computeRuleBasedAdaptiveBands(preset.bandsDb, contentType, measuredRms)
        } else {
            preset.bandsDb.copyOf()
        }
        val (summedPeakDb, preampDb) = HorusDspMath.computeSafePreampDb(bands, gain, headroomMarginDb)

        if (audioSessionId > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                release()
                val config = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    1,
                    true,
                    10,
                    false,
                    0,
                    false,
                    0,
                    true,
                ).build()

                val dp = DynamicsProcessing(0, audioSessionId, config)
                dp.setInputGainAllChannelsTo(preampDb + gain)

                val eq = DynamicsProcessing.Eq(true, true, 10)
                for (i in 0 until 10) {
                    eq.setBand(i, DynamicsProcessing.EqBand(true, HorusDspMath.BAND_FREQUENCIES_HZ[i], bands[i]))
                }
                dp.setPreEqAllChannelsTo(eq)

                // Platform DynamicsProcessing Limiter (not guaranteed hardware brickwall on all OEMs)
                val limiter = DynamicsProcessing.Limiter(
                    true,
                    true,
                    0,
                    HorusDspMath.LIMITER_ATTACK_MS,
                    HorusDspMath.LIMITER_RELEASE_MS,
                    10.0f,
                    HorusDspMath.PLATFORM_LIMITER_THRESHOLD_DB,
                    0.0f,
                )
                dp.setLimiterAllChannelsTo(limiter)
                dp.enabled = true
                dynamicsProcessing = dp

                return DspAppliedConfig(
                    presetName = preset.displayName,
                    adaptiveRulesEnabled = adaptiveRules,
                    digitalGainDb = gain,
                    summedEqPeakDb = summedPeakDb,
                    effectivePreampDb = preampDb,
                    headroomMarginDb = headroomMarginDb,
                    limiterThresholdDb = HorusDspMath.PLATFORM_LIMITER_THRESHOLD_DB,
                    limiterActive = true,
                    eqActive = true,
                    backendType = DspBackendType.PLATFORM_DYNAMICS,
                    engineBackendLabel = "Platform DynamicsProcessing (Session $audioSessionId)",
                )
            } catch (_: Throwable) {
            }
        }

        if (audioSessionId > 0) {
            try {
                release()
                val le = LoudnessEnhancer(audioSessionId)
                le.setTargetGain((gain * 100f).toInt())
                le.enabled = gain > 0f
                loudnessEnhancer = le
                return DspAppliedConfig(
                    presetName = preset.displayName,
                    adaptiveRulesEnabled = adaptiveRules,
                    digitalGainDb = gain,
                    summedEqPeakDb = summedPeakDb,
                    effectivePreampDb = 0.0f,
                    headroomMarginDb = 0.0f,
                    limiterThresholdDb = null,
                    limiterActive = false,
                    eqActive = false,
                    backendType = DspBackendType.LOUDNESS_ONLY,
                    engineBackendLabel = "LoudnessEnhancer Only (No EQ / No Limiter)",
                )
            } catch (_: Throwable) {
            }
        }

        return DspAppliedConfig(
            presetName = preset.displayName,
            adaptiveRulesEnabled = adaptiveRules,
            digitalGainDb = gain,
            summedEqPeakDb = summedPeakDb,
            effectivePreampDb = preampDb,
            headroomMarginDb = headroomMarginDb,
            limiterThresholdDb = null,
            limiterActive = false,
            eqActive = false,
            backendType = DspBackendType.UNAVAILABLE,
            engineBackendLabel = "Unavailable (Start PCM Playback for real AudioSession)",
        )
    }

    fun release() {
        try {
            dynamicsProcessing?.release()
        } catch (_: Throwable) {
        }
        dynamicsProcessing = null
        try {
            loudnessEnhancer?.release()
        } catch (_: Throwable) {
        }
        loudnessEnhancer = null
    }
}
