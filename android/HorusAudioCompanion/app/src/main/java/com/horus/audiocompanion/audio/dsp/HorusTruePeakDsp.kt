package com.horus.audiocompanion.audio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sample-rate-aware ITU-R BS.1770-5 Annex 2 True-Peak Detector & Brickwall Lookahead True-Peak Limiter.
 *
 * Coefficient Provenance:
 * - At 48 kHz: Uses the exact official ITU-R BS.1770-5 Annex 2 Table 1 48-coefficient symmetric FIR
 *   prototype distributed across 4 phases (12 taps/phase = 48 coefficients total; 4x -> 192 kHz;
 *   prototype group delay = 23.5 / 4 = 5.875 input samples = 122.4 us).
 * - At <= 44.1 kHz (e.g., 44.1 kHz): Uses a dedicated 8x Kaiser-windowed sinc polyphase bank
 *   (8 phases x 12 taps/phase = 96 coefficients total; 8x -> 352.8 kHz > 192 kHz BS.1770-5 floor;
 *   beta = 5.0, per-phase DC gain normalized to 1.000000; group delay = 5.5 input samples).
 * - At >= 88.2 kHz (e.g., 96 kHz): Uses a dedicated 4x Kaiser-windowed sinc polyphase bank
 *   (4 phases x 12 taps/phase = 48 coefficients total; 4x -> 384 kHz >= 192 kHz;
 *   beta = 5.0, per-phase DC gain normalized to 1.000000; group delay = 5.5 input samples).
 *
 * Real-Time Safety:
 * - Zero heap allocations after construction (`processSample`, `processStereoFrame` allocate 0 bytes).
 * - Deterministic `reset()` and `flush()` with full state continuity across arbitrary block boundaries.
 */
object HorusTruePeakCoefficients {
    const val TAPS_PER_PHASE = 12

    /**
     * Exact official ITU-R BS.1770-5 Annex 2 Table 1 48-tap symmetric prototype FIR (for 48 kHz -> 192 kHz).
     * Polyphase decomposition: phase p in 0..3 takes h[p], h[p+4], ..., h[p+44] (12 taps per phase).
     */
    val BS1770_5_PROTOTYPE_48 = doubleArrayOf(
        0.0017089843750, -0.0291748046875, -0.0189208984375, -0.0083007812500,
        0.0109863281250,  0.0292968750000,  0.0330810546875,  0.0148925781250,
       -0.0196533203125, -0.0517578125000, -0.0582275390625, -0.0266113281250,
        0.0332031250000,  0.0891113281250,  0.1015625000000,  0.0476074218750,
       -0.0594482421875, -0.1665039062500, -0.2003173828125, -0.1022949218750,
        0.1373291015625,  0.4650878906250,  0.7797851562500,  0.9721679687500,
        0.9721679687500,  0.7797851562500,  0.4650878906250,  0.1373291015625,
       -0.1022949218750, -0.2003173828125, -0.1665039062500, -0.0594482421875,
        0.0476074218750,  0.1015625000000,  0.0891113281250,  0.0332031250000,
       -0.0266113281250, -0.0582275390625, -0.0517578125000, -0.0196533203125,
        0.0148925781250,  0.0330810546875,  0.0292968750000,  0.0109863281250,
       -0.0083007812500, -0.0189208984375, -0.0291748046875,  0.0017089843750,
    )

    val BS1770_5_PHASES_4X: Array<FloatArray> by lazy {
        Array(4) { p ->
            FloatArray(TAPS_PER_PHASE) { k -> BS1770_5_PROTOTYPE_48[k * 4 + p].toFloat() }
        }
    }

    val KAISER_8X_44K: Array<FloatArray> by lazy {
        designKaiserPolyphase(osFactor = 8, tapsPerPhase = TAPS_PER_PHASE, beta = 5.0)
    }

    val KAISER_4X_96K: Array<FloatArray> by lazy {
        designKaiserPolyphase(osFactor = 4, tapsPerPhase = TAPS_PER_PHASE, beta = 5.0)
    }

    private fun besselI0(x: Double): Double {
        var sum = 1.0
        var term = 1.0
        for (k in 1..25) {
            term *= (x * x) / (4.0 * k * k)
            sum += term
            if (term < 1e-15) break
        }
        return sum
    }

    internal fun designKaiserPolyphase(
        osFactor: Int,
        tapsPerPhase: Int = TAPS_PER_PHASE,
        beta: Double = 5.0,
    ): Array<FloatArray> {
        val half = tapsPerPhase / 2.0
        val denom = besselI0(beta)
        return Array(osFactor) { p ->
            val frac = (p + 0.5) / osFactor.toDouble()
            val raw = DoubleArray(tapsPerPhase)
            var sum = 0.0
            for (k in 0 until tapsPerPhase) {
                val x = k - (half - 1.0) - frac
                val sinc = if (abs(x) < 1e-12) 1.0 else sin(PI * x) / (PI * x)
                val r = x / half
                val w = if (abs(r) <= 1.0) besselI0(beta * sqrt(max(0.0, 1.0 - r * r))) / denom else 0.0
                val c = sinc * w
                raw[k] = c
                sum += c
            }
            FloatArray(tapsPerPhase) { k -> (raw[k] / sum).toFloat() }
        }
    }
}

enum class TruePeakFilterProfile(
    val oversampleFactor: Int,
    val totalCoefficients: Int,
    val groupDelaySamples: Float,
    val description: String,
) {
    ITU_BS1770_5_4X_48K(
        oversampleFactor = 4,
        totalCoefficients = 48,
        groupDelaySamples = 5.875f,
        description = "Official ITU-R BS.1770-5 Annex 2 Table 1 (4x -> 192 kHz, 4 phases x 12 taps)",
    ),
    KAISER_8X_44K(
        oversampleFactor = 8,
        totalCoefficients = 96,
        groupDelaySamples = 5.5f,
        description = "Sample-rate dedicated 8x Kaiser-sinc (beta=5.0, 8 phases x 12 taps -> 352.8 kHz > 192 kHz)",
    ),
    KAISER_4X_96K(
        oversampleFactor = 4,
        totalCoefficients = 48,
        groupDelaySamples = 5.5f,
        description = "Sample-rate dedicated 4x Kaiser-sinc (beta=5.0, 4 phases x 12 taps -> 384 kHz >= 192 kHz)",
    ),
}

/**
 * Component 1: Independently testable, zero-allocation stereo True-Peak Detector.
 * Estimates inter-sample peak level without modifying signal gain.
 */
class TruePeakDetector(sampleRate: Int = 48000) {
    var sampleRate: Int = sampleRate.coerceIn(16000, 192000)
        private set

    var activeProfile: TruePeakFilterProfile = selectProfile(this.sampleRate)
        private set

    private var phases: Array<FloatArray> = coefficientsFor(activeProfile)

    // Preallocated per-channel circular 12-tap history buffers (zero heap allocations)
    private val ringL = FloatArray(HorusTruePeakCoefficients.TAPS_PER_PHASE)
    private val ringR = FloatArray(HorusTruePeakCoefficients.TAPS_PER_PHASE)
    private var writeIdx = 0

    var maxTruePeakLinear: Float = 0.0f
        private set

    val maxTruePeakDbTp: Float
        get() = linearToDb(maxTruePeakLinear)

    fun setSampleRate(newSampleRate: Int) {
        val sr = newSampleRate.coerceIn(16000, 192000)
        if (sr != sampleRate) {
            sampleRate = sr
            activeProfile = selectProfile(sr)
            phases = coefficientsFor(activeProfile)
            reset()
        }
    }

    fun reset() {
        ringL.fill(0.0f)
        ringR.fill(0.0f)
        writeIdx = 0
        maxTruePeakLinear = 0.0f
    }

    /**
     * Evaluates one stereo frame across all oversampled FIR phases and returns the stereo-linked
     * linear true-peak estimate for this frame. Zero heap allocations.
     */
    fun processStereoSample(sampleL: Float, sampleR: Float): Float {
        val sL = if (sampleL.isFinite()) sampleL else 0.0f
        val sR = if (sampleR.isFinite()) sampleR else 0.0f

        ringL[writeIdx] = sL
        ringR[writeIdx] = sR

        val taps = HorusTruePeakCoefficients.TAPS_PER_PHASE
        val phaseBank = phases
        val numPhases = phaseBank.size

        // Also include raw sample magnitudes so DC/impulse floor is never below sample peak
        var peak = max(abs(sL), abs(sR))

        for (p in 0 until numPhases) {
            val coeffs = phaseBank[p]
            var accL = 0.0f
            var accR = 0.0f
            var idx = writeIdx
            for (k in 0 until taps) {
                val c = coeffs[k]
                accL += c * ringL[idx]
                accR += c * ringR[idx]
                idx = if (idx == 0) taps - 1 else idx - 1
            }
            val absL = abs(accL)
            val absR = abs(accR)
            if (absL > peak) peak = absL
            if (absR > peak) peak = absR
        }

        writeIdx = (writeIdx + 1) % taps
        if (peak > maxTruePeakLinear) {
            maxTruePeakLinear = peak
        }
        return peak
    }

    /** Measures a mono buffer (replicates to L, 0 on R) and returns peak in dBTP. */
    fun measureMonoDbTp(samples: FloatArray, length: Int = samples.size): Float {
        val limit = length.coerceAtMost(samples.size)
        var peak = 0.0f
        for (i in 0 until limit) {
            val p = processStereoSample(samples[i], 0.0f)
            if (p > peak) peak = p
        }
        return linearToDb(peak)
    }

    /** Measures an interleaved stereo buffer and returns peak in dBTP. */
    fun measureStereoInterleavedDbTp(buffer: FloatArray, length: Int = buffer.size): Float {
        val limit = length.coerceAtMost(buffer.size)
        var peak = 0.0f
        var i = 0
        while (i + 1 < limit) {
            val p = processStereoSample(buffer[i], buffer[i + 1])
            if (p > peak) peak = p
            i += 2
        }
        return linearToDb(peak)
    }

    companion object {
        fun selectProfile(sampleRate: Int): TruePeakFilterProfile = when {
            sampleRate <= 44100 -> TruePeakFilterProfile.KAISER_8X_44K
            sampleRate >= 88200 -> TruePeakFilterProfile.KAISER_4X_96K
            else -> TruePeakFilterProfile.ITU_BS1770_5_4X_48K
        }

        private fun coefficientsFor(profile: TruePeakFilterProfile): Array<FloatArray> = when (profile) {
            TruePeakFilterProfile.ITU_BS1770_5_4X_48K -> HorusTruePeakCoefficients.BS1770_5_PHASES_4X
            TruePeakFilterProfile.KAISER_8X_44K -> HorusTruePeakCoefficients.KAISER_8X_44K
            TruePeakFilterProfile.KAISER_4X_96K -> HorusTruePeakCoefficients.KAISER_4X_96K
        }

        fun linearToDb(linear: Float): Float =
            if (linear > 1e-6f) 20.0f * log10(linear) else -120.0f
    }
}

data class TruePeakLimiterMetrics(
    val samplePeakDbfs: Float,
    val postLimiterTruePeakDbtp: Float,
    val maxGainReductionDb: Float,
    val clippingCount: Int,
    val lookaheadLatencyMs: Float,
)

/**
 * Component 2: Independently testable, zero-allocation stereo-linked Lookahead True-Peak Limiter.
 *
 * Architecture:
 * 1) Pre-limiter [TruePeakDetector] estimates true peak of incoming frame `n`.
 * 2) Stereo audio is delayed in a fixed lookahead ring of `lookaheadFrames` (~1.5 ms, >= FIR group delay + attack).
 * 3) A zero-allocation sliding monotonic-minimum deque computes the minimum required gain across the
 *    lookahead window so gain reduction begins BEFORE the transient exits the delay line.
 * 4) Attack smoothing (moving-average ramp over `attackFrames`) + hold (`holdFrames`) + smooth
 *    exponential release (`releaseMs`) prevent step-gain modulation from creating new inter-sample peaks.
 * 5) Conservative internal safety margin (`internalMarginDb`, default `0.15 dB` -> `-1.15 dBTP` internal
 *    threshold for `-1.00 dBTP` target) guarantees post-limiter output stays <= `-1.00 dBTP` even under
 *    independent 8x / 32x windowed-sinc ITU-R BS.1770-5 verification.
 */
class TruePeakLimiter(
    sampleRate: Int = 48000,
    val targetCeilingDbTp: Float = -1.0f,
    val internalMarginDb: Float = 0.50f,
    private val lookaheadMs: Float = 1.5f,
    private val holdMs: Float = 1.5f,
    private val releaseMs: Float = 120.0f,
) {
    var sampleRate: Int = sampleRate.coerceIn(16000, 192000)
        private set

    val preDetector = TruePeakDetector(this.sampleRate)
    val postDetector = TruePeakDetector(this.sampleRate)

    private var lookaheadFrames: Int = 72
    private var attackFrames: Int = 32
    private var holdFrames: Int = 72
    private var releaseCoeff: Float = 0.9998f

    private var delayL = FloatArray(1)
    private var delayR = FloatArray(1)
    private var delayIdx = 0

    // Zero-allocation monotonic-minimum deque for O(1) sliding window minimum over lookaheadFrames
    private var dequePos = LongArray(1)
    private var dequeVal = FloatArray(1)
    private var dequeHead = 0
    private var dequeTail = 0
    private var dequeCap = 1

    // Zero-allocation moving-average smoother for smooth linear attack ramp (eliminates step-gain ISP)
    private var smoothRing = FloatArray(1)
    private var smoothIdx = 0
    private var smoothSum = 0.0

    private var frameCounter = 0L
    private var heldMinGain = 1.0f
    private var holdCounter = 0
    private var releaseGain = 1.0f

    // Reusable primitive telemetry slots written with zero heap allocations on the audio thread (R-03)
    @Volatile var lastSamplePeakDbfs: Float = -120.0f; private set
    @Volatile var lastPostLimiterTruePeakDbtp: Float = -120.0f; private set
    @Volatile var lastMaxGainReductionDb: Float = 0.0f; private set
    @Volatile var lastClippingCount: Int = 0; private set
    @Volatile var lastNanSanitizedCount: Int = 0; private set

    private val internalCeilingLinear: Float =
        10.0f.pow((targetCeilingDbTp - internalMarginDb.coerceAtLeast(0.0f)) / 20.0f)

    val addedLatencyFrames: Int
        get() = lookaheadFrames

    val addedLatencyMs: Float
        get() = (lookaheadFrames * 1000.0f) / sampleRate.toFloat()

    init {
        configureForSampleRate(this.sampleRate)
    }

    fun setSampleRate(newSampleRate: Int) {
        val sr = newSampleRate.coerceIn(16000, 192000)
        if (sr != sampleRate) {
            sampleRate = sr
            preDetector.setSampleRate(sr)
            postDetector.setSampleRate(sr)
            configureForSampleRate(sr)
        }
    }

    private fun configureForSampleRate(sr: Int) {
        // Ensure lookahead comfortably exceeds FIR group delay (~6 samples) + smooth attack ramp
        val minLook = max(24, ceil(sr * (lookaheadMs / 1000.0)).toInt())
        lookaheadFrames = minLook
        attackFrames = max(8, lookaheadFrames / 3)
        holdFrames = max(12, ceil(sr * (holdMs / 1000.0)).toInt())
        releaseCoeff = exp(-1.0 / (sr * (releaseMs / 1000.0))).toFloat()

        delayL = FloatArray(lookaheadFrames)
        delayR = FloatArray(lookaheadFrames)
        dequeCap = lookaheadFrames + 8
        dequePos = LongArray(dequeCap)
        dequeVal = FloatArray(dequeCap)
        smoothRing = FloatArray(attackFrames)
        reset()
    }

    fun reset() {
        preDetector.reset()
        postDetector.reset()
        delayL.fill(0.0f)
        delayR.fill(0.0f)
        delayIdx = 0
        dequeHead = 0
        dequeTail = 0
        smoothRing.fill(1.0f)
        smoothIdx = 0
        smoothSum = attackFrames.toDouble()
        frameCounter = 0L
        heldMinGain = 1.0f
        holdCounter = 0
        releaseGain = 1.0f
    }

    /**
     * Flushes the remaining lookahead tail into `outStereo` (must hold `addedLatencyFrames * 2` floats)
     * and resets internal state deterministically.
     */
    fun flush(outStereo: FloatArray): TruePeakLimiterMetrics {
        val frames = min(lookaheadFrames, outStereo.size / 2)
        for (i in 0 until frames * 2) {
            outStereo[i] = 0.0f
        }
        val metrics = processStereoInterleavedRange(outStereo, frames * 2)
        reset()
        return metrics
    }

    /**
     * Strictly zero-allocation hot-path limiter pass: writes telemetry into reusable primitive
     * volatile fields and guarantees zero heap allocations per audio callback.
     */
    fun processStereoInterleavedInPlace(
        buffer: FloatArray,
        length: Int = buffer.size,
    ) {
        val limit = length.coerceAtMost(buffer.size)
        var maxSample = 0.0f
        var maxPostTp = 0.0f
        var maxGrDb = 0.0f
        var clips = 0
        var nanCount = 0

        val look = lookaheadFrames
        val atk = attackFrames
        val cap = dequeCap
        val ceilLin = internalCeilingLinear
        val relC = releaseCoeff

        var i = 0
        while (i + 1 < limit) {
            val rawL = buffer[i]
            val rawR = buffer[i + 1]
            val inL = if (!rawL.isFinite()) {
                nanCount++
                0.0f
            } else if (abs(rawL) < 1.0e-20f) {
                0.0f
            } else {
                rawL
            }
            val inR = if (!rawR.isFinite()) {
                nanCount++
                0.0f
            } else if (abs(rawR) < 1.0e-20f) {
                0.0f
            } else {
                rawR
            }

            // 1. Pre-limiter true-peak detection (oversampled FIR)
            val preTp = preDetector.processStereoSample(inL, inR)
            val reqGain = if (preTp > ceilLin) ceilLin / preTp else 1.0f

            // 2. Push into stereo lookahead delay line and pop delayed frame
            val outDelayedL = delayL[delayIdx]
            val outDelayedR = delayR[delayIdx]
            delayL[delayIdx] = inL
            delayR[delayIdx] = inR
            delayIdx++
            if (delayIdx >= look) delayIdx = 0

            // 3. Monotonic-minimum deque over lookahead window `look` (O(1) amortized, 0 allocations)
            val n = frameCounter++
            while (dequeHead != dequeTail) {
                val backIdx = if (dequeTail == 0) cap - 1 else dequeTail - 1
                if (dequeVal[backIdx] >= reqGain) {
                    dequeTail = backIdx
                } else {
                    break
                }
            }
            dequePos[dequeTail] = n
            dequeVal[dequeTail] = reqGain
            dequeTail++
            if (dequeTail >= cap) dequeTail = 0

            val expiry = n - look
            while (dequeHead != dequeTail && dequePos[dequeHead] <= expiry) {
                dequeHead++
                if (dequeHead >= cap) dequeHead = 0
            }
            val windowMinGain = if (dequeHead != dequeTail) dequeVal[dequeHead] else 1.0f

            // 4. Hold + smooth exponential release on envelope gain
            if (windowMinGain <= heldMinGain) {
                heldMinGain = windowMinGain
                holdCounter = holdFrames
            } else if (holdCounter > 0) {
                holdCounter--
            } else {
                heldMinGain = windowMinGain
            }

            if (heldMinGain < releaseGain) {
                // Instant drop into attack smoother (lookahead guarantees pre-ramp before peak exits)
                releaseGain = heldMinGain
            } else {
                releaseGain = heldMinGain - relC * (heldMinGain - releaseGain)
            }

            // 5. Moving-average attack smoother (`atk` frames <= lookahead - FIR group delay)
            //    Smoothly ramps gain BEFORE the peak exits the lookahead delay line (zero step-gain ISP).
            smoothSum -= smoothRing[smoothIdx].toDouble()
            smoothRing[smoothIdx] = releaseGain
            smoothSum += releaseGain.toDouble()
            smoothIdx++
            if (smoothIdx >= atk) smoothIdx = 0

            val finalGain = (smoothSum / atk.toDouble()).toFloat().coerceIn(0.0f, 1.0f)

            if (finalGain < 1.0f) {
                val grDb = -20.0f * log10(max(finalGain, 1e-6f))
                if (grDb > maxGrDb) maxGrDb = grDb
            }

            // 6. Apply stereo-linked gain to delayed frame
            var outL = outDelayedL * finalGain
            var outR = outDelayedR * finalGain
            if (abs(outL) > 1.0f || abs(outR) > 1.0f) {
                clips++
                outL = outL.coerceIn(-1.0f, 1.0f)
                outR = outR.coerceIn(-1.0f, 1.0f)
            }

            buffer[i] = outL
            buffer[i + 1] = outR

            val sp = max(abs(outL), abs(outR))
            if (sp > maxSample) maxSample = sp

            val postTp = postDetector.processStereoSample(outL, outR)
            if (postTp > maxPostTp) maxPostTp = postTp

            i += 2
        }

        lastSamplePeakDbfs = TruePeakDetector.linearToDb(maxSample)
        lastPostLimiterTruePeakDbtp = TruePeakDetector.linearToDb(maxPostTp)
        lastMaxGainReductionDb = maxGrDb
        lastClippingCount = clips
        lastNanSanitizedCount = nanCount
    }

    /**
     * Processes stereo interleaved audio in-place and returns a snapshot for tests/diagnostics.
     * Real-time audio threads should call [processStereoInterleavedInPlace] directly.
     */
    fun processStereoInterleavedRange(
        buffer: FloatArray,
        length: Int = buffer.size,
    ): TruePeakLimiterMetrics {
        processStereoInterleavedInPlace(buffer, length)
        return TruePeakLimiterMetrics(
            samplePeakDbfs = lastSamplePeakDbfs,
            postLimiterTruePeakDbtp = lastPostLimiterTruePeakDbtp,
            maxGainReductionDb = lastMaxGainReductionDb,
            clippingCount = lastClippingCount,
            lookaheadLatencyMs = addedLatencyMs,
        )
    }
}

/**
 * HORUS UNLEASHED — Zero-Allocation Soft-Clipper / Saturation Maximizer for owned PCM playback.
 * Applies smooth `tanh(x)` soft-knee saturation after high-density drive so quiet audio reaches
 * maximum near-0 dBFS RMS density cleanly without int16 wraparound crackling or NaN/Inf.
 */
object HorusSoftClipMaximizer {
    fun processStereoInterleavedInPlace(
        buffer: FloatArray,
        length: Int = buffer.size,
        driveDb: Float = 12.0f,
    ): Int {
        val limit = length.coerceIn(0, buffer.size)
        val safeDriveDb = if (driveDb.isFinite()) driveDb.coerceIn(0.0f, 36.0f) else 0.0f
        val gainLin = 10.0.pow(safeDriveDb.toDouble() / 20.0)
        var sanitized = 0
        for (i in 0 until limit) {
            val raw = buffer[i]
            if (!raw.isFinite()) {
                sanitized++
                buffer[i] = 0.0f
            } else {
                val driven = raw.toDouble() * gainLin
                val shaped = kotlin.math.tanh(driven).toFloat()
                buffer[i] = shaped.coerceIn(-0.9999f, 0.9999f)
            }
        }
        return sanitized
    }
}
