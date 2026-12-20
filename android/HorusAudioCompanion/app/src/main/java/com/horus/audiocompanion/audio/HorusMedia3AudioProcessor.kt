package com.horus.audiocompanion.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.horus.audiocompanion.engine.HorusLog

/**
 * Shared AndroidX Media3 AudioProcessor wrapping HORUS SoftwarePcmProcessor.
 * Used by both Music and Video ExoPlayer instances so EQ, Sound Profiles,
 * MaxBoost (+12 dB), and -1 dBFS safety limiting share one DSP pipeline.
 */
@OptIn(UnstableApi::class)
class HorusMedia3AudioProcessor(
    val pcmProcessor: SoftwarePcmProcessor = SoftwarePcmProcessor(sampleRate = 48000, limiterCeilingDb = -1.0f),
) : BaseAudioProcessor() {

    @Volatile var eqBypass: Boolean = false
    @Volatile var fullDryBypass: Boolean = false
    @Volatile var safetyLimiterEnabled: Boolean = true
    @Volatile var latestMetering: PcmMeteringSnapshot = PcmMeteringSnapshot()
    @Volatile private var configured = false
    @Volatile private var framesProcessed = 0L
    @Volatile private var lastTelemetryMs = 0L
    @Volatile private var eqBand0Db = 0f
    @Volatile private var bassDb = 0f

    override fun isActive(): Boolean = configured

    private var scratchFloats = FloatArray(4096)

    fun updateDsp(
        bandsDb: FloatArray,
        preampDb: Float,
        digitalGainDb: Float,
        eqBypass: Boolean,
        fullDryBypass: Boolean,
        safetyLimiterEnabled: Boolean = true,
        outputTrim: Float = 1.0f,
        bassStrength: Int = 0,
    ) {
        this.eqBypass = eqBypass
        this.fullDryBypass = fullDryBypass
        this.safetyLimiterEnabled = safetyLimiterEnabled
        eqBand0Db = bandsDb.getOrNull(0) ?: 0f
        bassDb = (bassStrength.coerceIn(0, 1000) / 1000f) * 24f
        pcmProcessor.setOutputTrim(outputTrim)
        pcmProcessor.updateFilters(bandsDb, preampDb, digitalGainDb, bassStrength)
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.channelCount !in 1..2) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        val okEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!okEncoding) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        pcmProcessor.setSampleRate(inputAudioFormat.sampleRate.coerceAtLeast(8000))
        configured = true
        // Output stereo float/16-bit matching input encoding cleanly
        return AudioFormat(
            inputAudioFormat.sampleRate,
            2,
            inputAudioFormat.encoding,
        )
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val inCh = inputAudioFormat.channelCount
        val bytesPerSample = if (isFloat) 4 else 2
        val inSamples = remaining / bytesPerSample
        val stereoSamples = if (inCh == 1) inSamples * 2 else inSamples
        if (stereoSamples <= 0) return

        if (scratchFloats.size < stereoSamples) {
            scratchFloats = FloatArray(stereoSamples)
        }

        if (isFloat) {
            if (inCh == 1) {
                var f = 0
                for (i in 0 until inSamples) {
                    val v = inputBuffer.float
                    scratchFloats[f++] = v
                    scratchFloats[f++] = v
                }
            } else {
                for (i in 0 until inSamples) {
                    scratchFloats[i] = inputBuffer.float
                }
            }
        } else {
            if (inCh == 1) {
                var f = 0
                for (i in 0 until inSamples) {
                    val v = inputBuffer.short / 32768.0f
                    scratchFloats[f++] = v
                    scratchFloats[f++] = v
                }
            } else {
                for (i in 0 until inSamples) {
                    scratchFloats[i] = inputBuffer.short / 32768.0f
                }
            }
        }

        latestMetering = pcmProcessor.processStereoInterleavedRange(
            buffer = scratchFloats,
            length = stereoSamples,
            bypass = fullDryBypass,
            eqBypass = eqBypass,
            safetyLimiterEnabled = safetyLimiterEnabled,
        )
        framesProcessed += stereoSamples / 2L
        val now = System.currentTimeMillis()
        if (now - lastTelemetryMs >= 3000L) {
            lastTelemetryMs = now
            HorusLog.log("HorusAudioDsp", "framesProcessed=$framesProcessed eqEnabled=${!eqBypass} eqBand0Db=$eqBand0Db bassDb=$bassDb peakOutDb=${latestMetering.outputPeakDbfs}")
        }

        val outBytes = stereoSamples * bytesPerSample
        val outBuf = replaceOutputBuffer(outBytes).order(ByteOrder.nativeOrder())
        if (isFloat) {
            for (i in 0 until stereoSamples) {
                outBuf.putFloat(scratchFloats[i])
            }
        } else {
            for (i in 0 until stereoSamples) {
                val clamped = (scratchFloats[i] * 32767.0f).toInt().coerceIn(-32768, 32767)
                outBuf.putShort(clamped.toShort())
            }
        }
        outBuf.flip()
    }
}
