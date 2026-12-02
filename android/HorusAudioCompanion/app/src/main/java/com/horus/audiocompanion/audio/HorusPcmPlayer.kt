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

data class PcmMeteringSnapshot(
    val isPlaying: Boolean = false,
    val audioSessionId: Int = 0,
    val inputPeakDbfs: Float = -120f,
    val outputPeakDbfs: Float = -120f,
    val gainReductionDb: Float = 0f,
    val clippingDetected: Boolean = false,
    val processingLatencyMs: Double = 0.0,
)

/**
 * Pure-Kotlin software PCM DSP processor (Biquad EQ + Peak Limiter) used by AudioTrack
 * and directly unit-testable on JVM.
 */
class SoftwarePcmProcessor(
    private val sampleRate: Int = 48000,
    private val limiterCeilingDb: Float = -1.0f,
) {
    private var z1L = DoubleArray(10)
    private var z2L = DoubleArray(10)
    private var z1R = DoubleArray(10)
    private var z2R = DoubleArray(10)
    private var envelope = 0.0f

    private val attackCoeff = exp(-1.0 / (sampleRate * 0.002))
    private val releaseCoeff = exp(-1.0 / (sampleRate * 0.120))
    private val ceilingLinear = 10.0f.pow(limiterCeilingDb / 20.0f)

    fun processStereoInterleaved(
        buffer: FloatArray,
        bandsDb: FloatArray,
        preampDb: Float,
        digitalGainDb: Float,
    ): PcmMeteringSnapshot {
        val t0 = System.nanoTime()
        val coeffs = bandsDb.indices.map { i ->
            HorusDspMath.peakingBiquad(HorusDspMath.BAND_FREQUENCIES_HZ[i].toDouble(), bandsDb[i].toDouble(), 1.41, sampleRate.toDouble())
        }
        val gainLin = 10.0f.pow((preampDb + digitalGainDb) / 20.0f)

        var inPeak = 0f
        var outPeak = 0f
        var maxGrDb = 0f
        var clipped = false

        var i = 0
        while (i + 1 < buffer.size) {
            val rawL = buffer[i]
            val rawR = buffer[i + 1]
            inPeak = max(inPeak, max(abs(rawL), abs(rawR)))

            var l = (rawL * gainLin).toDouble()
            var r = (rawR * gainLin).toDouble()
            for (b in coeffs.indices) {
                val c = coeffs[b]
                val yL = c.b0 * l + z1L[b]
                z1L[b] = c.b1 * l - c.a1 * yL + z2L[b]
                z2L[b] = c.b2 * l - c.a2 * yL
                l = yL

                val yR = c.b0 * r + z1R[b]
                z1R[b] = c.b1 * r - c.a1 * yR + z2R[b]
                z2R[b] = c.b2 * r - c.a2 * yR
                r = yR
            }

            val absMax = max(abs(l.toFloat()), abs(r.toFloat()))
            val coeff = if (absMax > envelope) attackCoeff else releaseCoeff
            envelope = (coeff * envelope + (1.0 - coeff) * absMax).toFloat()

            val limGain = if (envelope > ceilingLinear) ceilingLinear / envelope else 1.0f
            if (limGain < 1.0f) {
                val gr = -20.0f * log10(max(limGain, 1e-6f))
                maxGrDb = max(maxGrDb, gr)
            }

            val outL = (l.toFloat() * limGain)
            val outR = (r.toFloat() * limGain)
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
            inputPeakDbfs = if (inPeak > 1e-6f) 20f * log10(inPeak) else -120f,
            outputPeakDbfs = if (outPeak > 1e-6f) 20f * log10(outPeak) else -120f,
            gainReductionDb = maxGrDb,
            clippingDetected = clipped,
            processingLatencyMs = elapsedMs,
        )
    }
}

/**
 * Real Android AudioTrack PCM playback pipeline with live DSP processing and real session ID.
 */
class HorusPcmPlayer(private val sampleRate: Int = 48000) {
    private val _metering = MutableStateFlow(PcmMeteringSnapshot())
    val metering: StateFlow<PcmMeteringSnapshot> = _metering.asStateFlow()

    @Volatile
    private var running = false
    private var worker: Thread? = null

    @Volatile
    var currentBandsDb: FloatArray = HorusDspPreset.OPEN_FIT_BALANCED.bandsDb
    @Volatile
    var currentPreampDb: Float = -2.5f
    @Volatile
    var currentDigitalGainDb: Float = 0.0f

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
        running = true
        track.play()

        worker = thread(start = true, name = "HorusPcmAudioThread") {
            val processor = SoftwarePcmProcessor(sampleRate)
            val framesPerBlock = 512
            val pcm = FloatArray(framesPerBlock * 2)
            var phase = 0.0
            val phaseInc = 2.0 * PI * freqHz / sampleRate

            try {
                while (running) {
                    for (f in 0 until framesPerBlock) {
                        val s = (0.35 * sin(phase)).toFloat()
                        pcm[f * 2] = s
                        pcm[f * 2 + 1] = s
                        phase += phaseInc
                        if (phase >= 2.0 * PI) phase -= 2.0 * PI
                    }
                    val snap = processor.processStereoInterleaved(
                        pcm,
                        currentBandsDb,
                        currentPreampDb,
                        currentDigitalGainDb,
                    )
                    _metering.value = snap.copy(audioSessionId = sessionId)
                    track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                }
            } finally {
                track.stop()
                track.release()
                _metering.value = PcmMeteringSnapshot(isPlaying = false, audioSessionId = 0)
            }
        }
    }

    fun stop() {
        running = false
        worker?.join(500)
        worker = null
    }
}
