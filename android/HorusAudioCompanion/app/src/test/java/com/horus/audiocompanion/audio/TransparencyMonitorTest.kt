package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransparencyMonitorTest {
    @Test
    fun spscRingBuffer_preservesOrderAndBoundedCapacity() {
        val ring = SpscFloatRingBuffer(1024)
        val input = FloatArray(128) { it.toFloat() }
        assertEquals(128, ring.write(input, 128))
        assertEquals(128, ring.availableToRead())

        val out = FloatArray(128)
        assertEquals(128, ring.read(out, 128))
        assertEquals(0, ring.availableToRead())
        assertEquals(42.0f, out[42], 1e-6f)
    }

    @Test
    fun highPassFilter_attenuatesDcOffset() {
        val hpf = OnePoleHighPassFilter(cutoffHz = 120.0, sampleRate = 48000)
        val dc = FloatArray(2048) { 0.8f }
        hpf.processInPlace(dc, dc.size)
        assertTrue("Expected DC tail near 0, got ${dc.last()}", kotlin.math.abs(dc.last()) < 0.05f)
    }

    @Test
    fun latencyStats_computesMedianP95P99AndClassifies() {
        val samples = (1..20).map { it.toDouble() }
        val (med, p95, p99) = TransparencyLatencyStats.summarize(samples)
        assertTrue(med in 9.0..11.0)
        assertTrue(p95 >= med)
        assertTrue(p99 >= p95)
        assertEquals(TransparencyLatencyClass.LOW_LATENCY_VERIFIED, TransparencyLatencyStats.classify(15.0))
        assertEquals(TransparencyLatencyClass.HIGH_LATENCY, TransparencyLatencyStats.classify(85.0))
        assertEquals(TransparencyLatencyClass.NOT_MEASURED, TransparencyLatencyStats.classify(0.0))
    }
}
