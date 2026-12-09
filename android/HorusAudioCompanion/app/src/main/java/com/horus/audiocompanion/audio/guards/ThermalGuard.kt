package com.horus.audiocompanion.audio.guards

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThermalLevel {
    NONE,
    LIGHT,
    MODERATE,
    SEVERE,
    CRITICAL,
}

data class ThermalLoadPolicy(
    val level: ThermalLevel,
    val allowVisualizer: Boolean,
    val maxEqBands: Int,
    val maxBoostCapDb: Float,
)

/**
 * Scales DSP & UI visualizer load down gracefully when Android thermal status escalates.
 */
class ThermalGuard : HorusGuard {
    override val id: GuardId = GuardId.THERMAL

    private val _status = MutableStateFlow(
        GuardStatus(
            id = id,
            title = "ThermalGuard",
            severity = GuardSeverity.OK,
            summary = "Thermal headroom nominal (full 10-band DSP + visualizer)",
            metric = "NONE",
        ),
    )
    override val status: StateFlow<GuardStatus> = _status.asStateFlow()

    fun evaluate(level: ThermalLevel, nowMs: Long = System.currentTimeMillis()): ThermalLoadPolicy {
        val policy = when (level) {
            ThermalLevel.NONE, ThermalLevel.LIGHT -> ThermalLoadPolicy(
                level = level,
                allowVisualizer = true,
                maxEqBands = 10,
                maxBoostCapDb = 64.0f,
            )
            ThermalLevel.MODERATE -> ThermalLoadPolicy(
                level = level,
                allowVisualizer = false,
                maxEqBands = 10,
                maxBoostCapDb = 20.0f,
            )
            ThermalLevel.SEVERE -> ThermalLoadPolicy(
                level = level,
                allowVisualizer = false,
                maxEqBands = 5,
                maxBoostCapDb = 12.0f,
            )
            ThermalLevel.CRITICAL -> ThermalLoadPolicy(
                level = level,
                allowVisualizer = false,
                maxEqBands = 0,
                maxBoostCapDb = 0.0f,
            )
        }

        val severity = when (level) {
            ThermalLevel.NONE, ThermalLevel.LIGHT -> GuardSeverity.OK
            ThermalLevel.MODERATE -> GuardSeverity.WARNING
            ThermalLevel.SEVERE -> GuardSeverity.INTERVENING
            ThermalLevel.CRITICAL -> GuardSeverity.BLOCKED
        }
        val summary = when (level) {
            ThermalLevel.NONE, ThermalLevel.LIGHT -> "Thermal nominal — full 10-band DSP enabled"
            ThermalLevel.MODERATE -> "Device warm — visualizer disabled, boost capped to +20 dB"
            ThermalLevel.SEVERE -> "Device hot — reduced to 5-band EQ, boost capped to +12 dB"
            ThermalLevel.CRITICAL -> "Thermal critical — DSP bypass enforced to protect device"
        }
        _status.value = GuardStatus(
            id = id,
            title = "ThermalGuard",
            severity = severity,
            summary = summary,
            metric = "${level.name} | ${policy.maxEqBands} bands",
            updatedAtMs = nowMs,
        )
        return policy
    }
}
