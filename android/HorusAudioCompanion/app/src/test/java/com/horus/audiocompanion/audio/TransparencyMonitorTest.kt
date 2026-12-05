package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class TransparencyMonitorTest {
    @Test
    fun spscRingBuffer_concurrentTwoThreadStressPreservesSequenceAndOrder() {
        val ring = SpscFloatRingBuffer(1024)
        val totalFrames = 250_000
        val chunkSize = 64
        val received = AtomicInteger(0)
        var mismatch = false

        val producer = thread(start = true) {
            val buf = FloatArray(chunkSize)
            var sent = 0
            while (sent < totalFrames) {
                val n = minOf(chunkSize, totalFrames - sent)
                for (i in 0 until n) buf[i] = (sent + i).toFloat()
                val w = ring.write(buf, n)
                sent += w
                if (w == 0) Thread.yield()
            }
        }

        val consumer = thread(start = true) {
            val out = FloatArray(chunkSize)
            var expected = 0
            while (expected < totalFrames) {
                val r = ring.read(out, chunkSize)
                for (i in 0 until r) {
                    if (out[i] != expected.toFloat()) {
                        mismatch = true
                        break
                    }
                    expected++
                }
                if (r == 0) Thread.yield()
            }
            received.set(expected)
        }

        producer.join(5000)
        consumer.join(5000)
        assertEquals(totalFrames, received.get())
        assertTrue("Expected zero SPSC data corruption", !mismatch)
    }

    @Test
    fun highPassFilter_attenuatesDcOffset() {
        val hpf = OnePoleHighPassFilter(cutoffHz = 120.0, sampleRate = 48000)
        val dc = FloatArray(2048) { 0.8f }
        hpf.processInPlace(dc, dc.size)
        assertTrue("Expected DC tail near 0, got ${dc.last()}", kotlin.math.abs(dc.last()) < 0.05f)
    }

    @Test
    fun latencyStats_computesMedianP95P99AndClassifiesHonestly() {
        val samples = DoubleArray(20) { (it + 1).toDouble() }
        val (med, p95, p99) = TransparencyLatencyStats.summarizeArray(samples, samples.size)
        assertTrue(med in 9.0..11.0)
        assertTrue(p95 >= med)
        assertTrue(p99 >= p95)
        assertEquals(
            TransparencyLatencyClass.SOFTWARE_PIPELINE_CYCLE_ESTIMATE,
            TransparencyLatencyStats.classifySoftwareCycle(15.0),
        )
        assertEquals(
            TransparencyLatencyClass.HIGH_SOFTWARE_CYCLE,
            TransparencyLatencyStats.classifySoftwareCycle(85.0),
        )
        assertEquals(
            TransparencyLatencyClass.UNVERIFIED,
            TransparencyLatencyStats.classifySoftwareCycle(0.0),
        )
    }
}
