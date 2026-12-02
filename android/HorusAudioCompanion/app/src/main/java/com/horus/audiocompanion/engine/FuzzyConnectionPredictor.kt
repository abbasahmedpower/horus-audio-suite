package com.horus.audiocompanion.engine

data class ConnectionRiskPrediction(
    val stabilityScore: Int?, // null when INSUFFICIENT_DATA
    val status: String,       // INSUFFICIENT_DATA, STABLE_BLE_BEACON, MODERATE_BLE_VARIABILITY, HIGH_BLE_VARIABILITY
    val recommendation: String,
)

/**
 * Fuzzy Logic BLE Beacon Variability Evaluator.
 * Never defaults to an arbitrary score when sample count < MIN_SAMPLES_REQUIRED.
 */
object FuzzyConnectionPredictor {
    fun evaluate(trend: RssiTrendAnalysis): ConnectionRiskPrediction {
        if (!trend.sufficientData) {
            return ConnectionRiskPrediction(
                stabilityScore = null,
                status = "INSUFFICIENT_DATA",
                recommendation = "Collecting BLE beacon samples (${trend.sampleCount}/${TrendPredictor.MIN_SAMPLES_REQUIRED})...",
            )
        }

        val signalWeakness = ((-trend.bleRssiMeanDbm - 50f) / 45f).coerceIn(0f, 1f)
        val varNorm = (trend.bleRssiVariabilityDb / 12f).coerceIn(0f, 1f)

        val sigGood = fuzzyMembership(signalWeakness, 0.0f, 0.0f, 0.25f, 0.45f)
        val sigFair = fuzzyMembership(signalWeakness, 0.30f, 0.50f, 0.65f, 0.80f)
        val sigPoor = fuzzyMembership(signalWeakness, 0.65f, 0.85f, 1.0f, 1.0f)

        val varLow = fuzzyMembership(varNorm, 0.0f, 0.0f, 0.20f, 0.35f)
        val varHigh = fuzzyMembership(varNorm, 0.45f, 0.70f, 1.0f, 1.0f)

        val ruleStable = minOf(sigGood, varLow)
        val ruleModerate = maxOf(sigFair, minOf(sigGood, varHigh))
        val ruleCritical = maxOf(sigPoor, varHigh)

        val sumW = ruleStable + ruleModerate + ruleCritical
        if (sumW <= 1e-4f) {
            return ConnectionRiskPrediction(
                stabilityScore = null,
                status = "INSUFFICIENT_DATA",
                recommendation = "BLE RSSI outside fuzzy evaluation bounds.",
            )
        }

        val score = ((ruleStable * 95f + ruleModerate * 62f + ruleCritical * 22f) / sumW).toInt().coerceIn(0, 100)
        val (status, rec) = when {
            ruleCritical > 0.55f || score < 40 ->
                "HIGH_BLE_VARIABILITY" to "High BLE advertising RSSI variability; move phone closer."
            ruleModerate > 0.45f || score < 70 ->
                "MODERATE_BLE_VARIABILITY" to "Moderate BLE RSSI variability (note: BLE beacon != Classic A2DP link)."
            else ->
                "STABLE_BLE_BEACON" to "BLE advertising beacon signal is stable."
        }
        return ConnectionRiskPrediction(stabilityScore = score, status = status, recommendation = rec)
    }

    internal fun fuzzyMembership(x: Float, a: Float, b: Float, c: Float, d: Float): Float {
        if (x < a || x > d) return 0.0f
        if (x in b..c) return 1.0f
        if (x < b) return if (b > a) (x - a) / (b - a) else 1.0f
        return if (d > c) (d - x) / (d - c) else 1.0f
    }
}
