package com.horus.audiocompanion.audio.anc

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

enum class AncSafetyBypassReason {
    NONE,
    LATENCY_UNMEASURED,
    CAUSALITY_EXCEEDED,
    SINGLE_MIC_DEGRADED,
    MIC_LOST,
    ROUTE_CHANGED,
    DEADLINE_MISSED,
    OUTPUT_CLIPPED,
    FILTER_DIVERGED,
    SECONDARY_PATH_UNCALIBRATED,
    NON_FINITE_SIGNAL,
}

data class AncSafetySnapshot(
    val bypassed: Boolean,
    val reason: AncSafetyBypassReason,
    val outputLimiterCeilingDbtp: Float = -1.0f,
    val volumeCompensationBoostDb: Float = 0.0f, // Hard invariant: NEVER raise volume to compensate!
    val limitedSamples: Long = 0L,
    val weightNorm: Float = 0.0f,
)

/**
 * Deliverable 5: Secondary-Path S_hat(z) Normalized LMS Estimator (zero per-sample allocation).
 */
class AndroidSecondaryPathEstimator(
    private val taps: Int = 16,
    private val mu: Float = 0.20f,
) {
    private val weights = FloatArray(taps.coerceIn(2, 32))
    private val history = FloatArray(weights.size)
    private var updates = 0L

    fun updateSample(excitation: Float, micResponse: Float): Float {
        if (!excitation.isFinite() || !micResponse.isFinite()) return 0.0f
        for (k in weights.lastIndex downTo 1) history[k] = history[k - 1]
        history[0] = excitation

        var pred = 0.0f
        var energy = 1e-4f
        for (k in weights.indices) {
            val x = history[k]
            pred += weights[k] * x
            energy += x * x
        }
        val err = micResponse - pred
        val step = (mu * err) / energy
        for (k in weights.indices) {
            weights[k] += step * history[k]
        }
        updates++
        return err
    }

    fun impulseResponseCopy(): FloatArray = weights.copyOf()

    fun isCalibrated(): Boolean {
        if (updates < weights.size * 4L) return false
        var e = 0.0f
        for (w in weights) e += w * w
        return e.isFinite() && e > 1e-4f
    }
}

/**
 * Deliverables 5 & 6: Narrowband Periodic Adaptive Notch FxLMS with Secondary-Path Compensation,
 * Divergence Detection, Mandatory -1.0 dBTP Output Limiter, and Instant Safety Bypass.
 *
 * Hard Invariant: NEVER raises playback volume to compensate (`volumeCompensationBoostDb == 0.0f`).
 */
class HorusNarrowbandAncController(
    freqHz: Float = 120.0f,
    sampleRateHz: Float = 48_000.0f,
    private val mu: Float = 0.05f,
    private val maxWeightNorm: Float = 4.0f,
) {
    companion object {
        const val OUTPUT_LIMIT_LINEAR = 0.891_250_94f // -1.0 dBTP
        const val CLIP_TRIP_LINEAR = 1.25f
        const val VOLUME_COMPENSATION_BOOST_DB = 0.0f // Never raise volume to compensate
    }

    private val clampedFreq = freqHz.coerceIn(20.0f, 2_000.0f)
    private val clampedSr = sampleRateHz.coerceAtLeast(8_000.0f)
    private val omega = (2.0 * PI * clampedFreq / clampedSr).toFloat()

    private var phaseRad = 0.0f
    private var wCos = 0.0f
    private var wSin = 0.0f
    private var secRe = 1.0f
    private var secIm = 0.0f
    private var bypassed = true
    private var bypassReason = AncSafetyBypassReason.LATENCY_UNMEASURED
    private var secondaryCalibrated = false
    private var limitedSamples = 0L

    fun calibrateSecondaryPath(ir: FloatArray) {
        var re = 0.0f
        var im = 0.0f
        for (k in ir.indices) {
            val h = if (ir[k].isFinite()) ir[k] else 0.0f
            val angle = omega * k
            re += h * cos(angle)
            im -= h * sin(angle)
        }
        if ((re * re + im * im) > 1e-6f) {
            secRe = re
            secIm = im
            secondaryCalibrated = true
        } else {
            secondaryCalibrated = false
            triggerBypass(AncSafetyBypassReason.SECONDARY_PATH_UNCALIBRATED)
        }
    }

    fun updateRouteFeasibility(report: DualMicAcquisitionReport) {
        when {
            report.status == DualMicAcquisitionStatus.UNMEASURED ->
                triggerBypass(AncSafetyBypassReason.LATENCY_UNMEASURED)
            report.status == DualMicAcquisitionStatus.DEGRADED_SINGLE_MIC_ONLY ->
                triggerBypass(AncSafetyBypassReason.SINGLE_MIC_DEGRADED)
            !report.narrowbandPeriodicExperimentAllowed ->
                triggerBypass(AncSafetyBypassReason.CAUSALITY_EXCEEDED)
            !secondaryCalibrated ->
                triggerBypass(AncSafetyBypassReason.SECONDARY_PATH_UNCALIBRATED)
            else -> {
                bypassed = false
                bypassReason = AncSafetyBypassReason.NONE
            }
        }
    }

    fun onRouteChanged() = triggerBypass(AncSafetyBypassReason.ROUTE_CHANGED)
    fun onMicLost() = triggerBypass(AncSafetyBypassReason.MIC_LOST)
    fun onDeadlineMissed() = triggerBypass(AncSafetyBypassReason.DEADLINE_MISSED)

    fun triggerBypass(reason: AncSafetyBypassReason) {
        bypassed = true
        bypassReason = reason
        wCos = 0.0f
        wSin = 0.0f
    }

    fun predictAntiNoise(): Float {
        if (bypassed) return 0.0f
        val y = -(wCos * cos(phaseRad) + wSin * sin(phaseRad))
        if (!y.isFinite() || abs(y) > CLIP_TRIP_LINEAR) {
            triggerBypass(AncSafetyBypassReason.OUTPUT_CLIPPED)
            return 0.0f
        }
        return if (abs(y) > OUTPUT_LIMIT_LINEAR) {
            limitedSamples++
            y.coerceIn(-OUTPUT_LIMIT_LINEAR, OUTPUT_LIMIT_LINEAR)
        } else {
            y
        }
    }

    fun adaptWithError(errSample: Float) {
        if (bypassed) return
        if (!errSample.isFinite()) {
            triggerBypass(AncSafetyBypassReason.NON_FINITE_SIGNAL)
            return
        }
        val c = cos(phaseRad)
        val s = sin(phaseRad)
        val xfCos = secRe * c - secIm * s
        val xfSin = secRe * s + secIm * c
        val power = maxOf(xfCos * xfCos + xfSin * xfSin, 1e-4f)

        wCos = wCos * 0.99995f + (mu / power) * errSample * xfCos
        wSin = wSin * 0.99995f + (mu / power) * errSample * xfSin
        val norm = hypot(wCos, wSin)
        if (!norm.isFinite() || norm > maxWeightNorm) {
            triggerBypass(AncSafetyBypassReason.FILTER_DIVERGED)
            return
        }
        phaseRad += omega
        val twoPi = (2.0 * PI).toFloat()
        if (phaseRad >= twoPi) phaseRad -= twoPi
    }

    fun snapshot(): AncSafetySnapshot = AncSafetySnapshot(
        bypassed = bypassed,
        reason = bypassReason,
        outputLimiterCeilingDbtp = -1.0f,
        volumeCompensationBoostDb = VOLUME_COMPENSATION_BOOST_DB,
        limitedSamples = limitedSamples,
        weightNorm = sqrt(wCos * wCos + wSin * wSin),
    )
}
