package com.horus.audiocompanion.audio.anc

import java.util.Locale

/**
 * Deliverable 7 — Honest Virtual ANC Acceptance Report Generator.
 * Enforces:
 * - Measured acoustic residual reduction is reported ONLY with a calibrated in-ear / acoustic coupler
 *   measurement AND verified deliverables 1–3 (DualMic + LatencyLab + Feasibility Verdict).
 * - Otherwise labels every reduction measurement explicitly: "digital-only, acoustic NOT measured".
 */
data class HorusAncAcceptanceReport(
    val deviceLabel: String,
    val routeName: String,
    val dualMicStatus: DualMicAcquisitionStatus,
    val measuredLoopLatencyMs: Float?,
    val feasibilityVerdict: AncFeasibilityVerdict,
    val digitalResidualReductionDb: Float?,
    val acousticResidualReductionDb: Float?,
    val calibratedCouplerId: String?,
    val measurementClassification: String,
    val acousticAncVerified: Boolean,
    val honestyVerdictSummary: String,
) {
    fun toMarkdown(): String = buildString {
        appendLine("## Virtual ANC Acceptance Report — $deviceLabel ($routeName)")
        appendLine("- **Dual-Mic Acquisition Status:** `${dualMicStatus.name}`")
        appendLine("- **Measured Loop Latency:** ${measuredLoopLatencyMs?.let { String.format(Locale.US, "%.2f ms", it) } ?: "UNMEASURED"}")
        appendLine("- **Physics Feasibility Verdict:** `${feasibilityVerdict.name}`")
        appendLine("- **Measurement Classification:** `$measurementClassification`")
        appendLine("- **Digital Residual Reduction:** ${digitalResidualReductionDb?.let { String.format(Locale.US, "%.2f dB", it) } ?: "N/A"}")
        appendLine("- **Calibrated Acoustic Reduction:** ${acousticResidualReductionDb?.let { String.format(Locale.US, "%.2f dB", it) } ?: "NOT MEASURED"}")
        appendLine("- **Acoustic ANC Verified:** `$acousticAncVerified`")
        appendLine("- **Summary:** $honestyVerdictSummary")
    }
}

object HorusAncAcceptanceReportGenerator {
    const val DIGITAL_ONLY_LABEL = "digital-only, acoustic NOT measured"

    fun generate(
        deviceLabel: String,
        acquisitionReport: DualMicAcquisitionReport,
        digitalResidualReductionDb: Float? = null,
        calibratedCouplerUsed: Boolean = false,
        calibratedCouplerId: String? = null,
        measuredAcousticReductionDb: Float? = null,
    ): HorusAncAcceptanceReport {
        val totalMs = acquisitionReport.latencyBreakdown.totalLoopLatencyMs
        val hasValidCoupler = calibratedCouplerUsed &&
            !calibratedCouplerId.isNullOrBlank() &&
            measuredAcousticReductionDb != null &&
            measuredAcousticReductionDb.isFinite()

        val items1To3Satisfied = acquisitionReport.status == DualMicAcquisitionStatus.DUAL_INDEPENDENT_READY ||
            (acquisitionReport.narrowbandPeriodicExperimentAllowed && acquisitionReport.simultaneousCaptureSupported)

        return if (hasValidCoupler && items1To3Satisfied) {
            HorusAncAcceptanceReport(
                deviceLabel = deviceLabel,
                routeName = acquisitionReport.activeOutputRoute,
                dualMicStatus = acquisitionReport.status,
                measuredLoopLatencyMs = totalMs,
                feasibilityVerdict = acquisitionReport.feasibilityVerdict,
                digitalResidualReductionDb = digitalResidualReductionDb,
                acousticResidualReductionDb = measuredAcousticReductionDb,
                calibratedCouplerId = calibratedCouplerId,
                measurementClassification = "ACOUSTIC_CALIBRATED ($calibratedCouplerId)",
                acousticAncVerified = (measuredAcousticReductionDb ?: 0.0f) > 0.0f,
                honestyVerdictSummary = "Acoustic residual reduction measured on calibrated coupler $calibratedCouplerId with measured loop delay.",
            )
        } else {
            HorusAncAcceptanceReport(
                deviceLabel = deviceLabel,
                routeName = acquisitionReport.activeOutputRoute,
                dualMicStatus = acquisitionReport.status,
                measuredLoopLatencyMs = totalMs,
                feasibilityVerdict = acquisitionReport.feasibilityVerdict,
                digitalResidualReductionDb = digitalResidualReductionDb,
                acousticResidualReductionDb = null,
                calibratedCouplerId = null,
                measurementClassification = DIGITAL_ONLY_LABEL,
                acousticAncVerified = false,
                honestyVerdictSummary = "Acoustic ANC NOT verified (${acquisitionReport.feasibilityVerdict.name}): " +
                    "without calibrated in-ear/coupler verification + items 1–3, any reduction is $DIGITAL_ONLY_LABEL.",
            )
        }
    }
}
