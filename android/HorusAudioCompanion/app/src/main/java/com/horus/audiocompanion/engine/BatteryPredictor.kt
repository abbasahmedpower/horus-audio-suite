package com.horus.audiocompanion.engine

/**
 * Per-earbud battery drain & remaining runtime predictor.
 * Uses monotonic timestamps, ignores stale readings, and reports "Insufficient data"
 * until >= 2 valid decreasing readings are observed.
 */
class BatteryPredictor(private val maxStaleMs: Long = 60_000L) {
    private var startLevel: Int? = null
    private var startTimeMs: Long = 0L
    private var lastValidTimeMs: Long = 0L

    fun update(levelPercent: Int?, charging: Boolean, monotonicNowMs: Long, isStale: Boolean = false): String {
        if (levelPercent == null) return "Not Available"
        if (isStale || (lastValidTimeMs > 0L && (monotonicNowMs - lastValidTimeMs) > maxStaleMs && levelPercent == startLevel)) {
            return "Stale data"
        }
        lastValidTimeMs = monotonicNowMs

        if (charging) {
            startLevel = null
            startTimeMs = 0L
            return "Charging ($levelPercent%)"
        }
        if (startLevel == null || levelPercent > startLevel!!) {
            startLevel = levelPercent
            startTimeMs = monotonicNowMs
            return "Insufficient data"
        }
        val dropped = startLevel!! - levelPercent
        val elapsedMs = monotonicNowMs - startTimeMs
        if (dropped <= 0 || elapsedMs < 60_000L) {
            return "Insufficient data"
        }
        val msPerPercent = elapsedMs.toDouble() / dropped
        val remainingMinutes = ((msPerPercent * levelPercent) / 60_000.0).toInt()
        val hours = remainingMinutes / 60
        val mins = remainingMinutes % 60
        return if (hours > 0) "Est. ${hours}h ${mins}m" else "Est. ${mins}m"
    }
}
