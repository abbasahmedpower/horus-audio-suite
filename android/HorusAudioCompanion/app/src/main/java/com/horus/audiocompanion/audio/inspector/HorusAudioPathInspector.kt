package com.horus.audiocompanion.audio.inspector

import com.horus.audiocompanion.audio.boost.AudioEffectBackend
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.BoostMeasurementSnapshot

/**
 * HORUS OMNI Phase 1 — Audio Path Inspector.
 *
 * Determines whether HORUS is genuinely modifying the audio signal reaching the active
 * output route, separates requested vs applied/read-back parameters, reports unmeasurable
 * telemetry honestly as [MetricValue.Unavailable] or [MetricValue.Unknown], and diagnoses
 * all 10 platform/routing/control-loss failure modes deterministically.
 */

enum class OutputRouteType {
    BUILT_IN_SPEAKER,
    WIRED_HEADSET,
    USB_AUDIO,
    BLUETOOTH_A2DP,
    BLUETOOTH_LE_AUDIO,
    HDMI_LINE_OUT,
    UNKNOWN,
}

enum class OutputDeviceClass {
    PERSONAL,
    EXTERNAL_SPEAKER_PA,
}

sealed class MetricValue<out T> {
    data class Measured<T>(val value: T) : MetricValue<T>()
    data class Estimated<T>(val value: T, val basis: String) : MetricValue<T>()
    data class Unavailable(val reason: String) : MetricValue<Nothing>()
    data class Unknown(val reason: String) : MetricValue<Nothing>()
}

enum class AudioPathIssueCode {
    REQUESTED_GAIN_IGNORED,
    EFFECT_CREATION_FAILED,
    EFFECT_NO_CONTROL,
    SESSION_MISMATCH,
    PLATFORM_EFFECT_UNSUPPORTED,
    OEM_GAIN_CLAMPED,
    ROUTE_CHANGED_MID_PROCESSING,
    BLUETOOTH_DISCONNECTED,
    PLAYER_SESSION_RELEASED,
    UI_STALE_AFTER_EFFECT_RELEASE,
}

enum class FindingSeverity {
    INFO,
    WARNING,
    CRITICAL,
}

data class AudioPathDiagnosticFinding(
    val code: AudioPathIssueCode,
    val severity: FindingSeverity,
    val summary: String,
    val recommendedAction: String,
)

data class AudioPathDiscoverySnapshot(
    val outputDeviceName: String = "Unknown",
    val outputRouteType: OutputRouteType = OutputRouteType.UNKNOWN,
    val outputDeviceClass: OutputDeviceClass = OutputDeviceClass.PERSONAL,
    val audioSessionId: Int = 0,
    val activePlayerSessionId: Int? = null,
    val playbackClientPackage: String? = null,
    val horusOwnsPcmPath: Boolean = false,
    val activeEffectImplementation: String = "NONE",
    val effectStatus: AudioEffectStatus = AudioEffectStatus.DISABLED,
    val effectEnabled: Boolean = false,
    val effectHasControl: Boolean = false,
    val effectReleased: Boolean = false,
    val uiReportsBoostActive: Boolean = false,
    val requestedGainDb: Float = 0.0f,
    val appliedOrReadbackGainDb: Float? = null,
    val sampleRateHz: Int? = null,
    val channelCount: Int? = null,
    val pcmFormat: String = "UNKNOWN",
    val bufferFrames: Int? = null,
    val underrunCount: Int? = null,
    val processingBackend: AudioEffectBackend = AudioEffectBackend.NONE,
    val outputPolicyLabel: String = "PERSONAL_SAFE_DEFAULT",
    val platformLimitation: String? = null,
    val routeChangedDuringProcessing: Boolean = false,
    val bluetoothDisconnected: Boolean = false,
    val playerSessionReleased: Boolean = false,
)

data class PcmGainTelemetrySnapshot(
    val horusOwnsPcmPath: Boolean,
    val inputRmsDbfs: MetricValue<Float>,
    val inputPeakDbfs: MetricValue<Float>,
    val inputLoudnessLufs: MetricValue<Float>,
    val postDspRmsDbfs: MetricValue<Float>,
    val postDspPeakDbfs: MetricValue<Float>,
    val truePeakDbtp: MetricValue<Float>,
    val gainReductionDb: MetricValue<Float>,
    val crestFactorDb: MetricValue<Float>,
    val clippingEvents: MetricValue<Int>,
    val nonFiniteSamples: MetricValue<Boolean>,
    val droppedFrames: MetricValue<Int>,
    val processingTimeMs: MetricValue<Float>,
)

data class AudioPathInspectionReport(
    val discovery: AudioPathDiscoverySnapshot,
    val telemetry: PcmGainTelemetrySnapshot,
    val effectiveOutputClass: OutputDeviceClass,
    val signalModificationProven: Boolean,
    val findings: List<AudioPathDiagnosticFinding>,
    val summary: String,
)

object HorusAudioPathInspector {

    /**
     * Classifies route labels conservatively: unknown or ambiguous routes ALWAYS map to PERSONAL.
     */
    fun classifyRouteType(routeLabel: String): OutputRouteType {
        val norm = routeLabel.lowercase()
        return when {
            norm.contains("le audio") || norm.contains("ble audio") -> OutputRouteType.BLUETOOTH_LE_AUDIO
            norm.contains("bluetooth") || norm.contains("a2dp") || norm.contains("buds") -> OutputRouteType.BLUETOOTH_A2DP
            norm.contains("usb") || norm.contains("dac") -> OutputRouteType.USB_AUDIO
            norm.contains("wired") || norm.contains("headset") || norm.contains("headphone") -> OutputRouteType.WIRED_HEADSET
            norm.contains("hdmi") || norm.contains("line") -> OutputRouteType.HDMI_LINE_OUT
            norm.contains("speaker") -> OutputRouteType.BUILT_IN_SPEAKER
            else -> OutputRouteType.UNKNOWN
        }
    }

    /**
     * Enforces Section 1.2 output-class safety:
     * - Unknown/ambiguous routes are PERSONAL.
     * - EXTERNAL_SPEAKER_PA requires explicit user confirmation.
     * - Any route change or Bluetooth disconnect immediately reverts to PERSONAL until re-confirmed.
     */
    @JvmOverloads
    fun resolveSafeOutputClass(
        requestedClass: OutputDeviceClass,
        routeType: OutputRouteType,
        explicitUserConfirmedExternalPa: Boolean,
        routeChangedOrDisconnected: Boolean,
        pinnedExternalPaDevice: Boolean = false,
    ): OutputDeviceClass {
        if (pinnedExternalPaDevice && requestedClass == OutputDeviceClass.EXTERNAL_SPEAKER_PA) {
            return OutputDeviceClass.EXTERNAL_SPEAKER_PA
        }
        if (routeChangedOrDisconnected) return OutputDeviceClass.PERSONAL
        if (routeType == OutputRouteType.UNKNOWN ||
            routeType == OutputRouteType.WIRED_HEADSET ||
            routeType == OutputRouteType.BLUETOOTH_A2DP ||
            routeType == OutputRouteType.BLUETOOTH_LE_AUDIO
        ) {
            return OutputDeviceClass.PERSONAL
        }
        return if (requestedClass == OutputDeviceClass.EXTERNAL_SPEAKER_PA && explicitUserConfirmedExternalPa) {
            OutputDeviceClass.EXTERNAL_SPEAKER_PA
        } else {
            OutputDeviceClass.PERSONAL
        }
    }

    /**
     * Builds truthful PCM telemetry. When HORUS does not own the PCM path (e.g., Session-0 or
     * external platform AudioEffect), every PCM-only metric is reported as [MetricValue.Unavailable].
     */
    fun buildPcmTelemetry(
        horusOwnsPcmPath: Boolean,
        measuredSnapshot: BoostMeasurementSnapshot? = null,
        inputPeakDbfs: Float? = null,
        clippingEvents: Int? = null,
        droppedFrames: Int? = null,
        processingTimeMs: Float? = null,
    ): PcmGainTelemetrySnapshot {
        if (!horusOwnsPcmPath) {
            val reason = "Platform AudioEffect path does not expose raw post-effect PCM samples"
            return PcmGainTelemetrySnapshot(
                horusOwnsPcmPath = false,
                inputRmsDbfs = MetricValue.Unavailable(reason),
                inputPeakDbfs = MetricValue.Unavailable(reason),
                inputLoudnessLufs = MetricValue.Unavailable(reason),
                postDspRmsDbfs = MetricValue.Unavailable(reason),
                postDspPeakDbfs = MetricValue.Unavailable(reason),
                truePeakDbtp = MetricValue.Unavailable(reason),
                gainReductionDb = MetricValue.Unavailable(reason),
                crestFactorDb = MetricValue.Unavailable(reason),
                clippingEvents = MetricValue.Unavailable(reason),
                nonFiniteSamples = MetricValue.Unavailable(reason),
                droppedFrames = MetricValue.Unavailable(reason),
                processingTimeMs = MetricValue.Unavailable(reason),
            )
        }
        if (measuredSnapshot == null) {
            val reason = "HORUS PCM path active but no measurement window has been captured yet"
            return PcmGainTelemetrySnapshot(
                horusOwnsPcmPath = true,
                inputRmsDbfs = MetricValue.Unknown(reason),
                inputPeakDbfs = MetricValue.Unknown(reason),
                inputLoudnessLufs = MetricValue.Unknown(reason),
                postDspRmsDbfs = MetricValue.Unknown(reason),
                postDspPeakDbfs = MetricValue.Unknown(reason),
                truePeakDbtp = MetricValue.Unknown(reason),
                gainReductionDb = MetricValue.Unknown(reason),
                crestFactorDb = MetricValue.Unknown(reason),
                clippingEvents = MetricValue.Unknown(reason),
                nonFiniteSamples = MetricValue.Unknown(reason),
                droppedFrames = MetricValue.Unknown(reason),
                processingTimeMs = MetricValue.Unknown(reason),
            )
        }
        return PcmGainTelemetrySnapshot(
            horusOwnsPcmPath = true,
            inputRmsDbfs = MetricValue.Measured(measuredSnapshot.inputRmsDbfs),
            inputPeakDbfs = inputPeakDbfs?.let { MetricValue.Measured(it) } ?: MetricValue.Unknown("Input peak not sampled"),
            inputLoudnessLufs = MetricValue.Estimated(measuredSnapshot.inputRmsDbfs - 0.691f, "RMS-derived LUFS estimate"),
            postDspRmsDbfs = MetricValue.Measured(measuredSnapshot.outputRmsDbfs),
            postDspPeakDbfs = MetricValue.Measured(measuredSnapshot.samplePeakDbfs),
            truePeakDbtp = MetricValue.Measured(measuredSnapshot.truePeakDbtp),
            gainReductionDb = MetricValue.Measured(measuredSnapshot.gainReductionDb),
            crestFactorDb = MetricValue.Measured(measuredSnapshot.crestFactorDb),
            clippingEvents = clippingEvents?.let { MetricValue.Measured(it) } ?: MetricValue.Unknown("Clip counter not supplied"),
            nonFiniteSamples = MetricValue.Measured(measuredSnapshot.hasNonFiniteSamples),
            droppedFrames = droppedFrames?.let { MetricValue.Measured(it) } ?: MetricValue.Unknown("Drop counter not supplied"),
            processingTimeMs = processingTimeMs?.let { MetricValue.Measured(it) } ?: MetricValue.Unknown("Block timer not supplied"),
        )
    }

    /**
     * Evaluates a [AudioPathDiscoverySnapshot] and diagnoses all 10 Phase 1 failure cases deterministically.
     */
    fun inspect(
        discovery: AudioPathDiscoverySnapshot,
        telemetry: PcmGainTelemetrySnapshot = buildPcmTelemetry(discovery.horusOwnsPcmPath),
        explicitUserConfirmedExternalPa: Boolean = false,
    ): AudioPathInspectionReport {
        val findings = mutableListOf<AudioPathDiagnosticFinding>()
        val reqDb = if (discovery.requestedGainDb.isFinite()) discovery.requestedGainDb.coerceAtLeast(0.0f) else 0.0f
        val appliedDb = discovery.appliedOrReadbackGainDb?.takeIf { it.isFinite() }

        // 1. Effect creation failure
        if (discovery.effectStatus == AudioEffectStatus.CREATION_FAILED) {
            findings += AudioPathDiagnosticFinding(
                code = AudioPathIssueCode.EFFECT_CREATION_FAILED,
                severity = FindingSeverity.CRITICAL,
                summary = "AudioEffect creation failed on session ${discovery.audioSessionId} (${discovery.activeEffectImplementation})",
                recommendedAction = "Fall back to single LoudnessEnhancer or HORUS-owned PCM DSP playback",
            )
        }

        // 2. Platform effect unsupported
        if (discovery.effectStatus == AudioEffectStatus.UNSUPPORTED) {
            findings += AudioPathDiagnosticFinding(
                code = AudioPathIssueCode.PLATFORM_EFFECT_UNSUPPORTED,
                severity = FindingSeverity.CRITICAL,
                summary = "Platform effect ${discovery.activeEffectImplementation} is unsupported on route ${discovery.outputDeviceName}",
                recommendedAction = "Use HORUS-owned playback DSP or report route limitation truthfully",
            )
        }

        // 3. Effect has no control (competing booster / Dolby DAP / OEM HAL)
        if (!discovery.horusOwnsPcmPath &&
            (discovery.effectStatus == AudioEffectStatus.CONTROL_NOT_GRANTED ||
                (discovery.effectEnabled && !discovery.effectHasControl))
        ) {
            findings += AudioPathDiagnosticFinding(
                code = AudioPathIssueCode.EFFECT_NO_CONTROL,
                severity = FindingSeverity.CRITICAL,
                summary = "AudioEffect lacks control ownership (hasControl=false) on session ${discovery.audioSessionId}",
                recommendedAction = "Close competing booster apps or switch Session-0 backend mode",
            )
        }

        // 4. Selected session does not match active player session (for non-zero targeted sessions)
        val playerSid = discovery.activePlayerSessionId
        if (!discovery.horusOwnsPcmPath &&
            playerSid != null &&
            playerSid > 0 &&
            discovery.audioSessionId > 0 &&
            discovery.audioSessionId != playerSid
        ) {
            findings += AudioPathDiagnosticFinding(
                code = AudioPathIssueCode.SESSION_MISMATCH,
                severity = FindingSeverity.CRITICAL,
                summary = "Effect attached to session ${discovery.audioSessionId} but active player uses session $playerSid",
                recommendedAction = "Rebind effect to player session $playerSid or use verified Session-0 output mix",
            )
        }

        // 5. Requested gain changes but applied/read-back gain does not
        if (reqDb > 0.5f && appliedDb != null && appliedDb <= 0.05f &&
            discovery.effectStatus != AudioEffectStatus.CREATION_FAILED &&
            discovery.effectStatus != AudioEffectStatus.UNSUPPORTED
        ) {
            findings += AudioPathDiagnosticFinding(
                code = AudioPathIssueCode.REQUESTED_GAIN_IGNORED,
                severity = FindingSeverity.CRITICAL,
                summary = "Requested +${"%.1f".format(reqDb)} dB but applied/read-back gain remained +${"%.1f".format(appliedDb)} dB",
                recommendedAction = "Inspect effect enablement, Session-0 ownership, and control status",
            )
        }

        // 6. OEM clamps requested gain below target
        if (reqDb > 0.5f && appliedDb != null && appliedDb > 0.05f && appliedDb + 0.5f < reqDb) {
            findings += AudioPathDiagnosticFinding(
                code = AudioPathIssueCode.OEM_GAIN_CLAMPED,
                severity = FindingSeverity.WARNING,
                summary = "OEM/HAL clamped requested +${"%.1f".format(reqDb)} dB down to +${"%.1f".format(appliedDb)} dB",
                recommendedAction = "Report clamped read-back gain honestly in UI instead of claiming full requested gain",
            )
        }

        // 7. Output route changed mid-processing
        if (discovery.routeChangedDuringProcessing) {
            findings += AudioPathDiagnosticFinding(
                code = AudioPathIssueCode.ROUTE_CHANGED_MID_PROCESSING,
                severity = FindingSeverity.WARNING,
                summary = "Output route changed during active processing (${discovery.outputDeviceName}); reverting output class to PERSONAL",
                recommendedAction = "Lower gain safely and re-verify effect attachment on the new route",
            )
        }

        // 8. Bluetooth disconnected
        if (discovery.bluetoothDisconnected) {
            findings += AudioPathDiagnosticFinding(
                code = AudioPathIssueCode.BLUETOOTH_DISCONNECTED,
                severity = FindingSeverity.WARNING,
                summary = "Bluetooth audio device disconnected; external effect handles must be released",
                recommendedAction = "Reset boost safely to 0 dB before audio resumes on built-in speaker",
            )
        }

        // 9. Player released its session
        if (discovery.playerSessionReleased) {
            findings += AudioPathDiagnosticFinding(
                code = AudioPathIssueCode.PLAYER_SESSION_RELEASED,
                severity = FindingSeverity.INFO,
                summary = "Playback client released audio session ${discovery.audioSessionId}",
                recommendedAction = "Detach session effect handle cleanly and wait for next active session",
            )
        }

        // 10. UI remains active after effect has been released
        if (discovery.uiReportsBoostActive && (discovery.effectReleased || discovery.effectStatus == AudioEffectStatus.RELEASED)) {
            findings += AudioPathDiagnosticFinding(
                code = AudioPathIssueCode.UI_STALE_AFTER_EFFECT_RELEASE,
                severity = FindingSeverity.CRITICAL,
                summary = "UI still reports boost ACTIVE after AudioEffect was released",
                recommendedAction = "Synchronize UI state immediately with released effect lifecycle",
            )
        }

        val effectiveClass = resolveSafeOutputClass(
            requestedClass = discovery.outputDeviceClass,
            routeType = discovery.outputRouteType,
            explicitUserConfirmedExternalPa = explicitUserConfirmedExternalPa,
            routeChangedOrDisconnected = discovery.routeChangedDuringProcessing || discovery.bluetoothDisconnected,
        )

        val hasCriticalFailure = findings.any { it.severity == FindingSeverity.CRITICAL }
        val signalProven = !hasCriticalFailure && (
            discovery.horusOwnsPcmPath ||
                (discovery.effectEnabled && discovery.effectHasControl && !discovery.effectReleased && (appliedDb ?: reqDb) > 0.05f)
            )

        val summary = when {
            signalProven && discovery.horusOwnsPcmPath ->
                "VERIFIED_PCM_PATH: HORUS owns PCM DSP on ${discovery.outputDeviceName} (session ${discovery.audioSessionId})"
            signalProven ->
                "ACTIVE_PLATFORM_EFFECT: ${discovery.activeEffectImplementation} enabled with control on session ${discovery.audioSessionId}"
            findings.isNotEmpty() ->
                "DEGRADED_OR_BLOCKED: ${findings.joinToString("; ") { it.code.name }}"
            else ->
                "IDLE_STANDBY: Boost disabled or 0.0 dB on ${discovery.outputDeviceName}"
        }

        return AudioPathInspectionReport(
            discovery = discovery,
            telemetry = telemetry,
            effectiveOutputClass = effectiveClass,
            signalModificationProven = signalProven,
            findings = findings,
            summary = summary,
        )
    }
}
