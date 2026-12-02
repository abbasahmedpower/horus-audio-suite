package com.horus.audiocompanion.engine

import kotlin.math.abs
import kotlin.math.sqrt

data class RssiSample(
    val timestampMs: Long,
    val rssiDbm: Int,
)

data class RssiTrendAnalysis(
    val sampleCount: Int,
    val bleRssiTrendDbPerSecond: Float,
    val bleRssiVarianceDb2: Float,
    val bleRssiVariabilityDb: Float,
    val bleRssiMeanDbm: Float,
    val sufficientData: Boolean,
)

/**
 * BLE Advertising RSSI variability & trend analyzer.
 * Note: BLE Adv RSSI measures BLE beacon signal only, NOT Bluetooth Classic A2DP audio quality.
 */
object TrendPredictor {
    const val MIN_SAMPLES_REQUIRED = 5

    fun analyzeRssiTrend(samples: List<RssiSample>): RssiTrendAnalysis {
        val count = samples.size
        if (count < 2) {
            val single = samples.firstOrNull()?.rssiDbm?.toFloat() ?: -100f
            return RssiTrendAnalysis(count, 0f, 0f, 0f, single, sufficientData = false)
        }

        val t0 = samples.first().timestampMs
        var sumT = 0f
        var sumY = 0f
        var sumTY = 0f
        var sumT2 = 0f
        var sumDiff = 0f
        var last = samples[0].rssiDbm

        for (i in 0 until count) {
            val tSec = (samples[i].timestampMs - t0) / 1000.0f
            val y = samples[i].rssiDbm.toFloat()
            sumT += tSec
            sumY += y
            sumTY += tSec * y
            sumT2 += tSec * tSec
            if (i > 0) sumDiff += abs(samples[i].rssiDbm - last).toFloat()
            last = samples[i].rssiDbm
        }

        val n = count.toFloat()
        val meanY = sumY / n
        val num = (n * sumTY) - (sumT * sumY)
        val den = (n * sumT2) - (sumT * sumT)
        val slopePerSec = if (abs(den) < 1e-6f) 0f else num / den

        var sumVar = 0f
        for (s in samples) {
            val diff = s.rssiDbm.toFloat() - meanY
            sumVar += diff * diff
        }
        val variance = sumVar / n
        val stdDev = sqrt(variance.toDouble()).toFloat()

        return RssiTrendAnalysis(
            sampleCount = count,
            bleRssiTrendDbPerSecond = slopePerSec,
            bleRssiVarianceDb2 = variance,
            bleRssiVariabilityDb = stdDev,
            bleRssiMeanDbm = meanY,
            sufficientData = count >= MIN_SAMPLES_REQUIRED,
        )
    }
}
