package com.horus.audiocompanion.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.horus.audiocompanion.audio.dsp.TruePeakDetector
import com.horus.audiocompanion.audio.dsp.TruePeakLimiter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class DspSelectionMode {
    SOFTWARE_PCM,
    PLATFORM_DYNAMICS,
    BYPASS,
}

data class PcmMeteringSnapshot(
    val isPlaying: Boolean = false,
    val audioSessionId: Int = 0,
    val dspMode: DspSelectionMode = DspSelectionMode.SOFTWARE_PCM,
    val inputPeakDbfs: Float = -120f,
    val outputPeakDbfs: Float = -120f,
    val outputTruePeakDbfs: Float = -120f,
    val intersampleOvershootDb: Float = 0f,
    val inputRmsDbfs: Float = -120f,
    val outputRmsDbfs: Float = -120f,
    val measuredDeltaDb: Float = 0f,
    val gainReductionDb: Float = 0f,
    val clippingDetected: Boolean = false,
    val truePeakLimiterActive: Boolean = true,
    val dspBlockProcessingMs: Double = 0.0,
)

/**
 * Zero-allocation software PCM DSP processor:
 * - Pre-computed 10-band biquad EQ.
 * - Dedicated ITU-R BS.1770-5 Annex 2 [TruePeakDetector] + stereo-linked lookahead [TruePeakLimiter]
 *   with sample-rate-specific oversampling (44.1 kHz 8x, 48 kHz official BS.1770-5 4x, 96 kHz 4x)
 *   and zero heap allocations on the audio callback path.
 */
class SoftwarePcmProcessor(
    @Volatile private var sampleRate: Int = 48000,
    private val limiterCeilingDb: Float = -1.0f,
) {
    private class FilterSnapshot(
        val b0: DoubleArray,
        val b1: DoubleArray,
        val b2: DoubleArray,
        val a1: DoubleArray,
        val a2: DoubleArray,
        val gainLinear: Float,
        val bassActive: Boolean = false,
        val bassB0: Double = 1.0,
        val bassB1: Double = 0.0,
        val bassB2: Double = 0.0,
        val bassA1: Double = 0.0,
        val bassA2: Double = 0.0,
        val bass2Active: Boolean = false,
        val bass2B0: Double = 1.0,
        val bass2B1: Double = 0.0,
        val bass2B2: Double = 0.0,
        val bass2A1: Double = 0.0,
        val bass2A2: Double = 0.0,
        val hpActive: Boolean = false,
        val hpB0: Double = 1.0,
        val hpB1: Double = 0.0,
        val hpB2: Double = 0.0,
        val hpA1: Double = 0.0,
        val hpA2: Double = 0.0,
    )

    private val z1L = DoubleArray(10)
    private val z2L = DoubleArray(10)
    private val z1R = DoubleArray(10)
    private val z2R = DoubleArray(10)
    private var bassZ1L = 0.0
    private var bassZ2L = 0.0
    private var bassZ1R = 0.0
    private var bassZ2R = 0.0
    private var bass2Z1L = 0.0
    private var bass2Z2L = 0.0
    private var bass2Z1R = 0.0
    private var bass2Z2R = 0.0
    private var hpZ1L = 0.0
    private var hpZ2L = 0.0
    private var hpZ1R = 0.0
    private var hpZ2R = 0.0

    val truePeakLimiter = TruePeakLimiter(
        sampleRate = sampleRate,
        targetCeilingDbTp = limiterCeilingDb,
        internalMarginDb = 0.50f,
    )
    private val bypassTruePeakMeter = TruePeakDetector(sampleRate)

    @Volatile
    private var filterSnapshot = FilterSnapshot(
        DoubleArray(10) { 1.0 },
        DoubleArray(10),
        DoubleArray(10),
        DoubleArray(10),
        DoubleArray(10),
        1.0f,
    )
    @Volatile
    private var outputTrim = 1.0f

    private var wetMix = 1.0f
    private var wetScratch = FloatArray(4096)

    // Reusable primitive metering fields updated with zero allocations on the audio thread (A3)
    @Volatile var lastInputPeakDbfs: Float = -120f; private set
    @Volatile var lastOutputPeakDbfs: Float = -120f; private set
    @Volatile var lastOutputTruePeakDbfs: Float = -120f; private set
    @Volatile var lastIntersampleOvershootDb: Float = 0f; private set
    @Volatile var lastInputRmsDbfs: Float = -120f; private set
    @Volatile var lastOutputRmsDbfs: Float = -120f; private set
    @Volatile var lastMeasuredDeltaDb: Float = 0f; private set
    @Volatile var lastGainReductionDb: Float = 0f; private set
    @Volatile var lastClippingDetected: Boolean = false; private set
    @Volatile var lastTruePeakLimiterActive: Boolean = true; private set
    @Volatile var lastDspBlockProcessingMs: Double = 0.0; private set
    @Volatile var lastBypassed: Boolean = false; private set

    init {
        updateFilters(HorusDspPreset.OPEN_FIT_BALANCED.bandsDb, -2.5f, 0.0f)
    }

    fun setOutputTrim(trim: Float) {
        if (trim.isFinite()) {
            outputTrim = trim.coerceIn(0.0f, 1.0f)
        }
    }

    fun setSampleRate(newSampleRate: Int) {
        val sr = newSampleRate.coerceIn(16000, 192000)
        if (sr != sampleRate) {
            sampleRate = sr
            truePeakLimiter.setSampleRate(sr)
            bypassTruePeakMeter.setSampleRate(sr)
            z1L.fill(0.0)
            z2L.fill(0.0)
            z1R.fill(0.0)
            z2R.fill(0.0)
            bassZ1L = 0.0; bassZ2L = 0.0; bassZ1R = 0.0; bassZ2R = 0.0
            bass2Z1L = 0.0; bass2Z2L = 0.0; bass2Z1R = 0.0; bass2Z2R = 0.0
            hpZ1L = 0.0; hpZ2L = 0.0; hpZ1R = 0.0; hpZ2R = 0.0
        }
    }

    fun reset() {
        z1L.fill(0.0)
        z2L.fill(0.0)
        z1R.fill(0.0)
        z2R.fill(0.0)
        bassZ1L = 0.0; bassZ2L = 0.0; bassZ1R = 0.0; bassZ2R = 0.0
        bass2Z1L = 0.0; bass2Z2L = 0.0; bass2Z1R = 0.0; bass2Z2R = 0.0
        hpZ1L = 0.0; hpZ2L = 0.0; hpZ1R = 0.0; hpZ2R = 0.0
        truePeakLimiter.reset()
        bypassTruePeakMeter.reset()
    }

    /** Precompute biquad coefficients ONLY when preset/gain changes and publish atomically. */
    fun updateFilters(bandsDb: FloatArray, preampDb: Float, digitalGainDb: Float, bassStrength: Int = 0) {
        require(preampDb.isFinite() && digitalGainDb.isFinite()) { "Preamp and digital gain must be finite" }
        require(bandsDb.size == 10) { "Expected 10 EQ bands" }
        val nb0 = DoubleArray(10)
        val nb1 = DoubleArray(10)
        val nb2 = DoubleArray(10)
        val na1 = DoubleArray(10)
        val na2 = DoubleArray(10)
        val sr = sampleRate.toDouble()
        for (i in 0 until 10) {
            val clampedGain = bandsDb[i].also { require(it.isFinite()) { "EQ band $i gain must be finite" } }
                .coerceIn(HorusDspMath.MIN_EQ_BAND_DB, HorusDspMath.MAX_EQ_BAND_DB)
            val c = HorusDspMath.peakingBiquad(
                HorusDspMath.BAND_FREQUENCIES_HZ[i].toDouble(),
                clampedGain.toDouble(),
                1.41,
                sr,
            )
            nb0[i] = c.b0
            nb1[i] = c.b1
            nb2[i] = c.b2
            na1[i] = c.a1
            na2[i] = c.a2
        }
        val clampedBass = bassStrength.coerceIn(0, 1000)
        val bassGainDb = (clampedBass / 1000.0) * 24.0
        val bassActive = clampedBass > 0
        val firstGain = bassGainDb.coerceAtMost(12.0)
        val secondGain = (bassGainDb - 12.0).coerceAtLeast(0.0)
        val hp = if (bassActive) HorusDspMath.highPassBiquad(28.0, 0.707, sr) else null
        val bassCoeffs = if (bassActive) HorusDspMath.lowShelfBiquad(75.0, firstGain, 0.707, sr) else null
        val bass2Coeffs = if (secondGain > 0.0) HorusDspMath.lowShelfBiquad(65.0, secondGain, 0.8, sr) else null
        val autoHeadroomDb = -(bassGainDb * 0.25).coerceAtMost(6.0)
        filterSnapshot = FilterSnapshot(
            nb0, nb1, nb2, na1, na2,
            10.0.pow((preampDb + digitalGainDb + autoHeadroomDb) / 20.0).toFloat(),
            bassActive = bassActive,
            bassB0 = bassCoeffs?.b0 ?: 1.0,
            bassB1 = bassCoeffs?.b1 ?: 0.0,
            bassB2 = bassCoeffs?.b2 ?: 0.0,
            bassA1 = bassCoeffs?.a1 ?: 0.0,
            bassA2 = bassCoeffs?.a2 ?: 0.0,
            bass2Active = bass2Coeffs != null,
            bass2B0 = bass2Coeffs?.b0 ?: 1.0,
            bass2B1 = bass2Coeffs?.b1 ?: 0.0,
            bass2B2 = bass2Coeffs?.b2 ?: 0.0,
            bass2A1 = bass2Coeffs?.a1 ?: 0.0,
            bass2A2 = bass2Coeffs?.a2 ?: 0.0,
            hpActive = hp != null,
            hpB0 = hp?.b0 ?: 1.0,
            hpB1 = hp?.b1 ?: 0.0,
            hpB2 = hp?.b2 ?: 0.0,
            hpA1 = hp?.a1 ?: 0.0,
            hpA2 = hp?.a2 ?: 0.0,
        )
    }

    fun processStereoInterleaved(
        buffer: FloatArray,
        bypass: Boolean = false,
        eqBypass: Boolean = false,
        safetyLimiterEnabled: Boolean = true,
    ): PcmMeteringSnapshot =
        processStereoInterleavedRange(buffer, buffer.size, bypass, eqBypass, safetyLimiterEnabled)

    fun processStereoInterleavedRange(
        buffer: FloatArray,
        length: Int,
        bypass: Boolean = false,
        eqBypass: Boolean = false,
        safetyLimiterEnabled: Boolean = true,
    ): PcmMeteringSnapshot {
        processStereoInterleavedInPlace(buffer, length, bypass, eqBypass, safetyLimiterEnabled)
        return buildMeteringSnapshot(
            audioSessionId = 0,
            dspMode = if (bypass) DspSelectionMode.BYPASS else DspSelectionMode.SOFTWARE_PCM,
        )
    }

    fun buildMeteringSnapshot(
        audioSessionId: Int,
        dspMode: DspSelectionMode,
    ): PcmMeteringSnapshot = PcmMeteringSnapshot(
        isPlaying = true,
        audioSessionId = audioSessionId,
        dspMode = dspMode,
        inputPeakDbfs = lastInputPeakDbfs,
        outputPeakDbfs = lastOutputPeakDbfs,
        outputTruePeakDbfs = lastOutputTruePeakDbfs,
        intersampleOvershootDb = lastIntersampleOvershootDb,
        inputRmsDbfs = lastInputRmsDbfs,
        outputRmsDbfs = lastOutputRmsDbfs,
        measuredDeltaDb = lastMeasuredDeltaDb,
        gainReductionDb = lastGainReductionDb,
        clippingDetected = lastClippingDetected,
        truePeakLimiterActive = lastTruePeakLimiterActive,
        dspBlockProcessingMs = lastDspBlockProcessingMs,
    )

    /**
     * Strictly zero-allocation hot-path PCM block processor (writes telemetry to reusable fields).
     */
    fun processStereoInterleavedInPlace(
        buffer: FloatArray,
        length: Int = buffer.size,
        bypass: Boolean = false,
        eqBypass: Boolean = false,
        safetyLimiterEnabled: Boolean = true,
    ) {
        val t0 = System.nanoTime()
        var inPeak = 0f
        var outPeak = 0f
        var outTruePeak = 0f
        var maxGrDb = 0f
        var clipped = false
        var inSumSq = 0.0
        var outSumSq = 0.0
        var sampleCount = 0
        val targetMix = if (bypass) 0.0f else 1.0f
        val mixStep = 1.0f / 64.0f
        val limit = length.coerceAtMost(buffer.size)
        val snap = filterSnapshot
        val trim = outputTrim
        val b0 = snap.b0
        val b1 = snap.b1
        val b2 = snap.b2
        val a1 = snap.a1
        val a2 = snap.a2
        val gainLinear = snap.gainLinear

        if (bypass && wetMix == 0.0f) {
            var i = 0
            while (i + 1 < limit) {
                val rawL = if (buffer[i].isFinite()) buffer[i] else 0f
                val rawR = if (buffer[i + 1].isFinite()) buffer[i + 1] else 0f
                inPeak = max(inPeak, max(abs(rawL), abs(rawR)))
                inSumSq += rawL.toDouble() * rawL.toDouble() + rawR.toDouble() * rawR.toDouble()
                sampleCount += 2
                val bL = (rawL * trim).coerceIn(-1.0f, 1.0f)
                val bR = (rawR * trim).coerceIn(-1.0f, 1.0f)
                buffer[i] = bL
                buffer[i + 1] = bR
                outPeak = max(outPeak, max(abs(bL), abs(bR)))
                val tp = bypassTruePeakMeter.processStereoSample(bL, bR)
                if (tp > outTruePeak) outTruePeak = tp
                outSumSq += bL.toDouble() * bL.toDouble() + bR.toDouble() * bR.toDouble()
                i += 2
            }
        } else {
            // Ensure preallocated scratch buffer holds this block (allocates ONLY if block size grows)
            if (wetScratch.size < limit) {
                wetScratch = FloatArray(limit)
            }
            // Stage 1: Gain + 10-band Biquad EQ into preallocated wetScratch
            var i = 0
            while (i + 1 < limit) {
                val rawL = if (buffer[i].isFinite()) buffer[i] else 0f
                val rawR = if (buffer[i + 1].isFinite()) buffer[i + 1] else 0f
                inPeak = max(inPeak, max(abs(rawL), abs(rawR)))
                inSumSq += rawL.toDouble() * rawL.toDouble() + rawR.toDouble() * rawR.toDouble()
                sampleCount += 2

                var l = (rawL * gainLinear).toDouble()
                var r = (rawR * gainLinear).toDouble()
                if (!eqBypass) {
                    for (b in 0 until 10) {
                        val yL = b0[b] * l + z1L[b]
                        z1L[b] = b1[b] * l - a1[b] * yL + z2L[b]
                        z2L[b] = b2[b] * l - a2[b] * yL
                        l = yL

                        val yR = b0[b] * r + z1R[b]
                        z1R[b] = b1[b] * r - a1[b] * yR + z2R[b]
                        z2R[b] = b2[b] * r - a2[b] * yR
                        r = yR
                    }
                }
                if (snap.hpActive) {
                    val yL = snap.hpB0 * l + hpZ1L
                    hpZ1L = snap.hpB1 * l - snap.hpA1 * yL + hpZ2L
                    hpZ2L = snap.hpB2 * l - snap.hpA2 * yL
                    l = yL
                    val yR = snap.hpB0 * r + hpZ1R
                    hpZ1R = snap.hpB1 * r - snap.hpA1 * yR + hpZ2R
                    hpZ2R = snap.hpB2 * r - snap.hpA2 * yR
                    r = yR

                    val sL = snap.bassB0 * l + bassZ1L
                    bassZ1L = snap.bassB1 * l - snap.bassA1 * sL + bassZ2L
                    bassZ2L = snap.bassB2 * l - snap.bassA2 * sL
                    l = sL
                    val sR = snap.bassB0 * r + bassZ1R
                    bassZ1R = snap.bassB1 * r - snap.bassA1 * sR + bassZ2R
                    bassZ2R = snap.bassB2 * r - snap.bassA2 * sR
                    r = sR

                    if (snap.bass2Active) {
                        val tL = snap.bass2B0 * l + bass2Z1L
                        bass2Z1L = snap.bass2B1 * l - snap.bass2A1 * tL + bass2Z2L
                        bass2Z2L = snap.bass2B2 * l - snap.bass2A2 * tL
                        l = tL
                        val tR = snap.bass2B0 * r + bass2Z1R
                        bass2Z1R = snap.bass2B1 * r - snap.bass2A1 * tR + bass2Z2R
                        bass2Z2R = snap.bass2B2 * r - snap.bass2A2 * tR
                        r = tR
                    }
                    // Gentle low-band saturation after the shelves; bounded and finite.
                    l = kotlin.math.tanh(l * 1.04)
                    r = kotlin.math.tanh(r * 1.04)
                }
                wetScratch[i] = l.toFloat()
                wetScratch[i + 1] = r.toFloat()
                i += 2
            }

            // Stage 2: Dedicated ITU-R BS.1770-5 Annex 2 Lookahead True-Peak Limiter (zero allocations)
            if (safetyLimiterEnabled) {
                val limMetrics = truePeakLimiter.processStereoInterleavedRange(wetScratch, limit)
                maxGrDb = limMetrics.maxGainReductionDb
                if (limMetrics.clippingCount > 0) clipped = true
            }

            // Stage 3: Smooth dry/wet crossfade, output trim, and post-stage metering
            i = 0
            while (i + 1 < limit) {
                val rawL = if (buffer[i].isFinite()) buffer[i] else 0f
                val rawR = if (buffer[i + 1].isFinite()) buffer[i + 1] else 0f
                if (wetMix < targetMix) {
                    wetMix = (wetMix + mixStep).coerceAtMost(targetMix)
                } else if (wetMix > targetMix) {
                    wetMix = (wetMix - mixStep).coerceAtLeast(targetMix)
                }
                val outL = (rawL * (1.0f - wetMix) + wetScratch[i] * wetMix) * trim
                val outR = (rawR * (1.0f - wetMix) + wetScratch[i + 1] * wetMix) * trim
                if (abs(outL) > 1.0f || abs(outR) > 1.0f) clipped = true

                val finalL = outL.coerceIn(-1.0f, 1.0f)
                val finalR = outR.coerceIn(-1.0f, 1.0f)
                buffer[i] = finalL
                buffer[i + 1] = finalR
                outPeak = max(outPeak, max(abs(finalL), abs(finalR)))
                val tp = bypassTruePeakMeter.processStereoSample(finalL, finalR)
                if (tp > outTruePeak) outTruePeak = tp
                outSumSq += finalL.toDouble() * finalL.toDouble() + finalR.toDouble() * finalR.toDouble()
                i += 2
            }
        }

        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        val inRms = if (sampleCount > 0) sqrt(inSumSq / sampleCount).toFloat() else 0f
        val outRms = if (sampleCount > 0) sqrt(outSumSq / sampleCount).toFloat() else 0f
        val inRmsDb = if (inRms > 1e-6f) 20f * log10(inRms) else -120f
        val outRmsDb = if (outRms > 1e-6f) 20f * log10(outRms) else -120f
        val outPeakDb = if (outPeak > 1e-6f) 20f * log10(outPeak) else -120f
        val outTruePeakDb = if (outTruePeak > 1e-6f) 20f * log10(outTruePeak) else -120f
        lastInputPeakDbfs = if (inPeak > 1e-6f) 20f * log10(inPeak) else -120f
        lastOutputPeakDbfs = outPeakDb
        lastOutputTruePeakDbfs = outTruePeakDb
        lastIntersampleOvershootDb = max(0f, outTruePeakDb - outPeakDb)
        lastInputRmsDbfs = inRmsDb
        lastOutputRmsDbfs = outRmsDb
        lastMeasuredDeltaDb = if (inRms > 1e-6f && outRms > 1e-6f) outRmsDb - inRmsDb else 0f
        lastGainReductionDb = maxGrDb
        lastClippingDetected = clipped
        lastTruePeakLimiterActive = safetyLimiterEnabled && !bypass
        lastDspBlockProcessingMs = elapsedMs
        lastBypassed = bypass
    }
}

/**
 * App-local AudioTrack PCM playback pipeline (does NOT process third-party apps like YouTube/Spotify).
 */
class HorusPcmPlayer(private val sampleRate: Int = 48000) {
    private val _metering = MutableStateFlow(PcmMeteringSnapshot())
    val metering: StateFlow<PcmMeteringSnapshot> = _metering.asStateFlow()

    private val processor = SoftwarePcmProcessor(sampleRate)

    @Volatile
    private var running = false
    private var worker: Thread? = null

    @Volatile
    var selectionMode: DspSelectionMode = DspSelectionMode.SOFTWARE_PCM

    fun updateParameters(bandsDb: FloatArray, preampDb: Float, digitalGainDb: Float) {
        processor.updateFilters(bandsDb, preampDb, digitalGainDb)
    }

    fun startTestTone(freqHz: Double = 440.0) {
        if (running) return
        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT,
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build(),
            )
            .setBufferSizeInBytes(max(minBufBytes, 4096 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        val sessionId = track.audioSessionId
        try {
            track.play()
        } catch (t: Throwable) {
            runCatching { track.release() }
            throw t
        }
        running = true

        worker = thread(start = true, name = "HorusPcmAudioThread") {
            val framesPerBlock = 512
            val pcm = FloatArray(framesPerBlock * 2)
            var phase = 0.0
            val phaseInc = 2.0 * PI * freqHz / sampleRate
            var fadeGain = 0.30 // Smooth fade-in from 30% to 100%
            val fadeStep = 0.70 / (sampleRate * 0.15)
            var lastMeterPublishNs = 0L

            try {
                while (running) {
                    for (f in 0 until framesPerBlock) {
                        val s = (0.35 * fadeGain * sin(phase)).toFloat()
                        if (fadeGain < 1.0) fadeGain = (fadeGain + fadeStep).coerceAtMost(1.0)
                        pcm[f * 2] = s
                        pcm[f * 2 + 1] = s
                        phase += phaseInc
                        if (phase >= 2.0 * PI) phase -= 2.0 * PI
                    }
                    val mode = selectionMode
                    val bypassSoftware = mode != DspSelectionMode.SOFTWARE_PCM
                    processor.processStereoInterleavedInPlace(pcm, pcm.size, bypass = bypassSoftware)
                    val nowNs = System.nanoTime()
                    if (lastMeterPublishNs == 0L || nowNs - lastMeterPublishNs >= 200_000_000L) {
                        lastMeterPublishNs = nowNs
                        _metering.value = processor.buildMeteringSnapshot(sessionId, mode)
                    }
                    track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                }
            } finally {
                running = false
                runCatching { track.stop() }
                runCatching { track.release() }
                _metering.value = PcmMeteringSnapshot(isPlaying = false, audioSessionId = 0, dspMode = selectionMode)
            }
        }
    }

    fun stop() {
        running = false
        worker?.join(500)
        worker = null
    }
}
