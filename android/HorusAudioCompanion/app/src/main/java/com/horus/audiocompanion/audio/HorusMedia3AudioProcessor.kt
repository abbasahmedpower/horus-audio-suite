package com.horus.audiocompanion.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.min

/**
 * Pure, zero-allocation ITU-R BS.775 peak-safe multichannel-to-stereo downmixer (R-03 / ISS-02).
 *
 * Standard Android / Media3 / SMPTE channel ordering:
 * - 1 ch: M
 * - 2 ch: L, R
 * - 3 ch: L, R, C
 * - 4 ch: L, R, Ls, Rs
 * - 5 ch: L, R, C, Ls, Rs
 * - 6 ch (5.1): L, R, C, LFE, Ls, Rs
 * - 7 ch (6.1): L, R, C, LFE, Cs, Ls, Rs
 * - 8 ch (7.1): L, R, C, LFE, BL, BR, SL, SR
 *
 * Mixing coefficients:
 * - Center (`C`) and Surrounds/Rears (`Ls`/`Rs`/`BL`/`BR`/`SL`/`SR`): `-3.01 dB` (`0.70710678f`)
 * - LFE: optional, attenuated at `-6.02 dB` (`0.5f`) when enabled
 * - Normalization divisor guarantees coherent worst-case full-scale (`±1.0`) inputs never exceed `±1.0f`
 *   before EQ / Dynamics / True-Peak Limiter.
 */
object HorusMultichannelDownmixer {
    const val CENTER_AND_SURROUND_GAIN = 0.70710678f // -3.01 dB (1 / sqrt(2))
    const val REAR_CENTER_GAIN = 0.5f                // -6.02 dB split equally to L/R
    const val LFE_ATTENUATED_GAIN = 0.5f             // -6.02 dB optional attenuated LFE
    private const val DENORMAL_FLOOR = 1.0e-20f

    fun normalizationFactor(channelCount: Int, includeLfe: Boolean = true): Float {
        val lfe = if (includeLfe) LFE_ATTENUATED_GAIN else 0.0f
        val sum = when (channelCount) {
            1, 2 -> 1.0f
            3 -> 1.0f + CENTER_AND_SURROUND_GAIN
            4 -> 1.0f + CENTER_AND_SURROUND_GAIN
            5 -> 1.0f + 2.0f * CENTER_AND_SURROUND_GAIN
            6 -> 1.0f + 2.0f * CENTER_AND_SURROUND_GAIN + lfe
            7 -> 1.0f + 2.0f * CENTER_AND_SURROUND_GAIN + REAR_CENTER_GAIN + lfe
            8 -> 1.0f + 3.0f * CENTER_AND_SURROUND_GAIN + lfe
            else -> 1.0f
        }
        return 1.0f / sum
    }

    /**
     * Sanitizes a single float sample (NaN / ±Inf / denormals -> 0f) with zero allocations.
     */
    fun sanitize(v: Float): Float =
        if (!v.isFinite() || abs(v) < DENORMAL_FLOOR) 0.0f else v

    /**
     * Downmixes [frameCount] interleaved frames from [channelCount] (`1..8`) into stereo [outStereo]
     * (`length >= frameCount * 2`) with zero heap allocations. Returns count of sanitized non-finite samples.
     */
    fun downmixFloatFrame(
        channels: FloatArray,
        channelCount: Int,
        includeLfe: Boolean,
        outStereo: FloatArray,
        outIndex: Int,
    ): Int {
        var nonFinite = 0
        for (c in 0 until channelCount) {
            val v = channels[c]
            if (!v.isFinite()) {
                nonFinite++
                channels[c] = 0.0f
            } else if (abs(v) < DENORMAL_FLOOR) {
                channels[c] = 0.0f
            }
        }
        val norm = normalizationFactor(channelCount, includeLfe)
        val lfeGain = if (includeLfe) LFE_ATTENUATED_GAIN else 0.0f
        var l: Float
        var r: Float
        when (channelCount) {
            1 -> {
                l = channels[0]
                r = channels[0]
            }
            2 -> {
                l = channels[0]
                r = channels[1]
            }
            3 -> {
                val c = channels[2] * CENTER_AND_SURROUND_GAIN
                l = (channels[0] + c) * norm
                r = (channels[1] + c) * norm
            }
            4 -> {
                l = (channels[0] + channels[2] * CENTER_AND_SURROUND_GAIN) * norm
                r = (channels[1] + channels[3] * CENTER_AND_SURROUND_GAIN) * norm
            }
            5 -> {
                val c = channels[2] * CENTER_AND_SURROUND_GAIN
                l = (channels[0] + c + channels[3] * CENTER_AND_SURROUND_GAIN) * norm
                r = (channels[1] + c + channels[4] * CENTER_AND_SURROUND_GAIN) * norm
            }
            6 -> {
                // 5.1: L, R, C, LFE, Ls, Rs
                val c = channels[2] * CENTER_AND_SURROUND_GAIN
                val lfe = channels[3] * lfeGain
                l = (channels[0] + c + lfe + channels[4] * CENTER_AND_SURROUND_GAIN) * norm
                r = (channels[1] + c + lfe + channels[5] * CENTER_AND_SURROUND_GAIN) * norm
            }
            7 -> {
                // 6.1: L, R, C, LFE, Cs, Ls, Rs
                val c = channels[2] * CENTER_AND_SURROUND_GAIN
                val lfe = channels[3] * lfeGain
                val cs = channels[4] * REAR_CENTER_GAIN
                l = (channels[0] + c + lfe + cs + channels[5] * CENTER_AND_SURROUND_GAIN) * norm
                r = (channels[1] + c + lfe + cs + channels[6] * CENTER_AND_SURROUND_GAIN) * norm
            }
            else -> {
                // 7.1 (8 ch): L, R, C, LFE, BL, BR, SL, SR
                val c = channels[2] * CENTER_AND_SURROUND_GAIN
                val lfe = channels[3] * lfeGain
                l = (channels[0] + c + lfe + channels[4] * CENTER_AND_SURROUND_GAIN + channels[6] * CENTER_AND_SURROUND_GAIN) * norm
                r = (channels[1] + c + lfe + channels[5] * CENTER_AND_SURROUND_GAIN + channels[7] * CENTER_AND_SURROUND_GAIN) * norm
            }
        }
        outStereo[outIndex] = l
        outStereo[outIndex + 1] = r
        return nonFinite
    }
}

/**
 * Shared AndroidX Media3 AudioProcessor wrapping HORUS [SoftwarePcmProcessor].
 *
 * R-03 Real-Time Guarantees (ISS-02 & ISS-03):
 * - Supports decoded PCM (`ENCODING_PCM_16BIT` / `ENCODING_PCM_FLOAT`) from `1..8` channels via
 *   peak-safe ITU-R BS.775 stereo downmix; preserves explicit bypass (`UnhandledAudioFormatException`)
 *   for compressed/encoded passthrough streams.
 * - Pre-allocated fixed-size chunk scratch buffers (`FIXED_CHUNK_FRAMES = 1024`) — ZERO dynamic
 *   buffer reallocation, ZERO `PcmMeteringSnapshot` allocation, ZERO `HorusLog.log()` / string
 *   formatting / I/O on the real-time audio callback thread.
 */
@OptIn(UnstableApi::class)
class HorusMedia3AudioProcessor(
    val pcmProcessor: SoftwarePcmProcessor = SoftwarePcmProcessor(sampleRate = 48000, limiterCeilingDb = -1.0f),
) : BaseAudioProcessor() {

    companion object {
        const val FIXED_CHUNK_FRAMES = SoftwarePcmProcessor.FIXED_CHUNK_FRAMES
        const val MAX_SUPPORTED_PCM_CHANNELS = 8
        private const val PCM16_INV_SCALE = 1.0f / 32768.0f
    }

    @Volatile var eqBypass: Boolean = false
    @Volatile var fullDryBypass: Boolean = false
    @Volatile var safetyLimiterEnabled: Boolean = true
    @Volatile var includeLfeInDownmix: Boolean = true
    @Volatile private var configured = false
    @Volatile private var eqBand0Db = 0f
    @Volatile private var bassDb = 0f
    @Volatile var activeInputChannels: Int = 2; private set

    // Lock-free atomic / primitive telemetry updated with zero allocations in queueInput() (ISS-03)
    private val framesProcessedAtomic = AtomicLong(0L)
    private val nanSanitizedCountAtomic = AtomicLong(0L)
    private val clipCountAtomic = AtomicLong(0L)
    @Volatile var lastCallbackDurationNs: Long = 0L; private set

    val framesProcessed: Long get() = framesProcessedAtomic.get()
    val nanSanitizedCount: Long get() = nanSanitizedCountAtomic.get()
    val clipCount: Long get() = clipCountAtomic.get()
    val isDownmixingMultichannel: Boolean get() = activeInputChannels > 2

    /**
     * Off-thread UI/diagnostic snapshot built on-demand from volatile primitive fields —
     * NEVER allocates inside `queueInput()`.
     */
    val latestMetering: PcmMeteringSnapshot
        get() = pcmProcessor.buildMeteringSnapshot(
            audioSessionId = 0,
            dspMode = if (fullDryBypass) DspSelectionMode.BYPASS else DspSelectionMode.SOFTWARE_PCM,
        )

    override fun isActive(): Boolean = configured

    // Fixed-size pre-allocated scratch buffers (val: NEVER reallocated during audio callbacks)
    private val scratchFloats = FloatArray(FIXED_CHUNK_FRAMES * 2)
    private val frameChannelScratch = FloatArray(MAX_SUPPORTED_PCM_CHANNELS)

    internal val scratchCapacitySamples: Int get() = scratchFloats.size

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
        // Explicit bypass for compressed/encoded passthrough streams (AC-3, E-AC-3, DTS, etc.)
        val okEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!okEncoding) {
            configured = false
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        if (inputAudioFormat.channelCount !in 1..MAX_SUPPORTED_PCM_CHANNELS) {
            configured = false
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        activeInputChannels = inputAudioFormat.channelCount
        pcmProcessor.setSampleRate(inputAudioFormat.sampleRate.coerceAtLeast(8000))
        configured = true
        // Output stereo float/16-bit matching input encoding cleanly
        return AudioFormat(
            inputAudioFormat.sampleRate,
            2,
            inputAudioFormat.encoding,
        )
    }

    override fun onReset() {
        configured = false
        activeInputChannels = 2
        pcmProcessor.reset()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val t0 = System.nanoTime()
        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val inCh = inputAudioFormat.channelCount
        val bytesPerSample = if (isFloat) 4 else 2
        val bytesPerFrame = inCh * bytesPerSample
        if (bytesPerFrame <= 0) return

        val totalFrames = remaining / bytesPerFrame
        if (totalFrames <= 0) return

        val outBytes = totalFrames * 2 * bytesPerSample
        val outBuf = replaceOutputBuffer(outBytes).order(ByteOrder.nativeOrder())
        val includeLfe = includeLfeInDownmix

        var remainingFrames = totalFrames
        var callbackNanCount = 0L
        var callbackClipCount = 0L

        while (remainingFrames > 0) {
            val chunkFrames = min(remainingFrames, FIXED_CHUNK_FRAMES)
            val stereoSamples = chunkFrames * 2

            if (inCh == 2) {
                if (isFloat) {
                    for (i in 0 until stereoSamples) {
                        val raw = inputBuffer.float
                        if (!raw.isFinite()) {
                            callbackNanCount++
                            scratchFloats[i] = 0.0f
                        } else {
                            scratchFloats[i] = raw
                        }
                    }
                } else {
                    for (i in 0 until stereoSamples) {
                        scratchFloats[i] = inputBuffer.short * PCM16_INV_SCALE
                    }
                }
            } else if (inCh == 1) {
                var outIdx = 0
                if (isFloat) {
                    for (f in 0 until chunkFrames) {
                        val raw = inputBuffer.float
                        val v = if (!raw.isFinite()) {
                            callbackNanCount++
                            0.0f
                        } else {
                            raw
                        }
                        scratchFloats[outIdx++] = v
                        scratchFloats[outIdx++] = v
                    }
                } else {
                    for (f in 0 until chunkFrames) {
                        val v = inputBuffer.short * PCM16_INV_SCALE
                        scratchFloats[outIdx++] = v
                        scratchFloats[outIdx++] = v
                    }
                }
            } else {
                // Multichannel PCM (3..8 ch, including 5.1 and 7.1) -> ITU-R BS.775 peak-safe stereo downmix
                var outIdx = 0
                for (f in 0 until chunkFrames) {
                    if (isFloat) {
                        for (c in 0 until inCh) {
                            frameChannelScratch[c] = inputBuffer.float
                        }
                    } else {
                        for (c in 0 until inCh) {
                            frameChannelScratch[c] = inputBuffer.short * PCM16_INV_SCALE
                        }
                    }
                    callbackNanCount += HorusMultichannelDownmixer.downmixFloatFrame(
                        channels = frameChannelScratch,
                        channelCount = inCh,
                        includeLfe = includeLfe,
                        outStereo = scratchFloats,
                        outIndex = outIdx,
                    )
                    outIdx += 2
                }
            }

            // Zero-allocation in-place DSP processing (writes volatile telemetry only)
            pcmProcessor.processStereoInterleavedInPlace(
                buffer = scratchFloats,
                length = stereoSamples,
                bypass = fullDryBypass,
                eqBypass = eqBypass,
                safetyLimiterEnabled = safetyLimiterEnabled,
            )
            callbackNanCount += pcmProcessor.lastNanSanitizedCount
            callbackClipCount += pcmProcessor.lastClipCount

            if (isFloat) {
                for (i in 0 until stereoSamples) {
                    val v = scratchFloats[i]
                    outBuf.putFloat(if (v.isFinite()) v else 0.0f)
                }
            } else {
                for (i in 0 until stereoSamples) {
                    val v = scratchFloats[i]
                    val safe = if (v.isFinite()) v.coerceIn(-1.0f, 1.0f) else 0.0f
                    val quantized = (safe * 32767.0f).toInt().coerceIn(-32768, 32767)
                    outBuf.putShort(quantized.toShort())
                }
            }

            remainingFrames -= chunkFrames
        }

        outBuf.flip()
        framesProcessedAtomic.addAndGet(totalFrames.toLong())
        if (callbackNanCount > 0L) nanSanitizedCountAtomic.addAndGet(callbackNanCount)
        if (callbackClipCount > 0L) clipCountAtomic.addAndGet(callbackClipCount)
        lastCallbackDurationNs = (System.nanoTime() - t0).coerceAtLeast(0L)
    }
}
