package com.horus.audiocompanion.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import com.horus.audiocompanion.audio.dsp.TruePeakDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * R-03 (ISS-02 & ISS-03) deterministic DSP verification suite covering:
 * - Silence, 1 kHz sine, 20 Hz–20 kHz sweep, impulse, white noise, -40 dBFS, hard-clipped input,
 *   DC offset, near-Nyquist (fs/4 ISP), NaN/±Inf/denormals.
 * - Variable/odd/oversized block sizes (> FIXED_CHUNK_FRAMES) proving zero-realloc chunking.
 * - Mono, Stereo, 5.1 (6 ch), and 7.1 (8 ch) peak-safe ITU-R BS.775 stereo downmix + compressed passthrough bypass.
 * - Rapid bypass transitions without clicks or NaN.
 * - ITU-R BS.1770-5 TruePeakLimiter -1.0 dBTP ceiling enforcement & zero audio-thread logging.
 */
@OptIn(UnstableApi::class)
class HorusDspTestVectorsTest {

    private fun appMainRoot(): File {
        val candidates = listOf(File("src/main"), File("app/src/main"))
        return candidates.first { it.exists() }
    }

    private fun floatBuf(samples: FloatArray): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(samples.size * 4).order(ByteOrder.nativeOrder())
        for (s in samples) buf.putFloat(s)
        buf.flip()
        return buf
    }

    private fun drainFloats(buf: ByteBuffer): FloatArray {
        val ordered = buf.order(ByteOrder.nativeOrder())
        val out = FloatArray(ordered.remaining() / 4)
        for (i in out.indices) out[i] = ordered.float
        return out
    }

    @Test
    fun testVectors_silence_1kSine_sweep_impulse_whiteNoise_lowLevel_clipped_dc_nearNyquist() {
        val sr = 48_000
        val proc = SoftwarePcmProcessor(sampleRate = sr, limiterCeilingDb = -1.0f)
        proc.updateFilters(FloatArray(10) { 0f }, preampDb = 0f, digitalGainDb = 0f)

        // 1. Silence
        val silence = FloatArray(1024)
        proc.processStereoInterleavedInPlace(silence)
        assertTrue(silence.all { it == 0.0f })
        assertTrue(proc.lastOutputPeakDbfs <= -119.0f)

        // 2. 1 kHz sine at -6 dBFS
        proc.reset()
        val sine = FloatArray(4096) { i -> (0.5f * sin(2.0 * PI * 1000.0 * (i / 2) / sr)).toFloat() }
        proc.processStereoInterleavedInPlace(sine)
        assertTrue(sine.all { it.isFinite() && abs(it) <= 1.0f })
        assertTrue(proc.lastOutputPeakDbfs in -8.0f..-4.0f)

        // 3. 20 Hz - 20 kHz log sweep
        proc.reset()
        proc.updateFilters(floatArrayOf(3f, 2f, 0f, 0f, 0f, 3f, 0f, 0f, -2f, -3f), preampDb = -2f, digitalGainDb = 4f)
        val sweepFrames = 12_000
        val sweep = FloatArray(sweepFrames * 2)
        val duration = sweepFrames.toDouble() / sr
        val k = ln(20_000.0 / 20.0) / duration
        for (n in 0 until sweepFrames) {
            val t = n.toDouble() / sr
            val phase = 2.0 * PI * 20.0 * (exp(k * t) - 1.0) / k
            val s = (0.35 * sin(phase)).toFloat()
            sweep[n * 2] = s
            sweep[n * 2 + 1] = s
        }
        proc.processStereoInterleavedInPlace(sweep)
        assertTrue(sweep.all { it.isFinite() && abs(it) <= 1.0f })
        assertTrue("Sweep true-peak must stay <= -0.95 dBTP, got ${proc.lastOutputTruePeakDbfs}", proc.lastOutputTruePeakDbfs <= -0.95f)

        // 4. Dirac impulse BIBO stability & tail decay
        proc.reset()
        val impulse = FloatArray(4096 * 2)
        impulse[0] = 1.0f
        impulse[1] = 1.0f
        proc.processStereoInterleavedInPlace(impulse)
        assertTrue(impulse.all { it.isFinite() && abs(it) <= 1.0f })
        val tailPeak = impulse.takeLast(256).maxOf { abs(it) }
        assertTrue("Impulse tail must decay stably (< 1e-3), got $tailPeak", tailPeak < 1e-3f)

        // 5. White noise with +18 dB boost into TruePeakLimiter
        proc.reset()
        proc.updateFilters(FloatArray(10) { 0f }, preampDb = 0f, digitalGainDb = 18.0f)
        var seed = 0x13579BDF
        val noise = FloatArray(8192) {
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            ((seed.toUInt().toFloat() / UInt.MAX_VALUE.toFloat()) * 2.0f) - 1.0f
        }
        proc.processStereoInterleavedInPlace(noise)
        assertTrue(noise.all { it.isFinite() && abs(it) <= 1.0f })
        assertTrue(proc.lastOutputTruePeakDbfs <= -0.95f)
        assertTrue(proc.lastGainReductionDb > 6.0f)

        // 6. -40 dBFS low-level signal (must pass cleanly without gating/killing)
        proc.reset()
        proc.updateFilters(FloatArray(10) { 0f }, preampDb = 0f, digitalGainDb = 0f)
        val lowAmp = 10.0.pow(-40.0 / 20.0).toFloat()
        val lowSig = FloatArray(2048) { i -> (lowAmp * sin(2.0 * PI * 1000.0 * (i / 2) / sr)).toFloat() }
        proc.processStereoInterleavedInPlace(lowSig)
        assertTrue(proc.lastOutputPeakDbfs in -42.0f..-38.5f)

        // 7. Hard-clipped +6 dBFS input (amplitude 2.0) -> constrained to <= -1.0 dBTP
        proc.reset()
        val clipped = FloatArray(4096) { i -> (2.0f * sin(2.0 * PI * 440.0 * (i / 2) / sr)).toFloat() }
        proc.processStereoInterleavedInPlace(clipped)
        assertTrue(clipped.all { it.isFinite() && abs(it) <= 1.0f })
        assertTrue("Clipped input true-peak must stay <= -0.95 dBTP, got ${proc.lastOutputTruePeakDbfs}", proc.lastOutputTruePeakDbfs <= -0.95f)

        // 8. DC offset (+0.95) -> constrained safely below ceiling
        proc.reset()
        val dc = FloatArray(2048) { 0.95f }
        proc.processStereoInterleavedInPlace(dc)
        assertTrue(dc.all { it.isFinite() && abs(it) <= 1.0f })
        assertTrue(proc.lastOutputTruePeakDbfs <= -0.95f)

        // 9. Near-Nyquist fs/4 inter-sample peak (+3 dBTP pattern: +1, +1, -1, -1)
        proc.reset()
        val isp = FloatArray(4096)
        val pattern = floatArrayOf(0.95f, 0.95f, -0.95f, -0.95f)
        for (f in 0 until 2048) {
            val v = pattern[f % 4]
            isp[f * 2] = v
            isp[f * 2 + 1] = v
        }
        proc.processStereoInterleavedInPlace(isp)
        val postTpMeter = TruePeakDetector(sr)
        val measuredDbTp = postTpMeter.measureStereoInterleavedDbTp(isp)
        assertTrue("fs/4 ISP true-peak must be controlled <= -0.90 dBTP, got $measuredDbTp", measuredDbTp <= -0.90f)
    }

    @Test
    fun nanInfDenormalInjection_andOversizedOddBlockChunking_neverReallocateScratchBuffers() {
        val media3 = HorusMedia3AudioProcessor()
        media3.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        media3.flush()

        val initialMedia3Scratch = media3.scratchCapacitySamples
        val initialPcmScratch = media3.pcmProcessor.scratchCapacitySamples
        assertEquals(HorusMedia3AudioProcessor.FIXED_CHUNK_FRAMES * 2, initialMedia3Scratch)
        assertEquals(SoftwarePcmProcessor.FIXED_CHUNK_STEREO_SAMPLES, initialPcmScratch)

        // Oversized odd frame count (3007 frames > 1024 fixed chunk size) containing NaN, ±Inf, denormals
        val frames = 3007
        val input = FloatArray(frames * 2) { i ->
            when (i) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                2 -> Float.NEGATIVE_INFINITY
                3 -> 1.0e-35f // denormal
                else -> (0.25f * sin(2.0 * PI * 1000.0 * (i / 2) / 48_000.0)).toFloat()
            }
        }

        media3.queueInput(floatBuf(input))
        val out = drainFloats(media3.output)

        assertEquals(frames * 2, out.size)
        assertTrue("All output samples must be finite and in [-1, 1]", out.all { it.isFinite() && abs(it) <= 1.0f })
        assertTrue("NaN/Inf sanitization counter must record >= 3 events", media3.nanSanitizedCount >= 3L)
        assertEquals(frames.toLong(), media3.framesProcessed)
        assertEquals("Media3 scratch buffer must NEVER dynamically grow", initialMedia3Scratch, media3.scratchCapacitySamples)
        assertEquals("SoftwarePcmProcessor wetScratch must NEVER dynamically grow", initialPcmScratch, media3.pcmProcessor.scratchCapacitySamples)
    }

    @Test
    fun multichannelDownmix_monoStereo51And71_arePeakSafeAndCompressedPassthroughStillBypasses() {
        val sr = 48_000

        // Verify pure ITU-R BS.775 downmix peak safety & center -3 dB weighting
        val outStereo = FloatArray(2)

        // 5.1 coherent full-scale [1, 1, 1, 1, 1, 1] -> peak-safe <= 1.0f
        HorusMultichannelDownmixer.downmixFloatFrame(
            channels = floatArrayOf(1f, 1f, 1f, 1f, 1f, 1f),
            channelCount = 6,
            includeLfe = true,
            outStereo = outStereo,
            outIndex = 0,
        )
        assertTrue("5.1 full-scale downmix must never exceed 1.0f (got ${outStereo[0]})", abs(outStereo[0]) <= 1.0001f)
        assertEquals(outStereo[0], outStereo[1], 1e-6f)

        // 5.1 center-only vs front-left-only ratio must equal -3.01 dB (0.7071)
        val centerOnly = FloatArray(2)
        HorusMultichannelDownmixer.downmixFloatFrame(
            channels = floatArrayOf(0f, 0f, 1f, 0f, 0f, 0f),
            channelCount = 6,
            includeLfe = true,
            outStereo = centerOnly,
            outIndex = 0,
        )
        val leftOnly = FloatArray(2)
        HorusMultichannelDownmixer.downmixFloatFrame(
            channels = floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f),
            channelCount = 6,
            includeLfe = true,
            outStereo = leftOnly,
            outIndex = 0,
        )
        assertEquals(HorusMultichannelDownmixer.CENTER_AND_SURROUND_GAIN, centerOnly[0] / leftOnly[0], 1e-4f)
        assertEquals(centerOnly[0], centerOnly[1], 1e-6f)

        // 7.1 coherent full-scale [1..1] -> peak-safe <= 1.0f
        HorusMultichannelDownmixer.downmixFloatFrame(
            channels = floatArrayOf(1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f),
            channelCount = 8,
            includeLfe = true,
            outStereo = outStereo,
            outIndex = 0,
        )
        assertTrue("7.1 full-scale downmix must never exceed 1.0f (got ${outStereo[0]})", abs(outStereo[0]) <= 1.0001f)

        // End-to-end HorusMedia3AudioProcessor configure + queueInput for 1ch, 2ch, 6ch (5.1), 8ch (7.1)
        for (ch in listOf(1, 2, 6, 8)) {
            val proc = HorusMedia3AudioProcessor()
            val outFmt = proc.configure(AudioFormat(sr, ch, C.ENCODING_PCM_FLOAT))
            proc.flush()
            assertEquals(2, outFmt.channelCount)
            assertEquals(ch, proc.activeInputChannels)
            assertEquals(ch > 2, proc.isDownmixingMultichannel)

            val frames = 1500 // spans multiple fixed chunks
            val interleaved = FloatArray(frames * ch) { idx ->
                val f = idx / ch
                (0.75f * sin(2.0 * PI * 1000.0 * f / sr)).toFloat()
            }
            proc.queueInput(floatBuf(interleaved))
            val stereoOut = drainFloats(proc.output)
            assertEquals(frames * 2, stereoOut.size)
            assertTrue("Channel count $ch produced non-finite or clipped output", stereoOut.all { it.isFinite() && abs(it) <= 1.0f })
            val rms = sqrt(stereoOut.map { it * it.toDouble() }.average())
            assertTrue("Channel count $ch downmix must preserve audible signal (rms=$rms)", rms > 0.1)
        }

        // PCM16 5.1 downmix also works cleanly with saturation clamping
        val proc16 = HorusMedia3AudioProcessor()
        val fmt16 = proc16.configure(AudioFormat(sr, 6, C.ENCODING_PCM_16BIT))
        proc16.flush()
        assertEquals(2, fmt16.channelCount)
        val pcm16In = ByteBuffer.allocateDirect(512 * 6 * 2).order(ByteOrder.nativeOrder())
        for (f in 0 until 512) {
            val s = (16000 * sin(2.0 * PI * 440.0 * f / sr)).toInt().toShort()
            repeat(6) { pcm16In.putShort(s) }
        }
        pcm16In.flip()
        proc16.queueInput(pcm16In)
        assertEquals(512 * 2 * 2, proc16.output.remaining())

        // Compressed passthrough (AC-3) MUST still throw UnhandledAudioFormatException (explicit bypass)
        val passProc = HorusMedia3AudioProcessor()
        try {
            passProc.configure(AudioFormat(sr, 6, C.ENCODING_AC3))
            fail("Expected UnhandledAudioFormatException for compressed AC-3 passthrough")
        } catch (_: AudioProcessor.UnhandledAudioFormatException) {
            // Expected
        }
    }

    @Test
    fun rapidBypassTransitions_produceNoClicksOrNan_andAudioCallbackContainsZeroLogging() {
        val sr = 48_000
        val proc = SoftwarePcmProcessor(sampleRate = sr, limiterCeilingDb = -1.0f)
        proc.updateFilters(floatArrayOf(4f, 2f, 0f, 0f, 0f, 3f, 0f, 0f, 2f, 2f), preampDb = -2f, digitalGainDb = 6f)

        var phase = 0.0
        val phaseInc = 2.0 * PI * 440.0 / sr
        var prevL = 0f
        var maxDelta = 0f

        for (block in 0 until 20) {
            val bypass = (block % 2) == 1
            val buf = FloatArray(256)
            for (f in 0 until 128) {
                val s = (0.25 * sin(phase)).toFloat()
                buf[f * 2] = s
                buf[f * 2 + 1] = s
                phase += phaseInc
            }
            proc.processStereoInterleavedInPlace(buf, bypass = bypass)
            assertTrue(buf.all { it.isFinite() && abs(it) <= 1.0f })
            for (f in 0 until 128) {
                val d = abs(buf[f * 2] - prevL)
                if (block > 0 && d > maxDelta) maxDelta = d
                prevL = buf[f * 2]
            }
        }
        assertTrue("Rapid bypass transitions should crossfade smoothly without hard step clicks (maxDelta=$maxDelta)", maxDelta < 0.35f)

        // Static real-time hygiene audit: HorusMedia3AudioProcessor.kt code must have ZERO HorusLog calls or scratch reallocation
        val rawSrc = File(appMainRoot(), "java/com/horus/audiocompanion/audio/HorusMedia3AudioProcessor.kt").readText()
        val codeOnly = Regex("""/\*[\s\S]*?\*/""").replace(rawSrc, "").lines().joinToString("\n") { line ->
            val idx = line.indexOf("//")
            if (idx >= 0) line.substring(0, idx) else line
        }
        assertFalse("Real-time audio processor must NOT call HorusLog", codeOnly.contains("HorusLog."))
        assertFalse("Real-time audio processor must NOT call android.util.Log", codeOnly.contains("android.util.Log"))
        assertTrue("scratchFloats must be an immutable val fixed array", codeOnly.contains("private val scratchFloats = FloatArray("))
        val queueInputBody = codeOnly.substringAfter("override fun queueInput(")
        assertFalse("queueInput() must NEVER allocate FloatArray", queueInputBody.contains("FloatArray("))
        assertFalse("queueInput() must NEVER allocate PcmMeteringSnapshot", queueInputBody.contains("PcmMeteringSnapshot("))
    }
}
