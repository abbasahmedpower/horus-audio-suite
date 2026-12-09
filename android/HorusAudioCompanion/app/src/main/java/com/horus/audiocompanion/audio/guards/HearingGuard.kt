package com.horus.audiocompanion.audio.guards

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class HearingDecision(
    val allowedGainDb: Float,
    val warningRequired: Boolean,
    val cappedByExposure: Boolean,
    val exposureMinutes: Long,
)

/**
 * Protects user hearing during prolonged high-boost listening — stricter thresholds for earbuds/headsets.
 */
class HearingGuard(
    private val earbudWarnGainDb: Float = 10.0f,
    private val speakerWarnGainDb: Float = 20.0f,
    private val prolongedExposureCapMs: Long = 30L * 60L * 1000L,
    private val safeCappedGainDb: Float = 6.0f,
) : HorusGuard {
    override val id: GuardId = GuardId.HEARING

    private var cumulativeHighBoostMs: Long = 0L

    private val _status = MutableStateFlow(
        GuardStatus(
            id = id,
            title = "HearingGuard",
            severity = GuardSeverity.OK,
            summary = "Safe listening level (0 min high-boost exposure)",
            metric = "0 min",
        ),
    )
    override val status: StateFlow<GuardStatus> = _status.asStateFlow()

    fun evaluate(
        requestedGainDb: Float,
        isEarbudsOrHeadset: Boolean,
        elapsedMsAtLevel: Long = 0L,
        nowMs: Long = System.currentTimeMillis(),
    ): HearingDecision {
        val cleanGain = if (requestedGainDb.isFinite()) requestedGainDb.coerceAtLeast(0f) else 0f
        val warnThreshold = if (isEarbudsOrHeadset) earbudWarnGainDb else speakerWarnGainDb

        if (cleanGain > warnThreshold && elapsedMsAtLevel > 0L) {
            cumulativeHighBoostMs += elapsedMsAtLevel
        } else if (cleanGain <= safeCappedGainDb && elapsedMsAtLevel > 0L) {
            // Cool down exposure counter at safe levels
            cumulativeHighBoostMs = (cumulativeHighBoostMs - elapsedMsAtLevel).coerceAtLeast(0L)
        }

        val exposureMinutes = cumulativeHighBoostMs / 60_000L
        val capped = isEarbudsOrHeadset && cleanGain > safeCappedGainDb && cumulativeHighBoostMs >= prolongedExposureCapMs
        val warning = cleanGain > warnThreshold
        val allowed = if (capped) safeCappedGainDb else cleanGain

        val severity = when {
            capped -> GuardSeverity.INTERVENING
            warning -> GuardSeverity.WARNING
            else -> GuardSeverity.OK
        }
        val summary = when {
            capped -> "Prolonged high boost on earbuds ($exposureMinutes min): capped to +%.1f dB".format(Locale.US, allowed)
            warning && isEarbudsOrHeadset -> "High earbud boost (+%.1f dB) — monitor listening duration".format(Locale.US, cleanGain)
            warning -> "High speaker boost (+%.1f dB) — distortion risk".format(Locale.US, cleanGain)
            else -> "Safe listening level (+%.1f dB)".format(Locale.US, allowed)
        }
        _status.value = GuardStatus(
            id = id,
            title = "HearingGuard",
            severity = severity,
            summary = summary,
            metric = "${exposureMinutes}m | Cap +%.1f dB".format(Locale.US, allowed),
            updatedAtMs = nowMs,
        )
        return HearingDecision(
            allowedGainDb = allowed,
            warningRequired = warning,
            cappedByExposure = capped,
            exposureMinutes = exposureMinutes,
        )
    }

    fun resetExposure(nowMs: Long = System.currentTimeMillis()) {
        cumulativeHighBoostMs = 0L
        _status.value = GuardStatus(
            id = id,
            title = "HearingGuard",
            severity = GuardSeverity.OK,
            summary = "Exposure timer reset",
            metric = "0 min",
            updatedAtMs = nowMs,
        )
    }
}
