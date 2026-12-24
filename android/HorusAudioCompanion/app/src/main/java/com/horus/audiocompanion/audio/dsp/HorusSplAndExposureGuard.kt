package com.horus.audiocompanion.audio.dsp

import com.horus.audiocompanion.audio.boost.ExtremeBoostOptIn
import com.horus.audiocompanion.audio.inspector.HorusAudioPathInspector
import com.horus.audiocompanion.audio.inspector.OutputDeviceClass
import com.horus.audiocompanion.audio.inspector.OutputRouteType
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * HORUS OMNI Phase 2 — SPL Estimation, Output-Class Ceiling Enforcement, Bilingual Warnings,
 * and WHO-ITU H.870 Adult Listening-Dose Tracker.
 *
 * Non-negotiable safety invariants:
 * - Never equates Boost Index, DSP gain (dB), dBFS, and dB SPL.
 * - DSP gain is NEVER counted twice: `postDspDbfs` already includes gain and limiter reduction.
 * - PERSONAL (earbuds, headphones, unknown/ambiguous routes) ceiling NEVER exceeds 100 dB(A).
 * - EXTERNAL_SPEAKER_PA requires explicit confirmation; >100 dB SPL also requires Extreme opt-in.
 * - Any route change automatically reverts EXTERNAL_SPEAKER_PA to PERSONAL.
 * - Output limiting remains active at every setting and cannot be disabled.
 */

sealed class SplEstimate {
    data class Calibrated(val dbSpl: Float, val isAWeighted: Boolean) : SplEstimate()
    data class Estimated(val dbSpl: Float, val isAWeighted: Boolean, val profileNote: String) : SplEstimate()
    data class Unknown(val reason: String) : SplEstimate()

    val numericValueOrNull: Float?
        get() = when (this) {
            is Calibrated -> dbSpl
            is Estimated -> dbSpl
            is Unknown -> null
        }
}

enum class ExposureWarningLevel {
    NONE,
    PASSIVE_INDICATOR_AND_DOSE_TRACKING,
    BLOCKING_ACKNOWLEDGMENT_REQUIRED,
    HEURISTIC_BLOCKING_WARNING,
}

data class ExposureWarningDecision(
    val level: ExposureWarningLevel,
    val isHeuristic: Boolean,
    val ceilingGuaranteed: Boolean,
    val messageEn: String,
    val messageAr: String,
)

data class OutputCeilingDecision(
    val effectiveClass: OutputDeviceClass,
    val effectiveCeilingDb: Float,
    val revertedToPersonal: Boolean,
    val outputLimiterAlwaysActive: Boolean = true,
)

data class ListeningDoseSnapshot(
    val levelDbA: Float,
    val allowedHoursAtLevel: Double,
    val addedDosePercent: Double,
    val cumulativeDosePercent: Double,
    val shouldAttenuatePersonalOutput: Boolean,
)

object HorusSplAndExposureGuard {
    val PERSONAL_SELECTABLE_CEILINGS_DBA: List<Float> = listOf(85.0f, 90.0f, 95.0f, 100.0f)
    const val PERSONAL_DEFAULT_CEILING_DBA: Float = 85.0f
    const val PERSONAL_HARD_MAX_CEILING_DBA: Float = 100.0f

    const val EXTERNAL_PA_MIN_CEILING_DBSPL: Float = 85.0f
    const val EXTERNAL_PA_DEFAULT_CEILING_DBSPL: Float = 100.0f
    const val EXTERNAL_PA_MAX_CEILING_DBSPL: Float = 120.0f

    const val WARNING_PASSIVE_THRESHOLD_DBA: Float = 85.0f
    const val WARNING_BLOCKING_THRESHOLD_DBA: Float = 100.0f

    // WHO-ITU H.870 adult reference: 80 dB(A) for 40 h per rolling 7 days, 3 dB exchange rate
    const val WHO_ITU_REFERENCE_DBA: Double = 80.0
    const val WHO_ITU_REFERENCE_HOURS_PER_7_DAYS: Double = 40.0
    const val WHO_ITU_EXCHANGE_RATE_DB: Double = 3.0

    /**
     * Enforces output class & ceiling rules:
     * - Unknown/ambiguous/BT/wired routes are ALWAYS PERSONAL (<= 100 dB(A)).
     * - Any route change reverts EXTERNAL_SPEAKER_PA to PERSONAL.
     * - EXTERNAL_SPEAKER_PA > 100 dB SPL requires BOTH explicit confirmation AND Extreme opt-in.
     */
    @JvmOverloads
    fun resolveOutputCeiling(
        requestedClass: OutputDeviceClass,
        requestedCeilingDb: Float,
        routeType: OutputRouteType,
        explicitExternalPaConfirmed: Boolean,
        extremeOptIn: ExtremeBoostOptIn,
        routeChanged: Boolean,
        pinnedExternalPaDevice: Boolean = false,
    ): OutputCeilingDecision {
        val safeClass = HorusAudioPathInspector.resolveSafeOutputClass(
            requestedClass = requestedClass,
            routeType = routeType,
            explicitUserConfirmedExternalPa = explicitExternalPaConfirmed,
            routeChangedOrDisconnected = routeChanged,
            pinnedExternalPaDevice = pinnedExternalPaDevice,
        )
        val reverted = requestedClass == OutputDeviceClass.EXTERNAL_SPEAKER_PA && safeClass == OutputDeviceClass.PERSONAL
        val finiteReq = if (requestedCeilingDb.isFinite()) requestedCeilingDb else PERSONAL_DEFAULT_CEILING_DBA

        val effectiveCeiling = when (safeClass) {
            OutputDeviceClass.PERSONAL -> {
                val clamped = finiteReq.coerceIn(PERSONAL_DEFAULT_CEILING_DBA, PERSONAL_HARD_MAX_CEILING_DBA)
                PERSONAL_SELECTABLE_CEILINGS_DBA.minByOrNull { kotlin.math.abs(it - clamped) } ?: PERSONAL_DEFAULT_CEILING_DBA
            }
            OutputDeviceClass.EXTERNAL_SPEAKER_PA -> {
                val upperBound = if (extremeOptIn.enabled) EXTERNAL_PA_MAX_CEILING_DBSPL else EXTERNAL_PA_DEFAULT_CEILING_DBSPL
                finiteReq.coerceIn(EXTERNAL_PA_MIN_CEILING_DBSPL, upperBound)
            }
        }
        return OutputCeilingDecision(
            effectiveClass = safeClass,
            effectiveCeilingDb = effectiveCeiling,
            revertedToPersonal = reverted,
            outputLimiterAlwaysActive = true,
        )
    }

    /**
     * Wired/USB SPL estimate using post-DSP RMS dBFS (never counting DSP gain twice!):
     * `V_rms = vRmsAt0Dbfs * 10^(postDspDbfs / 20) * volumeLinear`
     * `SPL = sensitivityDbSplAt1Vrms + 20 * log10(V_rms / 1.0)`
     */
    fun estimateWiredUsbSpl(
        postDspDbfs: Float,
        volumeLinear: Float,
        vRmsAt0Dbfs: Float?,
        sensitivityDbSplAt1Vrms: Float?,
        isCalibrated: Boolean = false,
        isAWeighted: Boolean = true,
    ): SplEstimate {
        if (!postDspDbfs.isFinite() || !volumeLinear.isFinite() || volumeLinear <= 0.0f) {
            return SplEstimate.Unknown("Missing or zero signal/volume term")
        }
        if (vRmsAt0Dbfs == null || !vRmsAt0Dbfs.isFinite() || vRmsAt0Dbfs <= 0.0f ||
            sensitivityDbSplAt1Vrms == null || !sensitivityDbSplAt1Vrms.isFinite()
        ) {
            return SplEstimate.Unknown("Unknown wired/USB electrical sensitivity or DAC Vrms")
        }
        val vRms = vRmsAt0Dbfs.toDouble() * 10.0.pow(postDspDbfs.toDouble() / 20.0) * volumeLinear.toDouble()
        if (!vRms.isFinite() || vRms <= 1e-12) {
            return SplEstimate.Unknown("Computed Vrms below measurable floor")
        }
        val spl = (sensitivityDbSplAt1Vrms.toDouble() + 20.0 * log10(vRms)).toFloat()
        return if (isCalibrated) {
            SplEstimate.Calibrated(spl, isAWeighted)
        } else {
            SplEstimate.Estimated(spl, isAWeighted, "Generic electrical model (uncalibrated)")
        }
    }

    /**
     * Bluetooth SPL estimate using post-DSP RMS dBFS (never counting DSP gain twice!):
     * `SPL = profileSplAt0DbfsMaxVolume + postDspDbfs + volumeDb`
     */
    fun estimateBluetoothSpl(
        postDspDbfs: Float,
        volumeDb: Float,
        profileSplAt0DbfsMaxVolume: Float?,
        isCalibrated: Boolean = false,
        isAWeighted: Boolean = true,
    ): SplEstimate {
        if (!postDspDbfs.isFinite() || !volumeDb.isFinite() ||
            profileSplAt0DbfsMaxVolume == null || !profileSplAt0DbfsMaxVolume.isFinite()
        ) {
            return SplEstimate.Unknown("Unknown Bluetooth max-volume SPL profile or volume dB")
        }
        val spl = profileSplAt0DbfsMaxVolume + postDspDbfs + volumeDb
        return if (isCalibrated) {
            SplEstimate.Calibrated(spl, isAWeighted)
        } else {
            SplEstimate.Estimated(spl, isAWeighted, "Generic Bluetooth profile (uncalibrated)")
        }
    }

    /**
     * Evaluates bilingual exposure warnings at exact boundaries (84.9, 85.0, 99.9, 100.0)
     * plus heuristic fallback when SPL is UNKNOWN on PERSONAL routes (`boostIndex > 500` or `mediaVolume >= 80%`).
     */
    @JvmOverloads
    fun evaluateWarning(
        splEstimate: SplEstimate,
        effectiveClass: OutputDeviceClass,
        boostIndex: Int,
        mediaVolumePercent: Int,
        unleashedOverride: Boolean = false,
    ): ExposureWarningDecision {
        if (unleashedOverride) {
            return ExposureWarningDecision(
                level = ExposureWarningLevel.PASSIVE_INDICATOR_AND_DOSE_TRACKING,
                isHeuristic = splEstimate is SplEstimate.Unknown,
                ceilingGuaranteed = false,
                messageEn = "UNLEASHED OVERDRIVE active (advisory only — no automatic attenuation; user assumes hearing & speaker safety responsibility).",
                messageAr = "وضع الطاقة القصوى نشط (تنبيه استرشادي فقط — لا يوجد خفض تلقائي للصوت؛ المستخدم يتحمل مسؤولية سلامة السمع والسماعات).",
            )
        }
        val calibrated = splEstimate is SplEstimate.Calibrated
        val level = splEstimate.numericValueOrNull

        if (level != null) {
            return when {
                level >= WARNING_BLOCKING_THRESHOLD_DBA -> ExposureWarningDecision(
                    level = ExposureWarningLevel.BLOCKING_ACKNOWLEDGMENT_REQUIRED,
                    isHeuristic = false,
                    ceilingGuaranteed = calibrated,
                    messageEn = "High sound level (${"%.1f".format(level)} dB). Explicit acknowledgment required before increasing output.",
                    messageAr = "مستوى صوت مرتفع (${"%.1f".format(level)} ديسيبل). يلزم تأكيد صريح قبل زيادة مستوى الصوت.",
                )
                level >= WARNING_PASSIVE_THRESHOLD_DBA -> ExposureWarningDecision(
                    level = ExposureWarningLevel.PASSIVE_INDICATOR_AND_DOSE_TRACKING,
                    isHeuristic = false,
                    ceilingGuaranteed = calibrated,
                    messageEn = "Elevated listening level (${"%.1f".format(level)} dB). Weekly listening dose is being tracked.",
                    messageAr = "مستوى استماع مرتفع (${"%.1f".format(level)} ديسيبل). يتم تتبع الجرعة السمعية الأسبوعية.",
                )
                else -> ExposureWarningDecision(
                    level = ExposureWarningLevel.NONE,
                    isHeuristic = false,
                    ceilingGuaranteed = calibrated,
                    messageEn = if (calibrated) "Within safe listening range." else "SPL ceiling cannot be guaranteed without device calibration.",
                    messageAr = if (calibrated) "ضمن نطاق الاستماع الآمن." else "لا يمكن ضمان حد ضغط الصوت بدون معايرة الجهاز.",
                )
            }
        }

        // SPL UNKNOWN on PERSONAL: heuristic blocking warning when Boost Index > 500 or media volume >= 80%
        if (effectiveClass == OutputDeviceClass.PERSONAL && (boostIndex > 500 || mediaVolumePercent >= 80)) {
            return ExposureWarningDecision(
                level = ExposureWarningLevel.HEURISTIC_BLOCKING_WARNING,
                isHeuristic = true,
                ceilingGuaranteed = false,
                messageEn = "Heuristic safety warning (SPL uncalibrated): High Boost Index ($boostIndex) or media volume ($mediaVolumePercent%) on personal audio.",
                messageAr = "تحذير أمان تقديري (ضغط الصوت غير معاير): مؤشر تعزيز مرتفع ($boostIndex) أو مستوى صوت ($mediaVolumePercent%) على سماعات شخصية.",
            )
        }

        return ExposureWarningDecision(
            level = ExposureWarningLevel.NONE,
            isHeuristic = false,
            ceilingGuaranteed = false,
            messageEn = "SPL UNKNOWN — ceiling cannot be guaranteed without device calibration.",
            messageAr = "ضغط الصوت غير معروف — لا يمكن ضمان الحد الأقصى بدون معايرة الجهاز.",
        )
    }

    /**
     * WHO-ITU H.870 adult reference: `allowedHours = 40 * 2^((80 - level) / 3)`.
     * At 80 dB(A) -> 40 h; +3 dB (83 dB(A)) -> 20 h.
     */
    fun allowedHoursPerWeek(levelDbA: Float): Double {
        if (!levelDbA.isFinite()) return Double.POSITIVE_INFINITY
        return WHO_ITU_REFERENCE_HOURS_PER_7_DAYS * 2.0.pow((WHO_ITU_REFERENCE_DBA - levelDbA.toDouble()) / WHO_ITU_EXCHANGE_RATE_DB)
    }

    @JvmOverloads
    fun accumulateDose(
        priorCumulativeDosePercent: Double,
        exposureHours: Double,
        levelDbA: Float,
        effectiveClass: OutputDeviceClass,
        autoAttenuateOnDoseLimit: Boolean = true,
        unleashedOverride: Boolean = false,
    ): ListeningDoseSnapshot {
        val safePrior = if (priorCumulativeDosePercent.isFinite()) max(0.0, priorCumulativeDosePercent) else 0.0
        val safeHours = if (exposureHours.isFinite()) max(0.0, exposureHours) else 0.0
        val allowed = allowedHoursPerWeek(levelDbA)
        val addedPct = if (allowed > 0.0 && allowed.isFinite()) (safeHours / allowed) * 100.0 else 0.0
        val totalPct = safePrior + addedPct
        val shouldAttenuate = !unleashedOverride &&
            autoAttenuateOnDoseLimit &&
            effectiveClass == OutputDeviceClass.PERSONAL &&
            totalPct >= 100.0
        return ListeningDoseSnapshot(
            levelDbA = levelDbA,
            allowedHoursAtLevel = allowed,
            addedDosePercent = addedPct,
            cumulativeDosePercent = totalPct,
            shouldAttenuatePersonalOutput = shouldAttenuate,
        )
    }
}
