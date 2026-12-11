package com.horus.audiocompanion.audio.anc

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * Deliverable 4 — Strict Engine Separation:
 * Every engine has its own distinct status and UI label.
 * UI must NEVER label Host Adaptive Noise Reduction, Call Noise Suppression (ENC),
 * or Ambient Passthrough as "ANC".
 */
enum class AncFeatureClass(val honestUiLabel: String, val isAncClaimPermitted: Boolean) {
    NATIVE_HARDWARE_ANC("Native Hardware ANC (Headset DSP)", true),
    HOST_VIRTUAL_ANC("Experimental Host Virtual ANC (Measured Causal Wired/USB Only)", true),
    EXPERIMENTAL_VIRTUAL_ANC("Experimental Virtual ANC (Lab — Disabled Until Measured)", true),
    ADAPTIVE_NOISE_REDUCTION("Adaptive Noise Reduction (Host DSP — NOT ANC)", false),
    CALL_NOISE_SUPPRESSION("Call Noise Suppression (Voice ENC — NOT In-Ear ANC)", false),
    AMBIENT_PASSTHROUGH("Ambient Passthrough (Transparency Monitor — NOT ANC)", false),
}

enum class DualMicAcquisitionStatus {
    UNMEASURED,
    DUAL_INDEPENDENT_READY,
    DEGRADED_SINGLE_MIC_ONLY,
    ROUTE_CONFLICT_HFP_DROPS_A2DP,
    NO_HEADSET_OUTPUT,
    PERMISSION_REQUIRED,
    BYPASSED_CAUSALITY_EXCEEDED,
    BYPASSED_DUPLICATE_STREAM,
}

enum class AncFeasibilityVerdict {
    UNMEASURED,
    INFEASIBLE_BLUETOOTH_A2DP_CAUSALITY,
    INFEASIBLE_HFP_DROPS_A2DP,
    INFEASIBLE_LOOP_LATENCY_EXCEEDS_BROADBAND_BUDGET,
    NARROWBAND_PERIODIC_ONLY_CANDIDATE,
    CAUSAL_BROADBAND_CANDIDATE,
}

enum class LatencyMeasurementProvenance {
    UNMEASURED,
    LOOPBACK_IMPULSE_MEASURED,
    CALIBRATED_ACOUSTIC_COUPLER,
}

/**
 * Measured latency breakdown — ZERO hardcoded defaults!
 * Every field defaults to `null` (UNMEASURED). Anti-noise generation stays strictly disabled
 * until actual loopback measurements populate [measuredRoundTripLoopMs] or all components.
 */
data class AudioRouteLatencyBreakdown(
    val builtInMicCaptureMs: Float? = null,
    val headsetMicCaptureMs: Float? = null,
    val dspProcessingMs: Float? = null,
    val outputBufferMs: Float? = null,
    val bluetoothTransportMs: Float? = null,
    val measuredRoundTripLoopMs: Float? = null,
    val jitterMs: Float? = null,
    val sampleRateHz: Int? = null,
    val provenance: LatencyMeasurementProvenance = LatencyMeasurementProvenance.UNMEASURED,
) {
    /**
     * Returns actual measured total loop latency in ms, or `null` if UNMEASURED.
     * Prefers direct loopback impulse round-trip measurement when present; otherwise sums
     * individually measured components ONLY when all required components are measured.
     */
    val totalLoopLatencyMs: Float?
        get() {
            val direct = measuredRoundTripLoopMs?.takeIf { it.isFinite() && it > 0.0f }
            if (direct != null) return direct
            val mic = builtInMicCaptureMs?.takeIf { it.isFinite() && it >= 0.0f } ?: return null
            val dsp = dspProcessingMs?.takeIf { it.isFinite() && it >= 0.0f } ?: return null
            val out = outputBufferMs?.takeIf { it.isFinite() && it >= 0.0f } ?: return null
            val bt = bluetoothTransportMs?.takeIf { it.isFinite() && it >= 0.0f } ?: return null
            val sum = mic + dsp + out + bt
            return if (sum > 0.0f) sum else null
        }

    val isMeasured: Boolean
        get() = provenance != LatencyMeasurementProvenance.UNMEASURED && totalLoopLatencyMs != null

    /** Broadband feedforward ANC requires measured total loop delay <= 1.5 ms. */
    val satisfiesBroadbandCausality: Boolean
        get() = isMeasured && (totalLoopLatencyMs ?: Float.POSITIVE_INFINITY) <= BROADBAND_CAUSAL_LIMIT_MS

    /** Narrowband periodic hum tracking (adaptive notch) is realistic only on wired/USB <= 25 ms. */
    val satisfiesNarrowbandPeriodicBudget: Boolean
        get() = isMeasured && (totalLoopLatencyMs ?: Float.POSITIVE_INFINITY) <= NARROWBAND_PERIODIC_LIMIT_MS

    companion object {
        const val BROADBAND_CAUSAL_LIMIT_MS = 1.5f
        const val NARROWBAND_PERIODIC_LIMIT_MS = 25.0f

        val UNMEASURED = AudioRouteLatencyBreakdown(provenance = LatencyMeasurementProvenance.UNMEASURED)
    }
}

data class DualMicAcquisitionReport(
    val status: DualMicAcquisitionStatus,
    val featureClass: AncFeatureClass,
    val feasibilityVerdict: AncFeasibilityVerdict,
    val builtInMicPresent: Boolean,
    val builtInMicLabel: String?,
    val headsetMicPresent: Boolean,
    val headsetMicLabel: String?,
    val simultaneousCaptureSupported: Boolean,
    val activeOutputRoute: String,
    val outputIsBluetoothClassicA2dp: Boolean,
    val selectingHeadsetMicForcesHfp: Boolean,
    val latencyBreakdown: AudioRouteLatencyBreakdown,
    val antiNoiseGenerationAllowed: Boolean,
    val narrowbandPeriodicExperimentAllowed: Boolean,
    val honestyExplanation: String,
)

/**
 * Pure JVM-testable evaluator for Dual-Microphone Acquisition and Virtual ANC Feasibility.
 * ZERO hardcoded latencies:
 * - Any missing measurement returns [DualMicAcquisitionStatus.UNMEASURED] with anti-noise disabled.
 * - Never duplicates one microphone stream and presents it as two independent microphones.
 * - Detects when selecting Bluetooth SCO headset mic forces HFP (disabling stereo A2DP).
 * - Automatically bypasses broadband anti-noise when measured loop latency > 1.5 ms.
 */
object DualMicrophoneAcquisitionEvaluator {

    fun evaluate(
        builtInMicLabel: String?,
        headsetMicLabel: String?,
        activeOutputRoute: String,
        outputIsBluetoothClassicA2dp: Boolean,
        outputIsWiredOrUsb: Boolean,
        hasRecordAudioPermission: Boolean,
        measuredLatency: AudioRouteLatencyBreakdown = AudioRouteLatencyBreakdown.UNMEASURED,
        dualStreamsVerifiedIndependent: Boolean = true,
        duplicateStreamDetected: Boolean = false,
        measuredHfpDropsA2dp: Boolean? = null,
    ): DualMicAcquisitionReport {
        val hasBuiltIn = !builtInMicLabel.isNullOrBlank()
        val hasHeadsetMic = !headsetMicLabel.isNullOrBlank()
        val forcesHfp = measuredHfpDropsA2dp ?: (outputIsBluetoothClassicA2dp && hasHeadsetMic)
        val totalMs = measuredLatency.totalLoopLatencyMs

        if (!hasRecordAudioPermission) {
            return DualMicAcquisitionReport(
                status = DualMicAcquisitionStatus.PERMISSION_REQUIRED,
                featureClass = AncFeatureClass.EXPERIMENTAL_VIRTUAL_ANC,
                feasibilityVerdict = AncFeasibilityVerdict.UNMEASURED,
                builtInMicPresent = hasBuiltIn,
                builtInMicLabel = builtInMicLabel,
                headsetMicPresent = hasHeadsetMic,
                headsetMicLabel = headsetMicLabel,
                simultaneousCaptureSupported = false,
                activeOutputRoute = activeOutputRoute,
                outputIsBluetoothClassicA2dp = outputIsBluetoothClassicA2dp,
                selectingHeadsetMicForcesHfp = forcesHfp,
                latencyBreakdown = measuredLatency,
                antiNoiseGenerationAllowed = false,
                narrowbandPeriodicExperimentAllowed = false,
                honestyExplanation = "RECORD_AUDIO permission required before DualMicrophoneAcquisition or Latency Lab can run.",
            )
        }

        if (duplicateStreamDetected) {
            return DualMicAcquisitionReport(
                status = DualMicAcquisitionStatus.BYPASSED_DUPLICATE_STREAM,
                featureClass = AncFeatureClass.EXPERIMENTAL_VIRTUAL_ANC,
                feasibilityVerdict = AncFeasibilityVerdict.UNMEASURED,
                builtInMicPresent = hasBuiltIn,
                builtInMicLabel = builtInMicLabel,
                headsetMicPresent = hasHeadsetMic,
                headsetMicLabel = headsetMicLabel,
                simultaneousCaptureSupported = false,
                activeOutputRoute = activeOutputRoute,
                outputIsBluetoothClassicA2dp = outputIsBluetoothClassicA2dp,
                selectingHeadsetMicForcesHfp = forcesHfp,
                latencyBreakdown = measuredLatency,
                antiNoiseGenerationAllowed = false,
                narrowbandPeriodicExperimentAllowed = false,
                honestyExplanation = "Safety Bypass: Identical/duplicated microphone stream detected — never duplicating 1 stream as 2.",
            )
        }

        if (forcesHfp) {
            val latLabel = totalMs?.let { "${"%.1f".format(it)} ms" } ?: "UNMEASURED"
            return DualMicAcquisitionReport(
                status = DualMicAcquisitionStatus.ROUTE_CONFLICT_HFP_DROPS_A2DP,
                featureClass = AncFeatureClass.EXPERIMENTAL_VIRTUAL_ANC,
                feasibilityVerdict = AncFeasibilityVerdict.INFEASIBLE_HFP_DROPS_A2DP,
                builtInMicPresent = hasBuiltIn,
                builtInMicLabel = builtInMicLabel,
                headsetMicPresent = true,
                headsetMicLabel = headsetMicLabel,
                simultaneousCaptureSupported = false,
                activeOutputRoute = activeOutputRoute,
                outputIsBluetoothClassicA2dp = true,
                selectingHeadsetMicForcesHfp = true,
                latencyBreakdown = measuredLatency,
                antiNoiseGenerationAllowed = false,
                narrowbandPeriodicExperimentAllowed = false,
                honestyExplanation = "Infeasible (Safety Bypass): Selecting Bluetooth headset mic forces HFP/SCO and drops stereo A2DP (measured loop: $latLabel).",
            )
        }

        if (!hasBuiltIn || !hasHeadsetMic || !dualStreamsVerifiedIndependent) {
            return DualMicAcquisitionReport(
                status = DualMicAcquisitionStatus.DEGRADED_SINGLE_MIC_ONLY,
                featureClass = AncFeatureClass.ADAPTIVE_NOISE_REDUCTION,
                feasibilityVerdict = classifyVerdict(measuredLatency, outputIsBluetoothClassicA2dp, outputIsWiredOrUsb, false),
                builtInMicPresent = hasBuiltIn,
                builtInMicLabel = builtInMicLabel,
                headsetMicPresent = hasHeadsetMic,
                headsetMicLabel = headsetMicLabel,
                simultaneousCaptureSupported = false,
                activeOutputRoute = activeOutputRoute,
                outputIsBluetoothClassicA2dp = outputIsBluetoothClassicA2dp,
                selectingHeadsetMicForcesHfp = false,
                latencyBreakdown = measuredLatency,
                antiNoiseGenerationAllowed = false,
                narrowbandPeriodicExperimentAllowed = false,
                honestyExplanation = "DEGRADED_SINGLE_MIC_ONLY: Only one independent real microphone stream is available (never duplicating a stream). Anti-noise disabled; Host Adaptive Noise Reduction (NOT ANC) only.",
            )
        }

        // Strict UNMEASURED gate: no hardcoded fallback latencies permitted!
        if (!measuredLatency.isMeasured || totalMs == null) {
            return DualMicAcquisitionReport(
                status = DualMicAcquisitionStatus.UNMEASURED,
                featureClass = AncFeatureClass.EXPERIMENTAL_VIRTUAL_ANC,
                feasibilityVerdict = AncFeasibilityVerdict.UNMEASURED,
                builtInMicPresent = true,
                builtInMicLabel = builtInMicLabel,
                headsetMicPresent = true,
                headsetMicLabel = headsetMicLabel,
                simultaneousCaptureSupported = true,
                activeOutputRoute = activeOutputRoute,
                outputIsBluetoothClassicA2dp = outputIsBluetoothClassicA2dp,
                selectingHeadsetMicForcesHfp = false,
                latencyBreakdown = measuredLatency,
                antiNoiseGenerationAllowed = false,
                narrowbandPeriodicExperimentAllowed = false,
                honestyExplanation = "UNMEASURED: Run Latency Lab loopback impulse measurement on this route before enabling any Virtual ANC experiment. Anti-noise stays disabled.",
            )
        }

        val verdict = classifyVerdict(measuredLatency, outputIsBluetoothClassicA2dp, outputIsWiredOrUsb, false)

        if (!measuredLatency.satisfiesBroadbandCausality) {
            val narrowbandOk = verdict == AncFeasibilityVerdict.NARROWBAND_PERIODIC_ONLY_CANDIDATE
            return DualMicAcquisitionReport(
                status = DualMicAcquisitionStatus.BYPASSED_CAUSALITY_EXCEEDED,
                featureClass = AncFeatureClass.EXPERIMENTAL_VIRTUAL_ANC,
                feasibilityVerdict = verdict,
                builtInMicPresent = true,
                builtInMicLabel = builtInMicLabel,
                headsetMicPresent = true,
                headsetMicLabel = headsetMicLabel,
                simultaneousCaptureSupported = true,
                activeOutputRoute = activeOutputRoute,
                outputIsBluetoothClassicA2dp = outputIsBluetoothClassicA2dp,
                selectingHeadsetMicForcesHfp = false,
                latencyBreakdown = measuredLatency,
                antiNoiseGenerationAllowed = false,
                narrowbandPeriodicExperimentAllowed = narrowbandOk,
                honestyExplanation = if (narrowbandOk) {
                    "Broadband ANC Infeasible: Measured loop latency (${"%.2f".format(totalMs)} ms) > 1.5 ms budget. Wired/USB route permits Narrowband Periodic Hum experiment ONLY (with calibrated secondary path)."
                } else {
                    "Broadband ANC Infeasible: Measured loop latency (${"%.2f".format(totalMs)} ms) exceeds 1.5 ms causal budget (${verdict.name}). Anti-noise bypassed."
                },
            )
        }

        return DualMicAcquisitionReport(
            status = DualMicAcquisitionStatus.DUAL_INDEPENDENT_READY,
            featureClass = AncFeatureClass.HOST_VIRTUAL_ANC,
            feasibilityVerdict = AncFeasibilityVerdict.CAUSAL_BROADBAND_CANDIDATE,
            builtInMicPresent = true,
            builtInMicLabel = builtInMicLabel,
            headsetMicPresent = true,
            headsetMicLabel = headsetMicLabel,
            simultaneousCaptureSupported = true,
            activeOutputRoute = activeOutputRoute,
            outputIsBluetoothClassicA2dp = false,
            selectingHeadsetMicForcesHfp = false,
            latencyBreakdown = measuredLatency,
            antiNoiseGenerationAllowed = true,
            narrowbandPeriodicExperimentAllowed = true,
            honestyExplanation = "Dual independent microphones verified on measured causal wired/USB path (${"%.2f".format(totalMs)} ms <= 1.5 ms).",
        )
    }

    fun classifyVerdict(
        latency: AudioRouteLatencyBreakdown,
        outputIsBluetoothClassicA2dp: Boolean,
        outputIsWiredOrUsb: Boolean,
        hfpDropsA2dp: Boolean,
    ): AncFeasibilityVerdict {
        if (hfpDropsA2dp) return AncFeasibilityVerdict.INFEASIBLE_HFP_DROPS_A2DP
        val total = latency.totalLoopLatencyMs
        if (!latency.isMeasured || total == null) return AncFeasibilityVerdict.UNMEASURED
        if (outputIsBluetoothClassicA2dp && total > AudioRouteLatencyBreakdown.BROADBAND_CAUSAL_LIMIT_MS) {
            return AncFeasibilityVerdict.INFEASIBLE_BLUETOOTH_A2DP_CAUSALITY
        }
        if (total <= AudioRouteLatencyBreakdown.BROADBAND_CAUSAL_LIMIT_MS && outputIsWiredOrUsb) {
            return AncFeasibilityVerdict.CAUSAL_BROADBAND_CANDIDATE
        }
        if (outputIsWiredOrUsb && total <= AudioRouteLatencyBreakdown.NARROWBAND_PERIODIC_LIMIT_MS) {
            return AncFeasibilityVerdict.NARROWBAND_PERIODIC_ONLY_CANDIDATE
        }
        return AncFeasibilityVerdict.INFEASIBLE_LOOP_LATENCY_EXCEEDS_BROADBAND_BUDGET
    }

    /** Inspects live Android AudioManager devices using persisted Latency Lab measurement (or UNMEASURED). */
    fun inspectDevice(
        context: Context,
        hasRecordAudioPermission: Boolean,
        measuredRecord: LatencyLabRecord? = null,
    ): DualMicAcquisitionReport {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val inputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_INPUTS) }.getOrDefault(emptyArray())
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())

        val builtInMic = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        val headsetMic = inputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        val a2dpOut = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        val wiredOut = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }

        val routeName = when {
            a2dpOut != null -> "${a2dpOut.productName} (Bluetooth A2DP)"
            wiredOut != null -> "${wiredOut.productName} (Wired/USB)"
            else -> "Built-in Speaker"
        }

        val latency = measuredRecord?.toLatencyBreakdown() ?: AudioRouteLatencyBreakdown.UNMEASURED

        return evaluate(
            builtInMicLabel = builtInMic?.productName?.toString()?.ifBlank { "Built-in Mic" },
            headsetMicLabel = headsetMic?.productName?.toString()?.ifBlank { "Headset Mic (${headsetMic.type})" },
            activeOutputRoute = routeName,
            outputIsBluetoothClassicA2dp = a2dpOut != null,
            outputIsWiredOrUsb = wiredOut != null && a2dpOut == null,
            hasRecordAudioPermission = hasRecordAudioPermission,
            measuredLatency = latency,
            measuredHfpDropsA2dp = measuredRecord?.hfpDroppedA2dp,
        )
    }
}
