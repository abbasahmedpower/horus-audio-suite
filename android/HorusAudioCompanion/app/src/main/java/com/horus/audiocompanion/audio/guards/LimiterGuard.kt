package com.horus.audiocompanion.audio.guards

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Enforces mandatory hard peak ceiling (`<= -0.3 dBFS`, default `-1.0 dBFS` on Path A)
 * and surfaces live limiter attenuation / clamp telemetry.
 */
class LimiterGuard(
    private val defaultCeilingDbfs: Float = -1.0f,
) : HorusGuard {
    companion object {
        const val HARD_CEILING_DBFS: Float = -0.3f
        const val MIN_CEILING_DBFS: Float = -12.0f
    }

    override val id: GuardId = GuardId.LIMITER

    private val _status = MutableStateFlow(
        GuardStatus(
            id = id,
            title = "LimiterGuard",
            severity = GuardSeverity.OK,
            summary = "Hard ceiling enforced at %.1f dBFS".format(Locale.US, defaultCeilingDbfs),
            metric = "Ceiling %.1f dBFS".format(Locale.US, defaultCeilingDbfs),
        ),
    )
    override val status: StateFlow<GuardStatus> = _status.asStateFlow()

    fun enforceCeilingDbfs(requestedCeilingDbfs: Float, nowMs: Long = System.currentTimeMillis()): Float {
        val safe = if (!requestedCeilingDbfs.isFinite()) {
            defaultCeilingDbfs
        } else {
            requestedCeilingDbfs.coerceIn(MIN_CEILING_DBFS, HARD_CEILING_DBFS)
        }
        val clamped = !requestedCeilingDbfs.isFinite() || requestedCeilingDbfs > HARD_CEILING_DBFS
        _status.value = GuardStatus(
            id = id,
            title = "LimiterGuard",
            severity = if (clamped) GuardSeverity.INTERVENING else GuardSeverity.OK,
            summary = if (clamped) {
                "Clamped unsafe ceiling request to %.1f dBFS".format(Locale.US, safe)
            } else {
                "Hard ceiling armed at %.1f dBFS".format(Locale.US, safe)
            },
            metric = "Ceiling %.1f dBFS".format(Locale.US, safe),
            updatedAtMs = nowMs,
        )
        return safe
    }

    fun recordTelemetry(
        gainReductionDb: Float,
        hardClampedSamples: Long = 0L,
        ceilingDbfs: Float = defaultCeilingDbfs,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val gr = if (gainReductionDb.isFinite()) gainReductionDb.coerceAtLeast(0f) else 0f
        val severity = when {
            hardClampedSamples > 0L -> GuardSeverity.WARNING
            gr > 0.5f -> GuardSeverity.INTERVENING
            else -> GuardSeverity.OK
        }
        val summary = when {
            hardClampedSamples > 0L -> "Brickwall clamp engaged ($hardClampedSamples samples)"
            gr > 0.5f -> "Peak limiter active (-%.1f dB GR)".format(Locale.US, gr)
            else -> "Headroom clean below %.1f dBFS".format(Locale.US, ceilingDbfs)
        }
        _status.value = GuardStatus(
            id = id,
            title = "LimiterGuard",
            severity = severity,
            summary = summary,
            metric = "GR -%.1f dB | Ceil %.1f dBFS".format(Locale.US, gr, ceilingDbfs),
            updatedAtMs = nowMs,
        )
    }
}
