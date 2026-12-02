package com.horus.audiocompanion.engine

import kotlin.math.ceil

data class LatencyPercentiles(
    val sampleCount: Int,
    val p50Ms: Int?,
    val p90Ms: Int?,
    val p95Ms: Int?,
    val p99Ms: Int?,
    val worstMs: Int?,
)

/**
 * Thread-safe integer bucket histogram for latency percentiles.
 * Returns null (NOT_MEASURED) when sampleCount == 0.
 */
object LatencyHistogram {
    private const val MAX_LATENCY_MS = 1000
    private val buckets = IntArray(MAX_LATENCY_MS + 1)
    private var totalSamples = 0
    private var worstLatency = 0

    @Synchronized
    fun record(latencyMs: Int) {
        if (latencyMs < 0) return
        val clamped = latencyMs.coerceIn(0, MAX_LATENCY_MS)
        buckets[clamped]++
        totalSamples++
        if (latencyMs > worstLatency) worstLatency = latencyMs
    }

    @Synchronized
    fun calculatePercentiles(): LatencyPercentiles {
        val count = totalSamples
        if (count == 0) return LatencyPercentiles(0, null, null, null, null, null)

        val t50 = ceil(count * 0.50).toInt().coerceAtLeast(1)
        val t90 = ceil(count * 0.90).toInt().coerceAtLeast(1)
        val t95 = ceil(count * 0.95).toInt().coerceAtLeast(1)
        val t99 = ceil(count * 0.99).toInt().coerceAtLeast(1)

        var sum = 0
        var p50 = -1
        var p90 = -1
        var p95 = -1
        var p99 = -1

        for (i in buckets.indices) {
            sum += buckets[i]
            if (p50 == -1 && sum >= t50) p50 = i
            if (p90 == -1 && sum >= t90) p90 = i
            if (p95 == -1 && sum >= t95) p95 = i
            if (p99 == -1 && sum >= t99) p99 = i
            if (p99 != -1) break
        }
        return LatencyPercentiles(count, p50, p90, p95, p99, worstLatency)
    }

    @Synchronized
    fun reset() {
        buckets.fill(0)
        totalSamples = 0
        worstLatency = 0
    }
}
