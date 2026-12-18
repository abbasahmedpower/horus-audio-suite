package com.horus.audiocompanion.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sqrt

enum class ProximityZone {
    NEAR,
    MEDIUM,
    FAR,
    UNAVAILABLE,
}

data class TimestampedRssiSample(
    val rssiDbm: Int,
    val timestampMs: Long,
)

data class RssiRangeEstimate(
    val filteredDbm: Float?,
    val zone: ProximityZone,
    val minMeters: Float?,
    val maxMeters: Float?,
    val sampleCount: Int,
    val rejectedOutliers: Int,
    val rangingApiSupported: Boolean,
)

/**
 * Timestamped BLE RSSI filter (median + moving average + outlier rejection).
 * Never emits fake single-sample meter precision; reports confidence-bounded range intervals.
 */
class RssiProximityTracker(
    private val windowMs: Long = 12_000L,
    private val maxSamples: Int = 15,
    private val outlierThresholdDb: Float = 12.0f,
) {
    private val samples = ArrayDeque<TimestampedRssiSample>()
    private var rejectedCount = 0

    @Synchronized
    fun recordSample(rssiDbm: Int, timestampMs: Long) {
        if (rssiDbm !in -120..-10) return
        prune(timestampMs)
        if (samples.size >= 3) {
            val med = median(samples.map { it.rssiDbm.toFloat() })
            if (abs(rssiDbm - med) > outlierThresholdDb) {
                rejectedCount++
                return
            }
        }
        if (samples.size >= maxSamples) samples.removeFirst()
        samples.addLast(TimestampedRssiSample(rssiDbm, timestampMs))
    }

    @Synchronized
    fun estimate(nowMs: Long, sdkInt: Int = 36): RssiRangeEstimate {
        prune(nowMs)
        val rangingSupported = sdkInt >= 36
        if (samples.isEmpty()) {
            return RssiRangeEstimate(
                filteredDbm = null,
                zone = ProximityZone.UNAVAILABLE,
                minMeters = null,
                maxMeters = null,
                sampleCount = 0,
                rejectedOutliers = rejectedCount,
                rangingApiSupported = rangingSupported,
            )
        }
        val values = samples.map { it.rssiDbm.toFloat() }
        val med = median(values)
        val avg = values.average().toFloat()
        val filtered = (med * 0.5f) + (avg * 0.5f)

        val (zone, minM, maxM) = when {
            filtered >= -58f -> Triple(ProximityZone.NEAR, 0.2f, 1.8f)
            filtered >= -76f -> Triple(ProximityZone.MEDIUM, 1.5f, 6.0f)
            else -> Triple(ProximityZone.FAR, 5.0f, 18.0f)
        }
        return RssiRangeEstimate(
            filteredDbm = filtered,
            zone = zone,
            minMeters = minM,
            maxMeters = maxM,
            sampleCount = samples.size,
            rejectedOutliers = rejectedCount,
            rangingApiSupported = rangingSupported,
        )
    }

    private fun prune(nowMs: Long) {
        while (samples.isNotEmpty() && (nowMs - samples.first().timestampMs) > windowMs) {
            samples.removeFirst()
        }
    }

    private fun median(list: List<Float>): Float {
        val sorted = list.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2f else sorted[mid]
    }
}

enum class CaseSounderAvailability {
    ALLOWLISTED_COMMAND_READY,
    TELEMETRY_ONLY,
}

data class FindCaseGateResult(
    val availability: CaseSounderAvailability,
    val buttonEnabled: Boolean,
    val reason: String,
)

object FindMyCapabilityGate {
    fun evaluateCaseSounder(hasVerifiedCaseCommand: Boolean): FindCaseGateResult =
        if (hasVerifiedCaseCommand) {
            FindCaseGateResult(
                availability = CaseSounderAvailability.ALLOWLISTED_COMMAND_READY,
                buttonEnabled = true,
                reason = "Verified allowlisted case sounder available.",
            )
        } else {
            FindCaseGateResult(
                availability = CaseSounderAvailability.TELEMETRY_ONLY,
                buttonEnabled = false,
                reason = "Case buzzer not exposed by this hardware; showing last-seen BLE telemetry only (phone speaker never fakes a case beep).",
            )
        }
}

data class WhistleIsolationState(
    val emergencyMuted: Boolean = false,
    val micLoopMuted: Boolean = false,
    val transparencyDisabled: Boolean = false,
    val noiseCompDisabled: Boolean = false,
    val eqBypassed: Boolean = false,
    val bassBoostBypassed: Boolean = false,
)

data class WhistleDetectionResult(
    val confirmedOscillation: Boolean,
    val peakFrequencyHz: Int?,
    val peakEnergyRatio: Float,
    val suggestedNotchGainDb: Float,
    val suggestedNotchQ: Float,
)

/**
 * High-frequency squeal/whistle safety diagnostic:
 * - Immediate mute/isolation of mic, transparency, noise compensation, EQ, and bass boost.
 * - Goertzel narrowband oscillation scan (2.5 kHz..12 kHz); only applies negative notch attenuation
 *   when oscillation is confirmed (NEVER increases gain during diagnosis).
 */
object WhistleDiagnosticEngine {
    fun isolateAll(current: WhistleIsolationState = WhistleIsolationState()): WhistleIsolationState =
        current.copy(
            emergencyMuted = true,
            micLoopMuted = true,
            transparencyDisabled = true,
            noiseCompDisabled = true,
            eqBypassed = true,
            bassBoostBypassed = true,
        )

    fun detectNarrowbandOscillation(
        samples: FloatArray,
        sampleRateHz: Int = 48_000,
    ): WhistleDetectionResult {
        if (samples.size < 128 || sampleRateHz <= 0) {
            return WhistleDetectionResult(false, null, 0f, 0f, 6.0f)
        }
        var totalEnergy = 0.0
        for (s in samples) {
            if (s.isFinite()) totalEnergy += (s * s).toDouble()
        }
        val rms = sqrt(totalEnergy / samples.size)
        if (rms < 0.02 || totalEnergy <= 1e-9) {
            return WhistleDetectionResult(false, null, 0f, 0f, 6.0f)
        }

        val maxFreq = minOf(12_000, (sampleRateHz * 0.45).toInt())
        var bestFreq = 0
        var bestMagSq = 0.0
        var freq = 2_500
        while (freq <= maxFreq) {
            val magSq = goertzelPower(samples, freq.toDouble(), sampleRateHz.toDouble())
            if (magSq > bestMagSq) {
                bestMagSq = magSq
                bestFreq = freq
            }
            freq += 500
        }

        // Normalize Goertzel power relative to Parseval total signal energy
        val normalizedRatio = ((2.0 * bestMagSq) / (samples.size.toDouble() * totalEnergy)).toFloat().coerceIn(0f, 1f)
        val confirmed = normalizedRatio >= 0.55f
        return WhistleDetectionResult(
            confirmedOscillation = confirmed,
            peakFrequencyHz = if (confirmed) bestFreq else null,
            peakEnergyRatio = normalizedRatio,
            suggestedNotchGainDb = if (confirmed) -12.0f else 0.0f,
            suggestedNotchQ = 6.0f,
        )
    }

    private fun goertzelPower(samples: FloatArray, targetHz: Double, sampleRateHz: Double): Double {
        val omega = 2.0 * PI * targetHz / sampleRateHz
        val coeff = 2.0 * cos(omega)
        var sPrev = 0.0
        var sPrev2 = 0.0
        for (x in samples) {
            val v = if (x.isFinite()) x.toDouble() else 0.0
            val s = v + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = s
        }
        return sPrev2.pow(2) + sPrev.pow(2) - coeff * sPrev * sPrev2
    }
}
