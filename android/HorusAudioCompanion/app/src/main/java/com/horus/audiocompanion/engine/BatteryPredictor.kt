package com.horus.audiocompanion.engine

import kotlin.math.abs

data class BatterySample(
    val elapsedMs: Long,
    val levelPercent: Int,
)

data class BatteryEtaEstimate(
    val text: String,
    val confidence: String, // NONE, LOW, MEDIUM, HIGH
)

/**
 * Per-earbud battery drain & ETA estimator.
 * Separates `observe(...)` from `estimate(...)`, uses monotonic elapsed time,
 * requires >= 5 valid samples over >= 10 minutes with real drain before reporting ETA.
 */
class BatteryPredictor(
    private val minSamples: Int = 5,
    private val minObservationMs: Long = 10 * 60_000L,
    private val maxStaleMs: Long = 60_000L,
) {
    private val samples = mutableListOf<BatterySample>()
    private var lastCharging: Boolean = false
    private var lastLevel: Int? = null
    private var lastElapsedMs: Long = 0L

    fun observe(levelPercent: Int?, charging: Boolean, monotonicElapsedMs: Long, isStale: Boolean = false) {
        if (levelPercent == null || isStale) return
        lastLevel = levelPercent
        lastElapsedMs = monotonicElapsedMs
        lastCharging = charging

        if (charging) {
            samples.clear()
            return
        }
        val prev = samples.lastOrNull()
        if (prev != null && levelPercent > prev.levelPercent) {
            samples.clear()
        }
        if (prev == null || prev.elapsedMs != monotonicElapsedMs || prev.levelPercent != levelPercent) {
            samples.add(BatterySample(monotonicElapsedMs, levelPercent))
            if (samples.size > 120) samples.removeAt(0)
        }
    }

    fun estimate(currentElapsedMs: Long): BatteryEtaEstimate {
        val lvl = lastLevel ?: return BatteryEtaEstimate("Not Available", "NONE")
        if ((currentElapsedMs - lastElapsedMs) > maxStaleMs) {
            return BatteryEtaEstimate("Stale data", "NONE")
        }
        if (lastCharging) {
            return BatteryEtaEstimate("Charging ($lvl%)", "HIGH")
        }
        if (samples.size < minSamples) {
            return BatteryEtaEstimate("Insufficient data (${samples.size}/$minSamples)", "NONE")
        }
        val spanMs = samples.last().elapsedMs - samples.first().elapsedMs
        if (spanMs < minObservationMs) {
            return BatteryEtaEstimate("Insufficient window (<10m)", "NONE")
        }

        // Linear regression slope (%/ms)
        val t0 = samples.first().elapsedMs
        val n = samples.size.toDouble()
        var sumT = 0.0
        var sumY = 0.0
        var sumTY = 0.0
        var sumT2 = 0.0
        for (s in samples) {
            val tMin = (s.elapsedMs - t0) / 60_000.0
            val y = s.levelPercent.toDouble()
            sumT += tMin
            sumY += y
            sumTY += tMin * y
            sumT2 += tMin * tMin
        }
        val den = (n * sumT2) - (sumT * sumT)
        if (abs(den) < 1e-9) return BatteryEtaEstimate("Insufficient data", "NONE")
        val slopePerMin = ((n * sumTY) - (sumT * sumY)) / den
        if (slopePerMin >= -1e-4) {
            return BatteryEtaEstimate("Observing drain...", "LOW")
        }

        val remainingMinutes = (lvl / (-slopePerMin)).toInt().coerceAtLeast(1)
        val hours = remainingMinutes / 60
        val mins = remainingMinutes % 60
        val conf = if (samples.size >= 15 && spanMs >= 20 * 60_000L) "HIGH" else "MEDIUM"
        val txt = if (hours > 0) "Est. ${hours}h ${mins}m" else "Est. ${mins}m"
        return BatteryEtaEstimate(txt, conf)
    }
}
