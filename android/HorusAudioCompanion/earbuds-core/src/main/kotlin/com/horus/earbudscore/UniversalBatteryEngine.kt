package com.horus.earbudscore

/**
 * WP-03.01 Universal Telemetry Engine — 5-State Battery Truth & Multi-Source Waterfall.
 * - Never substitutes 0 for null/unknown.
 * - Never averages conflicting sources; retains both records and selects by freshness + confidence.
 * - Explicitly models three physical charging case realities.
 */
enum class BatteryComponent {
    LEFT_EARBUD,
    RIGHT_EARBUD,
    CHARGING_CASE,
    HEADPHONE,
    SPEAKER,
    UNKNOWN_COMPONENT,
}

enum class BatteryFreshness {
    LIVE,
    RECENT,
    STALE,
    UNAVAILABLE,
    NOT_SUPPORTED,
}

enum class ChargingCaseType {
    INDEPENDENTLY_OBSERVABLE,
    RELAYED_THROUGH_EARBUDS,
    CASE_BATTERY_NOT_EXPOSED,
}

data class BatteryReading(
    val component: BatteryComponent,
    val percent: Int?,
    val isCharging: Boolean?,
    val source: TelemetrySource,
    val observedAtEpochMs: Long?,
    val elapsedRealtimeMs: Long? = null,
    val confidence: Float? = null,
    val freshness: BatteryFreshness,
    val statusNote: String? = null,
) {
    init {
        if (percent != null) {
            require(percent in 0..100) { "Battery percent must be 0..100 or null, got $percent" }
        }
    }

    val isNumericAvailable: Boolean get() = percent != null && freshness != BatteryFreshness.UNAVAILABLE && freshness != BatteryFreshness.NOT_SUPPORTED
}

data class AggregatedBatteryComponent(
    val component: BatteryComponent,
    val selected: BatteryReading,
    val allObservedReadings: List<BatteryReading>,
    val hasSourceConflict: Boolean,
)

class MultiSourceBatteryAggregator(
    private val liveWindowMs: Long = 30_000L,
    private val recentWindowMs: Long = 5L * 60L * 1000L,
    private val conflictThresholdPercent: Int = 10,
) {
    private val readingsByComponent = linkedMapOf<BatteryComponent, MutableMap<TelemetrySource, BatteryReading>>()

    fun record(reading: BatteryReading) {
        val safePercent = reading.percent?.takeIf { it in 0..100 }
        val normalized = if (reading.percent != null && safePercent == null) {
            reading.copy(percent = null, freshness = BatteryFreshness.UNAVAILABLE, statusNote = "INVALID_PERCENT_REJECTED")
        } else {
            reading
        }
        val map = readingsByComponent.getOrPut(normalized.component) { linkedMapOf() }
        map[normalized.source] = normalized
    }

    fun recordCaseNotExposed(source: TelemetrySource = TelemetrySource.UNKNOWN) {
        record(
            BatteryReading(
                component = BatteryComponent.CHARGING_CASE,
                percent = null,
                isCharging = null,
                source = source,
                observedAtEpochMs = null,
                freshness = BatteryFreshness.NOT_SUPPORTED,
                statusNote = "CASE_BATTERY_NOT_EXPOSED",
            ),
        )
    }

    fun evaluateComponent(
        component: BatteryComponent,
        nowEpochMs: Long,
        isConnected: Boolean,
        caseType: ChargingCaseType = ChargingCaseType.RELAYED_THROUGH_EARBUDS,
    ): AggregatedBatteryComponent {
        if (component == BatteryComponent.CHARGING_CASE && caseType == ChargingCaseType.CASE_BATTERY_NOT_EXPOSED) {
            val notExposed = BatteryReading(
                component = BatteryComponent.CHARGING_CASE,
                percent = null,
                isCharging = null,
                source = TelemetrySource.UNKNOWN,
                observedAtEpochMs = null,
                freshness = BatteryFreshness.NOT_SUPPORTED,
                statusNote = "CASE_BATTERY_NOT_EXPOSED",
            )
            return AggregatedBatteryComponent(component, notExposed, listOf(notExposed), false)
        }

        val rawList = readingsByComponent[component]?.values?.toList().orEmpty()
        if (rawList.isEmpty()) {
            val unavailable = BatteryReading(
                component = component,
                percent = null,
                isCharging = null,
                source = TelemetrySource.UNKNOWN,
                observedAtEpochMs = null,
                freshness = BatteryFreshness.UNAVAILABLE,
                statusNote = if (isConnected) "NOT_REPORTED" else "DEVICE_DISCONNECTED",
            )
            return AggregatedBatteryComponent(component, unavailable, emptyList(), false)
        }

        val evaluated = rawList.map { r ->
            val computedFreshness = computeFreshness(r, nowEpochMs, isConnected)
            r.copy(freshness = computedFreshness)
        }

        val numericReadings = evaluated.filter { it.percent != null }
        val hasConflict = if (numericReadings.size >= 2) {
            val minPct = numericReadings.minOf { it.percent!! }
            val maxPct = numericReadings.maxOf { it.percent!! }
            (maxPct - minPct) >= conflictThresholdPercent
        } else {
            false
        }

        val selected = evaluated.sortedWith(
            compareByDescending<BatteryReading> { freshnessRank(it.freshness) }
                .thenByDescending { it.percent != null }
                .thenByDescending { it.confidence ?: 0.5f }
                .thenByDescending { it.observedAtEpochMs ?: Long.MIN_VALUE },
        ).first()

        return AggregatedBatteryComponent(
            component = component,
            selected = selected,
            allObservedReadings = evaluated,
            hasSourceConflict = hasConflict,
        )
    }

    fun clear() = readingsByComponent.clear()

    private fun computeFreshness(reading: BatteryReading, nowEpochMs: Long, isConnected: Boolean): BatteryFreshness {
        if (reading.freshness == BatteryFreshness.NOT_SUPPORTED) return BatteryFreshness.NOT_SUPPORTED
        if (reading.percent == null) return BatteryFreshness.UNAVAILABLE
        val obs = reading.observedAtEpochMs ?: return BatteryFreshness.STALE
        if (!isConnected) return BatteryFreshness.STALE
        val age = (nowEpochMs - obs).coerceAtLeast(0L)
        return when {
            age <= liveWindowMs -> BatteryFreshness.LIVE
            age <= recentWindowMs -> BatteryFreshness.RECENT
            else -> BatteryFreshness.STALE
        }
    }

    private fun freshnessRank(f: BatteryFreshness): Int = when (f) {
        BatteryFreshness.LIVE -> 5
        BatteryFreshness.RECENT -> 4
        BatteryFreshness.STALE -> 3
        BatteryFreshness.UNAVAILABLE -> 2
        BatteryFreshness.NOT_SUPPORTED -> 1
    }
}
