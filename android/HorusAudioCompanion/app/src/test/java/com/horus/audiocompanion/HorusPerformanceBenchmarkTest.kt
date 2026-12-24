package com.horus.audiocompanion

import com.horus.audiocompanion.audio.HorusDspPreset
import com.horus.audiocompanion.audio.SoftwarePcmProcessor
import com.horus.audiocompanion.engine.LockFreeAudioRingBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class HorusPerformanceBenchmarkTest {

    @Test
    fun dsp512FrameProcessingAndRingBufferZeroUnderrunsMeetBudget() {
        val proc = SoftwarePcmProcessor(sampleRate = 48000, limiterCeilingDb = -1.0f)
        proc.updateFilters(HorusDspPreset.OPEN_FIT_BALANCED.bandsDb, preampDb = -2.0f, digitalGainDb = 0.0f)

        val block = FloatArray(1024) { idx ->
            (0.5 * sin(2.0 * PI * 1000.0 * (idx / 2) / 48000.0)).toFloat()
        }
        // Warmup (allow HotSpot C2 tier-4 compilation before measuring)
        repeat(300) { proc.processStereoInterleaved(block, bypass = false) }

        val blocks = 200
        val t0 = System.nanoTime()
        var anyClip = false
        repeat(blocks) {
            val snap = proc.processStereoInterleaved(block, bypass = false)
            if (snap.clippingDetected) anyClip = true
        }
        val totalMs = (System.nanoTime() - t0) / 1_000_000.0
        val avgMsPerBlock = totalMs / blocks
        assertFalse(anyClip)
        // 512 frames @ 48 kHz = 10.67 ms real-time budget; processing must stay well below 2.0 ms/block on JVM
        assertTrue("Avg DSP time $avgMsPerBlock ms/block exceeded 2.0 ms budget", avgMsPerBlock < 2.0)

        // Ring buffer 10,000-frame SPSC zero-underrun benchmark
        val rb = LockFreeAudioRingBuffer(capacity = 64, frameSizeBytes = 2048)
        val src = ByteArray(2048) { 1 }
        val dst = ByteArray(2048)
        var underruns = 0
        repeat(10_000) {
            assertTrue(rb.write(src, 2048))
            if (rb.read(dst) != 2048) underruns++
        }
        assertEquals(0, underruns)
    }
}
