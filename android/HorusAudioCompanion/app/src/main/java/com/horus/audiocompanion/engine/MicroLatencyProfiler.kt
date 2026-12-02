package com.horus.audiocompanion.engine

import java.util.Arrays
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

/**
 * Nanosecond-precision software latency profiler.
 * Tracks populated sample count so empty zero slots are NEVER included in percentiles.
 */
class MicroLatencyProfiler(private val bufferSize: Int = 2000) {
    private val latencyBuffer = LongArray(bufferSize)
    private val writeIndex = AtomicInteger(0)
    private val sampleCount = AtomicInteger(0)

    @Synchronized
    fun recordSample(startNanoTime: Long) {
        val currentLatency = (System.nanoTime() - startNanoTime).coerceAtLeast(0L)
        val index = (writeIndex.getAndIncrement() and Int.MAX_VALUE) % bufferSize
        latencyBuffer[index] = currentLatency
        if (sampleCount.get() < bufferSize) {
            sampleCount.incrementAndGet()
        }
    }

    @Synchronized
    fun getPercentileMs(percentile: Double): Double? {
        val count = sampleCount.get()
        if (count == 0) return null
        val snapshot = latencyBuffer.copyOf(count)
        snapshot.sort()
        val rank = ceil((percentile / 100.0) * count).toInt().coerceIn(1, count) - 1
        return snapshot[rank] / 1_000_000.0
    }

    @Synchronized
    fun reset() {
        writeIndex.set(0)
        sampleCount.set(0)
        Arrays.fill(latencyBuffer, 0L)
    }
}
