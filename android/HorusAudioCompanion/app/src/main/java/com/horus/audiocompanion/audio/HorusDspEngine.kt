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

enum class HorusDspPreset(
    val displayName: String,
    val bandsDb: FloatArray, // 10-band centers: 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz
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
    BASS_ENHANCED(
        "Controlled Bass",
        floatArrayOf(3.0f, 4.0f, 3.0f, 1.0f, -0.5f, 0.0f, 0.0f, 0.5f, 0.5f, 0.0f),
        0.0f,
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
    val appliedInputGainDb: Float,
    val headroomMarginDb: Float,
    val limiterThresholdDb: Float?,
    val limiterActive: Boolean,
    val eqActive: Boolean,
    val backendType: DspBackendType,
    val engineBackendLabel: String,
    val lastError: String? = null,
    val acousticSplStatus: String = "Not Measured (No calibrated coupler)",
)

object HorusDspMath {
    val BAND_FREQUENCIES_HZ = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

    // Geometric upper cutoff edges for Android DynamicsProcessing.EqBand (sqrt(f_i * f_{i+1}), last = 20 kHz)
    val PLATFORM_EQ_CUTOFF_HZ = floatArrayOf(44f, 88f, 177f, 354f, 707f, 1414f, 2828f, 5657f, 11314f, 20000f)

    const val PLATFORM_LIMITER_THRESHOLD_DB = -1.0f
    const val LIMITER_ATTACK_MS = 5.0f
    const val LIMITER_RELEASE_MS = 120.0f
    const val MAX_CONFIGURABLE_GAIN_DB = 120.0f
    const val MIN_EQ_BAND_DB = -24.0f
    const val MAX_EQ_BAND_DB = 24.0f

    fun clampDigitalGainDb(gainDb: Float): Float {
        require(gainDb.isFinite()) { "Digital gain must be finite" }
        return gainDb.coerceIn(0.0f, MAX_CONFIGURABLE_GAIN_DB)
    }

    fun peakingBiquad(freqHz: Double, gainDb: Double, q: Double = 1.41, sampleRate: Double = 48000.0): BiquadCoeffs {
        require(freqHz.isFinite() && freqHz in 20.0..(sampleRate * 0.475)) { "Invalid frequency: $freqHz" }
        require(gainDb.isFinite() && gainDb in -24.0..24.0) { "Invalid gain: $gainDb" }
        require(q.isFinite() && q in 0.1..24.0) { "Invalid Q: $q" }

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

    fun highPassBiquad(freqHz: Double = 28.0, q: Double = 0.707, sampleRate: Double = 48000.0): BiquadCoeffs {
        require(freqHz.isFinite() && freqHz in 10.0..(sampleRate * 0.475))
        require(q.isFinite() && q in 0.1..24.0)
        val w0 = 2.0 * PI * freqHz / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val b0 = (1.0 + cosW0) / 2.0
        val b1 = -(1.0 + cosW0)
        val b2 = b0
        val a0 = 1.0 + alpha
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha
        return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    fun lowShelfBiquad(freqHz: Double = 80.0, gainDb: Double, q: Double = 0.707, sampleRate: Double = 48000.0): BiquadCoeffs {
        require(freqHz.isFinite() && freqHz in 20.0..(sampleRate * 0.475)) { "Invalid frequency: $freqHz" }
        require(gainDb.isFinite() && gainDb in -24.0..24.0) { "Invalid gain: $gainDb" }
        require(q.isFinite() && q in 0.1..24.0) { "Invalid Q: $q" }

        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freqHz / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val twoSqrtAAlpha = 2.0 * kotlin.math.sqrt(a) * alpha

        val b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
        val b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
        val b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
        val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
        val a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
        val a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha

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
        require(baseBandsDb.size == BAND_FREQUENCIES_HZ.size) { "Expected 10 EQ bands" }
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
        for (i in out.indices) {
            out[i] = out[i].coerceIn(MIN_EQ_BAND_DB, MAX_EQ_BAND_DB)
        }
        return out
    }

    /**
     * Auto-Preamp / headroom compensation: -max(0f, maxPositiveGainDb).
     */
    fun computeAutoPreampDb(bandsDb: FloatArray): Float {
        var maxPositive = 0.0f
        for (g in bandsDb) {
            require(g.isFinite()) { "EQ band gain must be finite" }
            if (g > maxPositive) maxPositive = g
        }
        return -maxPositive
    }

    /**
     * Computes EQ-only negative preamp so EQ peaks never exceed -headroomDb before applying
     * intentional digital boost into the limiter.
     */
    fun computeEqSafePreampDb(bandsDb: FloatArray, headroomDb: Float = 1.0f): Pair<Float, Float> {
        require(headroomDb.isFinite() && headroomDb >= 0f) { "Headroom must be non-negative finite" }
        val summedPeak = computeSummedEqPeakDb(bandsDb)
        val eqPreamp = if (summedPeak > 0f) -(summedPeak + headroomDb) else 0.0f
        return summedPeak to eqPreamp
    }

    /**
     * Kept for strict zero-boost unity-ceiling calculations (e.g., Equalizer APO without limiter).
     */
    fun computeSafePreampDb(bandsDb: FloatArray, requestedDigitalGainDb: Float, headroomDb: Float = 1.0f): Pair<Float, Float> {
        val summedPeak = computeSummedEqPeakDb(bandsDb)
        val totalPositive = max(0.0f, summedPeak + requestedDigitalGainDb)
        val preamp = if (totalPositive > 0f) -(totalPositive + headroomDb) else 0.0f
        return summedPeak to preamp
    }
}

class HorusDspEngine(private var audioSessionId: Int = 0) {
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var activeSessionId: Int = 0

    fun setAudioSessionId(sessionId: Int) {
        if (audioSessionId != sessionId) {
            release()
            audioSessionId = sessionId
        }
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
        val (summedPeakDb, eqPreampDb) = HorusDspMath.computeEqSafePreampDb(bands, headroomMarginDb)
        val appliedInputGainDb = eqPreampDb + gain
        var lastError: String? = null

        if (audioSessionId > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                // Reuse existing DynamicsProcessing instance on the same session to avoid audible pops
                val existingDp = dynamicsProcessing
                val dp = if (existingDp != null && activeSessionId == audioSessionId) {
                    existingDp
                } else {
                    release()
                    val config = DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        2, // Stereo (A2DP earbuds)
                        true,
                        10,
                        false,
                        0,
                        false,
                        0,
                        true,
                    ).build()
                    DynamicsProcessing(0, audioSessionId, config).also {
                        dynamicsProcessing = it
                        activeSessionId = audioSessionId
                    }
                }

                dp.setInputGainAllChannelsTo(appliedInputGainDb)

                val eq = DynamicsProcessing.Eq(true, true, 10)
                for (i in 0 until 10) {
                    eq.setBand(
                        i,
                        DynamicsProcessing.EqBand(true, HorusDspMath.PLATFORM_EQ_CUTOFF_HZ[i], bands[i]),
                    )
                }
                dp.setPreEqAllChannelsTo(eq)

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
                val dpVerified = dp.hasControl() && dp.enabled
                if (!dpVerified) {
                    lastError = "DynamicsProcessing created without active control (hasControl=${dp.hasControl()}, enabled=${dp.enabled})"
                    release()
                } else {
                    return DspAppliedConfig(
                        presetName = preset.displayName,
                        adaptiveRulesEnabled = adaptiveRules,
                        digitalGainDb = gain,
                        summedEqPeakDb = summedPeakDb,
                        effectivePreampDb = eqPreampDb,
                        appliedInputGainDb = appliedInputGainDb,
                        headroomMarginDb = headroomMarginDb,
                        limiterThresholdDb = HorusDspMath.PLATFORM_LIMITER_THRESHOLD_DB,
                        limiterActive = true,
                        eqActive = true,
                        backendType = DspBackendType.PLATFORM_DYNAMICS,
                        engineBackendLabel = "Platform DynamicsProcessing Stereo (Session $audioSessionId)",
                    )
                }
            } catch (e: Exception) {
                lastError = "DynamicsProcessing failed: ${e.javaClass.simpleName}: ${e.message}"
                release()
            }
        }

        if (audioSessionId > 0) {
            try {
                val existingLe = loudnessEnhancer
                val le = if (existingLe != null && activeSessionId == audioSessionId) {
                    existingLe
                } else {
                    release()
                    LoudnessEnhancer(audioSessionId).also {
                        loudnessEnhancer = it
                        activeSessionId = audioSessionId
                    }
                }
                le.setTargetGain((gain * 100f).toInt())
                val wantEnabled = gain > 0f
                le.enabled = wantEnabled
                val leVerified = le.hasControl() && (!wantEnabled || le.enabled)
                if (!leVerified) {
                    lastError = listOfNotNull(
                        lastError,
                        "LoudnessEnhancer control not granted (hasControl=${le.hasControl()}, enabled=${le.enabled})",
                    ).joinToString(" | ")
                    release()
                } else {
                    return DspAppliedConfig(
                        presetName = preset.displayName,
                        adaptiveRulesEnabled = adaptiveRules,
                        digitalGainDb = gain,
                        summedEqPeakDb = summedPeakDb,
                        effectivePreampDb = 0.0f,
                        appliedInputGainDb = if (wantEnabled) gain else 0.0f,
                        headroomMarginDb = 0.0f,
                        limiterThresholdDb = null,
                        limiterActive = false,
                        eqActive = false,
                        backendType = DspBackendType.LOUDNESS_ONLY,
                        engineBackendLabel = "LoudnessEnhancer Only (No EQ / No Limiter)",
                        lastError = lastError,
                    )
                }
            } catch (e: Exception) {
                lastError = listOfNotNull(lastError, "LoudnessEnhancer failed: ${e.javaClass.simpleName}: ${e.message}")
                    .joinToString(" | ")
                release()
            }
        }

        return DspAppliedConfig(
            presetName = preset.displayName,
            adaptiveRulesEnabled = adaptiveRules,
            digitalGainDb = gain,
            summedEqPeakDb = summedPeakDb,
            effectivePreampDb = eqPreampDb,
            appliedInputGainDb = 0.0f,
            headroomMarginDb = headroomMarginDb,
            limiterThresholdDb = null,
            limiterActive = false,
            eqActive = false,
            backendType = DspBackendType.UNAVAILABLE,
            engineBackendLabel = "Unavailable (Start PCM Playback for real AudioSession)",
            lastError = lastError,
        )
    }

    fun release() {
        try {
            dynamicsProcessing?.release()
        } catch (_: Exception) {
        }
        dynamicsProcessing = null
        try {
            loudnessEnhancer?.release()
        } catch (_: Exception) {
        }
        loudnessEnhancer = null
        activeSessionId = 0
    }
}
