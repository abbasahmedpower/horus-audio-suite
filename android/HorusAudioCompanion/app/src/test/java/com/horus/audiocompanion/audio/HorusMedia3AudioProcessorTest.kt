package com.horus.audiocompanion.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class HorusMedia3AudioProcessorTest {
    @Test
    fun media3Processor_measurablyIncreasesRmsAndPeakWhenMaxBoostEnabled() {
        val sr = 48000
        val frames = 1024
        val proc = HorusMedia3AudioProcessor()
        proc.configure(AudioFormat(sr, 2, C.ENCODING_PCM_FLOAT))
        proc.flush()

        // Generate 1 kHz stereo sine at 0.10 amplitude (-20 dBFS)
        val inBuf = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        var inSumSq = 0.0
        for (f in 0 until frames) {
            val s = (0.10f * sin(2.0 * PI * 1000.0 * f / sr)).toFloat()
            inBuf.putFloat(s)
            inBuf.putFloat(s)
            inSumSq += (s * s) * 2.0
        }
        inBuf.flip()
        val inRms = sqrt(inSumSq / (frames * 2))

        // Enable MaxBoost (+12 dB) with EQ bypassed (eqBypass = true)
        proc.updateDsp(
            bandsDb = FloatArray(10) { 0f },
            preampDb = 0f,
            digitalGainDb = 12.0f,
            eqBypass = true,
            fullDryBypass = false,
            safetyLimiterEnabled = true,
        )
        proc.queueInput(inBuf)
        val outBuf = proc.output.order(ByteOrder.nativeOrder())

        var outSumSq = 0.0
        var outPeak = 0f
        var count = 0
        while (outBuf.remaining() >= 4) {
            val v = outBuf.float
            assertTrue(v.isFinite() && abs(v) <= 1.0f)
            outSumSq += v * v
            outPeak = maxOf(outPeak, abs(v))
            count++
        }
        val outRms = sqrt(outSumSq / count.coerceAtLeast(1))
        assertTrue("Expected Media3 output RMS to increase significantly ($outRms vs $inRms)", outRms > inRms * 2.5)
        assertTrue("Expected Media3 output peak <= 1.0f, got $outPeak", outPeak <= 1.0f)
    }
}
