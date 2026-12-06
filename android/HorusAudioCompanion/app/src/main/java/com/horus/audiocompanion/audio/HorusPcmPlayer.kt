package com.horus.audiocompanion.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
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
    val gainReductionDb: Float = 0f,
    val clippingDetected: Boolean = false,
    val dspBlockProcessingMs: Double = 0.0,
)

/**
 * Zero-allocation software PCM DSP processor (Pre-computed Biquad EQ + Sample-Peak Limiter).
 * Note: Sample-Peak Limiter is NOT a lookahead true-peak brickwall limiter.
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
    )

    private val z1L = DoubleArray(10)
    private val z2L = DoubleArray(10)
    private val z1R = DoubleArray(10)
    private val z2R = DoubleArray(10)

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

    private var envelope = 0.0f
    private var wetMix = 1.0f
    @Volatile private var attackCoeff = exp(-1.0 / (sampleRate * 0.002))
    @Volatile private var releaseCoeff = exp(-1.0 / (sampleRate * 0.120))
    private val ceilingLinear = 10.0f.pow(limiterCeilingDb / 20.0f)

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
            attackCoeff = exp(-1.0 / (sr * 0.002))
            releaseCoeff = exp(-1.0 / (sr * 0.120))
            z1L.fill(0.0)
            z2L.fill(0.0)
            z1R.fill(0.0)
            z2R.fill(0.0)
        }
    }

    /** Precompute biquad coefficients ONLY when preset/gain changes and publish atomically. */
    fun updateFilters(bandsDb: FloatArray, preampDb: Float, digitalGainDb: Float) {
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
        filterSnapshot = FilterSnapshot(nb0, nb1, nb2, na1, na2, 10.0f.pow((preampDb + digitalGainDb) / 20.0f))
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
        val t0 = System.nanoTime()
        var inPeak = 0f
        var outPeak = 0f
        var maxGrDb = 0f
        var clipped = false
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

        var i = 0
        while (i + 1 < limit) {
            val rawL = if (buffer[i].isFinite()) buffer[i] else 0f
            val rawR = if (buffer[i + 1].isFinite()) buffer[i + 1] else 0f
            inPeak = max(inPeak, max(abs(rawL), abs(rawR)))

            if (wetMix < targetMix) {
                wetMix = (wetMix + mixStep).coerceAtMost(targetMix)
            } else if (wetMix > targetMix) {
                wetMix = (wetMix - mixStep).coerceAtLeast(targetMix)
            }

            if (wetMix == 0.0f && bypass) {
                buffer[i] = (rawL * trim).coerceIn(-1.0f, 1.0f)
                buffer[i + 1] = (rawR * trim).coerceIn(-1.0f, 1.0f)
                outPeak = max(outPeak, max(abs(buffer[i]), abs(buffer[i + 1])))
                i += 2
                continue
            }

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

            val limGain = if (safetyLimiterEnabled) {
                val absMax = max(abs(l.toFloat()), abs(r.toFloat()))
                val coeff = if (absMax > envelope) attackCoeff else releaseCoeff
                envelope = (coeff * envelope + (1.0 - coeff) * absMax).toFloat()
                // Instantaneous sample-peak ceiling guard (NOT oversampled true-peak)
                val effectivePeak = max(envelope, absMax)
                val lg = if (effectivePeak > ceilingLinear) ceilingLinear / effectivePeak else 1.0f
                if (lg < 1.0f) {
                    val gr = -20.0f * log10(max(lg, 1e-6f))
                    maxGrDb = max(maxGrDb, gr)
                }
                lg
            } else {
                1.0f
            }

            val wetL = l.toFloat() * limGain
            val wetR = r.toFloat() * limGain
            val outL = (rawL * (1.0f - wetMix) + wetL * wetMix) * trim
            val outR = (rawR * (1.0f - wetMix) + wetR * wetMix) * trim
            if (abs(outL) > 1.0f || abs(outR) > 1.0f) clipped = true

            buffer[i] = outL.coerceIn(-1.0f, 1.0f)
            buffer[i + 1] = outR.coerceIn(-1.0f, 1.0f)
            outPeak = max(outPeak, max(abs(buffer[i]), abs(buffer[i + 1])))
            i += 2
        }

        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        return PcmMeteringSnapshot(
            isPlaying = true,
            audioSessionId = 0,
            dspMode = if (bypass) DspSelectionMode.BYPASS else DspSelectionMode.SOFTWARE_PCM,
            inputPeakDbfs = if (inPeak > 1e-6f) 20f * log10(inPeak) else -120f,
            outputPeakDbfs = if (outPeak > 1e-6f) 20f * log10(outPeak) else -120f,
            gainReductionDb = maxGrDb,
            clippingDetected = clipped,
            dspBlockProcessingMs = elapsedMs,
        )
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
                    val bypassSoftware = selectionMode != DspSelectionMode.SOFTWARE_PCM
                    val snap = processor.processStereoInterleaved(pcm, bypass = bypassSoftware)
                    _metering.value = snap.copy(audioSessionId = sessionId, dspMode = selectionMode)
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
