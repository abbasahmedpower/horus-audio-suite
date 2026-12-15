package com.horus.audiocompanion.audio.anc

import com.horus.audiocompanion.audio.MaskingSoundKind
import com.horus.audiocompanion.capability.CapabilityAccessMode
import com.horus.audiocompanion.capability.DeviceCapabilityRecord
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Host-side Bluetooth-compatible audio modes offered honestly whenever hardware ANC is unsupported.
 */
enum class HorusHostAcousticMode(val honestLabel: String, val claimsHardwareAnc: Boolean = false) {
    AI_ENVIRONMENTAL_FILTER("AI Environmental Filter (Speech Clarity + Wind Suppression — NOT Hardware ANC)"),
    ADAPTIVE_MASKING("Adaptive Masking Floor (Bounded Pink/Brown — NOT Hardware ANC)"),
    TRANSPARENCY_MODE("Transparency Mode (Low-Latency Phone Mic Passthrough — NOT ANC)"),
    EXPERIMENTAL_PREDICTIVE_TONAL_LAB("Experimental Predictive Tonal Lab (40–400 Hz Wired/USB Only)"),
}

sealed class HardwareAncRouteDecision {
    data class UseHardwareAnc(
        val deviceModel: String,
        val capabilityId: String,
        val evidenceSource: String,
    ) : HardwareAncRouteDecision()

    data class HostFallbackRequired(
        val deviceModel: String,
        val refusalReason: String,
        val availableHostModes: List<HorusHostAcousticMode>,
    ) : HardwareAncRouteDecision()
}

/**
 * P3 — HardwareAncRouter:
 * Checks [DeviceCapabilityRecord] entries from DeviceCapabilityRegistry first.
 * Routes user ANC choice to verified WRITABLE hardware ANC if and only if exposed;
 * otherwise clearly informs the user (e.g., Redmi Buds 4 Lite M2231E1) and offers HORUS host-side modes.
 */
object HardwareAncRouter {
    private val HARDWARE_ANC_CAP_IDS = setOf("hardware_anc", "native_anc", "anc_mode_control")

    fun resolveAncRouting(
        deviceModel: String,
        capabilities: List<DeviceCapabilityRecord>,
        isWiredOrUsbLowLatency: Boolean = false,
    ): HardwareAncRouteDecision {
        val hwCap = capabilities.firstOrNull { cap ->
            cap.capabilityId.lowercase() in HARDWARE_ANC_CAP_IDS &&
                cap.accessMode == CapabilityAccessMode.WRITABLE
        }
        if (hwCap != null) {
            return HardwareAncRouteDecision.UseHardwareAnc(
                deviceModel = deviceModel,
                capabilityId = hwCap.capabilityId,
                evidenceSource = hwCap.evidenceSource,
            )
        }
        val modes = buildList {
            add(HorusHostAcousticMode.AI_ENVIRONMENTAL_FILTER)
            add(HorusHostAcousticMode.ADAPTIVE_MASKING)
            add(HorusHostAcousticMode.TRANSPARENCY_MODE)
            if (isWiredOrUsbLowLatency) {
                add(HorusHostAcousticMode.EXPERIMENTAL_PREDICTIVE_TONAL_LAB)
            }
        }
        return HardwareAncRouteDecision.HostFallbackRequired(
            deviceModel = deviceModel,
            refusalReason = "Hardware ANC is not exposed or writable by $deviceModel; offering HORUS host-side acoustic modes instead (NOT hardware ANC).",
            availableHostModes = modes,
        )
    }
}

/**
 * P3 — Zero-allocation Bluetooth-compatible AI Environmental Filter:
 * - 120 Hz 1-pole wind suppression HPF
 * - 2.2 kHz speech-clarity presence peaking EQ (+0..+4 dB)
 * - Smooth energy noise gate (suppresses stationary low-level background floor)
 * - Mandatory -1.0 dBTP hard safety limiter (`0.89125094` linear)
 */
class AiEnvironmentalFilter(
    sampleRateHz: Int = 48_000,
    speechClarityDb: Float = 3.0f,
    private val gateThresholdLinear: Float = 0.015f,
    private val gateFloorGain: Float = 0.25f,
) {
    companion object {
        const val LIMITER_CEILING_LINEAR = 0.891_250_94f // -1.0 dBTP
    }

    private val sr = sampleRateHz.coerceAtLeast(8_000).toDouble()
    private val hpAlpha: Float
    private var hpPrevIn = 0f
    private var hpPrevOut = 0f
    private var gateGain = 1.0f

    // 2.2 kHz peaking biquad coefficients (precomputed once, zero alloc on audio path)
    private val b0: Float
    private val b1: Float
    private val b2: Float
    private val a1: Float
    private val a2: Float
    private var x1 = 0f
    private var x2 = 0f
    private var y1 = 0f
    private var y2 = 0f

    var windFilterEnabled: Boolean = true
    var speechClarityEnabled: Boolean = true

    init {
        val dt = 1.0 / sr
        val rc = 1.0 / (2.0 * PI * 120.0)
        hpAlpha = (rc / (rc + dt)).toFloat()

        val boost = speechClarityDb.coerceIn(0.0f, 4.0f).toDouble()
        val a = 10.0.pow(boost / 40.0)
        val w0 = 2.0 * PI * 2200.0 / sr
        val alpha = sin(w0) / 2.0
        val a0 = 1.0 + alpha / a
        b0 = ((1.0 + alpha * a) / a0).toFloat()
        b1 = ((-2.0 * cos(w0)) / a0).toFloat()
        b2 = ((1.0 - alpha * a) / a0).toFloat()
        a1 = ((-2.0 * cos(w0)) / a0).toFloat()
        a2 = ((1.0 - alpha / a) / a0).toFloat()
    }

    fun processBlockInPlace(pcm: FloatArray, count: Int = pcm.size): Int {
        val n = count.coerceIn(0, pcm.size)
        if (n == 0) return 0
        var sumSq = 0.0
        for (i in 0 until n) {
            val s = if (pcm[i].isFinite()) pcm[i] else 0f
            sumSq += s * s
        }
        val rms = sqrt(sumSq / n.toDouble()).toFloat()
        val targetGate = if (rms < gateThresholdLinear) gateFloorGain else 1.0f

        var limited = 0
        for (i in 0 until n) {
            var s = if (pcm[i].isFinite()) pcm[i] else 0f
            if (windFilterEnabled) {
                val hp = hpAlpha * (hpPrevOut + s - hpPrevIn)
                hpPrevIn = s
                hpPrevOut = hp
                s = hp
            }
            if (speechClarityEnabled) {
                val y = b0 * s + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
                x2 = x1
                x1 = s
                y2 = y1
                y1 = y
                s = y
            }
            val coeff = if (targetGate > gateGain) 0.08f else 0.01f
            gateGain += coeff * (targetGate - gateGain)
            var out = s * gateGain
            if (out > LIMITER_CEILING_LINEAR) {
                out = LIMITER_CEILING_LINEAR
                limited++
            } else if (out < -LIMITER_CEILING_LINEAR) {
                out = -LIMITER_CEILING_LINEAR
                limited++
            }
            pcm[i] = out
        }
        return limited
    }
}

/**
 * P3 — Zero-allocation AdaptiveMaskingEngine:
 * Generates bounded Pink or Brown acoustic masking noise strictly capped by the hearing guard
 * (`MAX_HEARING_SAFE_LEVEL = 0.35f`, peak <= `-1.0 dBTP`).
 */
class AdaptiveMaskingEngine(seed: Int = 0x51A7_BEEF) {
    companion object {
        const val MAX_HEARING_SAFE_LEVEL = 0.35f
        const val LIMITER_CEILING_LINEAR = 0.891_250_94f
    }

    private var rng = if (seed == 0) 1 else seed
    private var brownAcc = 0f
    private var b0 = 0f; private var b1 = 0f; private var b2 = 0f
    private var b3 = 0f; private var b4 = 0f; private var b5 = 0f; private var b6 = 0f

    private fun nextWhite(): Float {
        var x = rng
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rng = if (x == 0) 1 else x
        return (x.toFloat() / Int.MAX_VALUE.toFloat()).coerceIn(-1.0f, 1.0f)
    }

    fun fillBlockInPlace(dst: FloatArray, kind: MaskingSoundKind, requestedLevel: Float, count: Int = dst.size) {
        val n = count.coerceIn(0, dst.size)
        val safeLevel = if (requestedLevel.isFinite()) requestedLevel.coerceIn(0.0f, MAX_HEARING_SAFE_LEVEL) else 0.0f
        if (kind == MaskingSoundKind.OFF || safeLevel <= 1e-5f) {
            for (i in 0 until n) dst[i] = 0.0f
            return
        }
        for (i in 0 until n) {
            val w = nextWhite()
            val shaped = when (kind) {
                MaskingSoundKind.BROWN -> {
                    brownAcc = (brownAcc + 0.028f * w) * 0.985f
                    (brownAcc * 3.2f).coerceIn(-1.0f, 1.0f)
                }
                MaskingSoundKind.PINK -> {
                    b0 = 0.99886f * b0 + w * 0.0555179f
                    b1 = 0.99332f * b1 + w * 0.0750759f
                    b2 = 0.96900f * b2 + w * 0.1538520f
                    b3 = 0.86650f * b3 + w * 0.3104856f
                    b4 = 0.55000f * b4 + w * 0.5329522f
                    b5 = -0.7616f * b5 - w * 0.0168980f
                    val pink = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362f) * 0.14f
                    b6 = w * 0.115926f
                    pink.coerceIn(-1.0f, 1.0f)
                }
                MaskingSoundKind.OFF -> 0.0f
            }
            dst[i] = (shaped * safeLevel).coerceIn(-LIMITER_CEILING_LINEAR, LIMITER_CEILING_LINEAR)
        }
    }
}

/**
 * Mandatory Nano-Level AcousticSafetyController (Kotlin mirror of Rust horus-dsp AcousticSafetyController):
 * - Hard `-1.0 dBTP` true-peak ceiling before DAC
 * - `< 5 ms` residual-energy divergence guard (zeroes output & trips bypass immediately)
 * - Hard `|phi| < 25°` calibration phase gate
 * - Instant safe bypass on route change, headset disconnect, XRun burst, or clock-drift desync
 */
class AcousticSafetyController(
    private val sampleRateHz: Int = 48_000,
    private val maxDriftPpm: Float = 250.0f,
    private val maxXrunBurst: Int = 3,
) {
    companion object {
        const val LIMITER_CEILING_LINEAR = 0.891_250_94f // -1.0 dBTP
        const val MAX_PHASE_ERROR_DEG = 25.0f
    }

    private val windowLimitSamples: Int = ((sampleRateHz.coerceIn(8_000, 192_000) * 0.004f).toInt()).coerceIn(16, 240)
    private var windowSamples = 0
    private var baseEnergy = 0.0f
    private var resEnergy = 0.0f

    var bypassed: Boolean = true
        private set
    var bypassReason: AncSafetyBypassReason = AncSafetyBypassReason.SECONDARY_PATH_UNCALIBRATED
        private set
    var limitedSamples: Long = 0L
        private set

    fun windowMs(): Float = windowLimitSamples * 1000.0f / sampleRateHz.toFloat()

    /** Enforces the hard |phi| < 25° calibration gate before anti-noise can ever be unmuted. */
    fun applyCalibrationGate(phaseErrorDeg: Float, secondaryPathCalibrated: Boolean): Boolean {
        if (!secondaryPathCalibrated || !phaseErrorDeg.isFinite() || abs(phaseErrorDeg) >= MAX_PHASE_ERROR_DEG) {
            trip(AncSafetyBypassReason.SECONDARY_PATH_UNCALIBRATED)
            return false
        }
        bypassed = false
        bypassReason = AncSafetyBypassReason.NONE
        windowSamples = 0
        baseEnergy = 0f
        resEnergy = 0f
        return true
    }

    fun onRouteOrHeadsetDisconnect() = trip(AncSafetyBypassReason.ROUTE_CHANGED)

    fun observeStreamHealth(xrunBurst: Int, driftPpm: Float): Boolean {
        if (xrunBurst >= maxXrunBurst || !driftPpm.isFinite() || abs(driftPpm) > maxDriftPpm) {
            trip(AncSafetyBypassReason.DEADLINE_MISSED)
            return true
        }
        return false
    }

    fun guardOutputSample(baselineSample: Float, residualSample: Float, antiNoiseOut: Float): Float {
        if (bypassed) return 0.0f
        if (!baselineSample.isFinite() || !residualSample.isFinite() || !antiNoiseOut.isFinite()) {
            trip(AncSafetyBypassReason.NON_FINITE_SIGNAL)
            return 0.0f
        }
        baseEnergy += baselineSample * baselineSample
        resEnergy += residualSample * residualSample
        windowSamples++
        if (windowSamples >= windowLimitSamples) {
            val b = maxOf(baseEnergy, 1e-6f)
            val r = resEnergy
            baseEnergy = 0f
            resEnergy = 0f
            windowSamples = 0
            if (r > b * 1.41f && r > 1e-4f) {
                trip(AncSafetyBypassReason.FILTER_DIVERGED)
                return 0.0f
            }
        }
        return if (abs(antiNoiseOut) > LIMITER_CEILING_LINEAR) {
            limitedSamples++
            antiNoiseOut.coerceIn(-LIMITER_CEILING_LINEAR, LIMITER_CEILING_LINEAR)
        } else {
            antiNoiseOut
        }
    }

    fun trip(reason: AncSafetyBypassReason) {
        bypassed = true
        bypassReason = reason
        windowSamples = 0
        baseEnergy = 0f
        resEnergy = 0f
    }
}
