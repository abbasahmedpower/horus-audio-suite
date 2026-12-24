package com.horus.audiocompanion.audio.boost

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.BuildConfig
import com.horus.audiocompanion.audio.AudioRouteResolver
import java.util.UUID

/**
 * Status vocabulary for OEM audio diagnostic fields (WP-02.01B).
 * Never equates descriptor presence or object creation with active processing or audible gain.
 */
object HorusDiagnosticStatus {
    const val VERIFIED_VALUE = "VERIFIED_VALUE"
    const val AVAILABLE_NOT_ACTIVE = "AVAILABLE_NOT_ACTIVE"
    const val ACTIVE_CONTROL_VERIFIED = "ACTIVE_CONTROL_VERIFIED"
    const val CONTROL_NOT_HELD = "CONTROL_NOT_HELD"
    const val NOT_EXPOSED_BY_ANDROID = "NOT_EXPOSED_BY_ANDROID"
    const val UNKNOWN = "UNKNOWN"

    fun failed(reason: String): String = "FAILED(${HorusDiagnosticsRedactor.redact(reason)})"
}

/**
 * Privacy redactor for diagnostic exports:
 * Redacts Bluetooth MAC addresses, personal filesystem paths, credentials/tokens,
 * private URI query/userinfo, and email/account identifiers.
 */
object HorusDiagnosticsRedactor {
    private val MAC_COLON_REGEX = Regex("""\b([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\b""")
    private val MAC_DASH_REGEX = Regex("""\b([0-9A-Fa-f]{2}-){5}[0-9A-Fa-f]{2}\b""")
    private val ANDROID_PATH_REGEX = Regex("""(/(storage|sdcard|data/user|data/data|mnt)/[^\s,;)'"]+)""")
    private val WIN_USER_PATH_REGEX = Regex("""([A-Za-z]:\\Users\\[^\s,;)'"]+)""")
    private val EMAIL_REGEX = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    private val URI_USERINFO_REGEX = Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)([^/\s@]+)@""")
    private val SECRET_KV_REGEX = Regex("""(?i)\b(password|passwd|token|secret|apikey|api_key|authorization|bearer)\s*[:=]\s*([^\s,;]+)""")

    fun redact(input: String): String {
        var out = input
        out = MAC_COLON_REGEX.replace(out, "[REDACTED_BT_MAC]")
        out = MAC_DASH_REGEX.replace(out, "[REDACTED_BT_MAC]")
        out = ANDROID_PATH_REGEX.replace(out, "[REDACTED_PATH]")
        out = WIN_USER_PATH_REGEX.replace(out, "[REDACTED_PATH]")
        out = URI_USERINFO_REGEX.replace(out, "$1[REDACTED_USERINFO]@")
        out = EMAIL_REGEX.replace(out, "[REDACTED_ACCOUNT]")
        out = SECRET_KV_REGEX.replace(out) { m -> "${m.groupValues[1]}=[REDACTED]" }
        return out
    }
}

data class DiagnosticEffectRecord(
    val category: String,
    val name: String,
    val implementor: String,
    val typeUuid: String,
    val descriptorAvailable: Boolean = true,
    val initializationAttempted: Boolean = false,
    val initializationSucceeded: Boolean? = null,
    val controlHeld: Boolean? = null,
    val effectEnabled: Boolean? = null,
)

data class DiagnosticOutputDeviceRecord(
    val deviceTypeName: String,
    val deviceTypeCode: Int,
    val productNameRedacted: String,
    val isSink: Boolean,
)

data class HorusOemAudioDiagnosticSnapshot(
    val manufacturer: String,
    val model: String,
    val buildDisplay: String,
    val sdkInt: Int,
    val appVersion: String,
    val appBuildVariant: String,
    val exposedEffects: List<DiagnosticEffectRecord>,
    val effectQueryStatus: String,
    val outputDevices: List<DiagnosticOutputDeviceRecord>,
    val observableCurrentRoute: String,
    val horusOwnPlaybackActive: Boolean,
    val announcedExternalSessionCount: Int,
    val publicPlaybackConfigCount: Int?,
    val privateAudioFlingerSessionsStatus: String = HorusDiagnosticStatus.NOT_EXPOSED_BY_ANDROID,
    val oemInternalHalRouteStatus: String = HorusDiagnosticStatus.NOT_EXPOSED_BY_ANDROID,
    val telemetry: OemEngineTelemetry,
    val ignoringBatteryOptimizations: Boolean?,
    val recordAudioPermissionGranted: Boolean?,
    val bluetoothConnectPermissionGranted: Boolean?,
    val serviceStatus: String,
)

object HorusOemAudioDiagnostics {

    fun collect(
        context: Context,
        telemetry: OemEngineTelemetry,
        horusOwnPlaybackActive: Boolean,
        announcedExternalSessionCount: Int,
        serviceStatus: String = HorusDiagnosticStatus.UNKNOWN,
    ): HorusOemAudioDiagnosticSnapshot {
        val audioManager = runCatching {
            context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        }.getOrNull()

        val (effects, effectQueryStatus) = runCatching {
            val raw = AudioEffect.queryEffects().orEmpty()
            val records = raw.map { d ->
                DiagnosticEffectRecord(
                    category = classifyEffectType(d.type),
                    name = HorusDiagnosticsRedactor.redact(d.name.orEmpty().ifBlank { HorusDiagnosticStatus.UNKNOWN }),
                    implementor = HorusDiagnosticsRedactor.redact(d.implementor.orEmpty().ifBlank { HorusDiagnosticStatus.UNKNOWN }),
                    typeUuid = d.type?.toString() ?: HorusDiagnosticStatus.UNKNOWN,
                    descriptorAvailable = true,
                    initializationAttempted = isEngineCategoryMatched(d.type, telemetry.activeEngine),
                    initializationSucceeded = if (isEngineCategoryMatched(d.type, telemetry.activeEngine)) {
                        telemetry.engineClassName != null
                    } else null,
                    controlHeld = if (isEngineCategoryMatched(d.type, telemetry.activeEngine)) telemetry.hasControl else null,
                    effectEnabled = if (isEngineCategoryMatched(d.type, telemetry.activeEngine)) telemetry.isEnabled else null,
                )
            }
            records to HorusDiagnosticStatus.VERIFIED_VALUE
        }.getOrElse { err ->
            emptyList<DiagnosticEffectRecord>() to HorusDiagnosticStatus.failed(err.javaClass.simpleName)
        }

        val outputs = runCatching {
            audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty().map { dev ->
                DiagnosticOutputDeviceRecord(
                    deviceTypeName = deviceTypeLabel(dev.type),
                    deviceTypeCode = dev.type,
                    productNameRedacted = HorusDiagnosticsRedactor.redact(
                        dev.productName?.toString().orEmpty().ifBlank { HorusDiagnosticStatus.UNKNOWN },
                    ),
                    isSink = dev.isSink,
                )
            }
        }.getOrDefault(emptyList())

        val routeLabel = if (audioManager != null) {
            runCatching { AudioRouteResolver.detectActiveOutputRouteLabel(audioManager) }
                .getOrDefault(HorusDiagnosticStatus.UNKNOWN)
        } else {
            HorusDiagnosticStatus.UNKNOWN
        }

        val playbackCount = if (audioManager != null) {
            runCatching { audioManager.activePlaybackConfigurations.size }.getOrNull()
        } else {
            null
        }

        val ignoringBattery = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrNull()

        val recordAudioGranted = runCatching {
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        }.getOrNull()

        val btConnectGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            }.getOrNull()
        } else {
            null
        }

        return HorusOemAudioDiagnosticSnapshot(
            manufacturer = Build.MANUFACTURER.orEmpty().ifBlank { HorusDiagnosticStatus.UNKNOWN },
            model = Build.MODEL.orEmpty().ifBlank { HorusDiagnosticStatus.UNKNOWN },
            buildDisplay = Build.DISPLAY.orEmpty().ifBlank { HorusDiagnosticStatus.UNKNOWN },
            sdkInt = Build.VERSION.SDK_INT,
            appVersion = BuildConfig.VERSION_NAME,
            appBuildVariant = BuildConfig.BUILD_TYPE,
            exposedEffects = effects,
            effectQueryStatus = effectQueryStatus,
            outputDevices = outputs,
            observableCurrentRoute = routeLabel,
            horusOwnPlaybackActive = horusOwnPlaybackActive,
            announcedExternalSessionCount = announcedExternalSessionCount,
            publicPlaybackConfigCount = playbackCount,
            telemetry = telemetry,
            ignoringBatteryOptimizations = ignoringBattery,
            recordAudioPermissionGranted = recordAudioGranted,
            bluetoothConnectPermissionGranted = btConnectGranted,
            serviceStatus = serviceStatus,
        )
    }

    fun formatReport(snapshot: HorusOemAudioDiagnosticSnapshot): String {
        val t = snapshot.telemetry
        val controlStatus = when {
            t.hasControl == true && t.isEnabled == true -> HorusDiagnosticStatus.ACTIVE_CONTROL_VERIFIED
            t.hasControl == true && t.isEnabled == false -> HorusDiagnosticStatus.AVAILABLE_NOT_ACTIVE
            t.hasControl == false -> HorusDiagnosticStatus.CONTROL_NOT_HELD
            t.lastError != null -> HorusDiagnosticStatus.failed(t.lastError)
            else -> HorusDiagnosticStatus.UNKNOWN
        }
        val raw = buildString {
            appendLine("=== HORUS OEM AUDIO DIAGNOSTICS (WP-02.01B) ===")
            appendLine("Note: Local export only. No cloud upload. Descriptor presence does not prove audible gain.")
            appendLine()
            appendLine("[Device]")
            appendLine("manufacturer=${snapshot.manufacturer}")
            appendLine("model=${snapshot.model}")
            appendLine("build_display=${snapshot.buildDisplay}")
            appendLine("sdk_int=${snapshot.sdkInt}")
            appendLine("app_version=${snapshot.appVersion}")
            appendLine("app_build_variant=${snapshot.appBuildVariant}")
            appendLine()
            appendLine("[Engine & A/B Limiter Experiment]")
            appendLine("oem_status=${t.status.name}")
            appendLine("production_status=${t.productionStatus.name}")
            appendLine("control_verification=$controlStatus")
            appendLine("active_engine=${t.activeEngine.name}")
            appendLine("engine_class=${t.engineClassName ?: HorusDiagnosticStatus.UNKNOWN}")
            appendLine("session_id=${t.sessionId?.toString() ?: HorusDiagnosticStatus.UNKNOWN}")
            appendLine("requested_priority=${t.requestedPriority}")
            appendLine("requested_gain_db=${t.requestedGainDb?.let { "%.2f".format(it) } ?: HorusDiagnosticStatus.UNKNOWN}")
            appendLine("has_control=${t.hasControl?.toString() ?: HorusDiagnosticStatus.UNKNOWN}")
            appendLine("is_enabled=${t.isEnabled?.toString() ?: HorusDiagnosticStatus.UNKNOWN}")
            appendLine("applied_configuration=${t.appliedConfiguration ?: HorusDiagnosticStatus.UNKNOWN}")
            appendLine("selected_ab_profile=${t.activeProfile.name}")
            appendLine("experimental_dynamics_limiter_enabled=${t.experimentalLimiterEnabled}")
            appendLine("limiter_config=${t.limiterConfigSummary ?: "DISABLED_OR_NOT_APPLICABLE"}")
            appendLine("selected_diagnostic_session=${t.selectedDiagnosticSessionId?.toString() ?: "NO_ELIGIBLE_DIAGNOSTIC_SESSION"}")
            appendLine("last_error=${t.lastError ?: "NONE"}")
            appendLine("last_reattach_result=${t.lastReattachResult ?: HorusDiagnosticStatus.UNKNOWN}")
            appendLine("last_rollback_status=${t.lastRollbackStatus ?: "NONE"}")
            appendLine()
            appendLine("[Output Route & Playback Observation]")
            appendLine("observable_current_route=${snapshot.observableCurrentRoute}")
            appendLine("oem_internal_hal_route=${snapshot.oemInternalHalRouteStatus}")
            appendLine("horus_own_playback_active=${snapshot.horusOwnPlaybackActive}")
            appendLine("announced_external_sessions=${snapshot.announcedExternalSessionCount}")
            appendLine("public_playback_configs=${snapshot.publicPlaybackConfigCount?.toString() ?: HorusDiagnosticStatus.UNKNOWN}")
            appendLine("private_audioflinger_session_ids=${snapshot.privateAudioFlingerSessionsStatus}")
            appendLine("output_devices_count=${snapshot.outputDevices.size}")
            snapshot.outputDevices.forEachIndexed { idx, dev ->
                appendLine("  output[$idx]=type:${dev.deviceTypeName}(${dev.deviceTypeCode}),product:${dev.productNameRedacted},sink:${dev.isSink}")
            }
            appendLine()
            appendLine("[AudioEffect Descriptors (AudioEffect.queryEffects)]")
            appendLine("query_status=${snapshot.effectQueryStatus}")
            appendLine("descriptor_count=${snapshot.exposedEffects.size}")
            snapshot.exposedEffects.forEachIndexed { idx, eff ->
                appendLine(
                    "  effect[$idx]=cat:${eff.category},name:${eff.name},impl:${eff.implementor}," +
                        "descriptorAvailable:${eff.descriptorAvailable},initAttempted:${eff.initializationAttempted}," +
                        "initSucceeded:${eff.initializationSucceeded ?: HorusDiagnosticStatus.UNKNOWN}," +
                        "controlHeld:${eff.controlHeld ?: HorusDiagnosticStatus.UNKNOWN}," +
                        "enabled:${eff.effectEnabled ?: HorusDiagnosticStatus.UNKNOWN}",
                )
            }
            appendLine()
            appendLine("[Power & Permissions]")
            appendLine("ignoring_battery_optimizations=${snapshot.ignoringBatteryOptimizations?.toString() ?: HorusDiagnosticStatus.UNKNOWN}")
            appendLine("record_audio_permission=${snapshot.recordAudioPermissionGranted?.toString() ?: HorusDiagnosticStatus.UNKNOWN}")
            appendLine("bluetooth_connect_permission=${snapshot.bluetoothConnectPermissionGranted?.toString() ?: HorusDiagnosticStatus.NOT_EXPOSED_BY_ANDROID}")
            appendLine("service_status=${snapshot.serviceStatus}")
        }
        return HorusDiagnosticsRedactor.redact(raw)
    }

    fun collectAndFormat(
        context: Context,
        telemetry: OemEngineTelemetry,
        horusOwnPlaybackActive: Boolean,
        announcedExternalSessionCount: Int,
        serviceStatus: String = HorusDiagnosticStatus.UNKNOWN,
    ): String = formatReport(
        collect(
            context = context,
            telemetry = telemetry,
            horusOwnPlaybackActive = horusOwnPlaybackActive,
            announcedExternalSessionCount = announcedExternalSessionCount,
            serviceStatus = serviceStatus,
        ),
    )

    private fun classifyEffectType(type: UUID?): String = when (type) {
        AudioEffect.EFFECT_TYPE_DYNAMICS_PROCESSING -> "DynamicsProcessing"
        AudioEffect.EFFECT_TYPE_LOUDNESS_ENHANCER -> "LoudnessEnhancer"
        AudioEffect.EFFECT_TYPE_EQUALIZER -> "Equalizer"
        AudioEffect.EFFECT_TYPE_BASS_BOOST -> "BassBoost"
        AudioEffect.EFFECT_TYPE_VIRTUALIZER -> "Virtualizer"
        else -> "Other"
    }

    private fun isEngineCategoryMatched(type: UUID?, engine: OemEffectEngineKind): Boolean = when (engine) {
        OemEffectEngineKind.DYNAMICS_PROCESSING -> type == AudioEffect.EFFECT_TYPE_DYNAMICS_PROCESSING
        OemEffectEngineKind.LOUDNESS_ENHANCER -> type == AudioEffect.EFFECT_TYPE_LOUDNESS_ENHANCER
        OemEffectEngineKind.NONE -> false
    }

    private fun deviceTypeLabel(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "BUILTIN_SPEAKER"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "BUILTIN_EARPIECE"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH_A2DP"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BLUETOOTH_SCO"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE_SPEAKER"
        else -> "TYPE_$type"
    }
}
