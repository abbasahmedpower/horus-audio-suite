package com.horus.audiocompanion.bluetooth

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.provider.Settings

/**
 * HORUS GENESIS — Truthful Bluetooth Codec Intelligence & Switching Hub.
 * - Never fabricates LDAC / aptX Lossless on SBC-only hardware.
 * - Android 16 / SDK 36 hidden-API safe (catches SecurityException / reflection failures cleanly).
 * - Automatically engages SBC Hi-Res Rescue (-0.5 dBTP encoder-safe ceiling + 8-16 kHz Air Exciter)
 *   when the active Bluetooth route is SBC or an unknown budget earbud.
 */
enum class HorusBluetoothCodec(
    val displayLabel: String,
    val typicalBitrateKbps: String,
    val isLossySbcOrUnknown: Boolean,
) {
    LDAC("LDAC", "~990/660/330 kbps", false),
    APTX_LOSSLESS("aptX Lossless", "~1200 kbps", false),
    APTX_ADAPTIVE("aptX Adaptive", "~279–420 kbps", false),
    APTX_HD("aptX HD", "~576 kbps", false),
    APTX("aptX", "~352 kbps", false),
    LHDC("LHDC", "~900 kbps", false),
    AAC("AAC", "~256 kbps", false),
    SBC("SBC", "~328 kbps", true),
    LC3("LC3 (LE Audio)", "~160–345 kbps", false),
    UNKNOWN("Unknown", "--", true),
    ;

    companion object {
        fun fromCodecName(raw: String?): HorusBluetoothCodec {
            val s = raw?.trim()?.lowercase().orEmpty()
            return when {
                s.contains("ldac") -> LDAC
                s.contains("lossless") -> APTX_LOSSLESS
                s.contains("adaptive") -> APTX_ADAPTIVE
                s.contains("aptx hd") || s.contains("aptx_hd") -> APTX_HD
                s.contains("aptx") -> APTX
                s.contains("lhdc") || s.contains("llac") -> LHDC
                s.contains("aac") -> AAC
                s.contains("lc3") -> LC3
                s.contains("sbc") -> SBC
                else -> UNKNOWN
            }
        }
    }
}

enum class BluetoothCodecStabilityMode(val labelEn: String, val preferredSampleRateHz: Int) {
    MAX_QUALITY("Max Quality", 96_000),
    BALANCED_STABLE("Balanced", 48_000),
    MAX_STABILITY("Max Stability", 44_100),
}

enum class CodecHardwareSupportStatus {
    SUPPORTED_ACTIVE,
    SUPPORTED_SELECTABLE,
    UNSUPPORTED_BY_HEADSET_HARDWARE,
    RESTRICTED_BY_ANDROID_PRIVILEGE,
    UNKNOWN,
}

sealed class CodecSwitchOutcome {
    data class Applied(val codec: HorusBluetoothCodec, val note: String) : CodecSwitchOutcome()
    data class PrivilegedPermissionRequired(val codec: HorusBluetoothCodec, val note: String) : CodecSwitchOutcome()
    data class HeadsetHardwareUnsupported(val codec: HorusBluetoothCodec, val note: String) : CodecSwitchOutcome()
    data class Unavailable(val note: String) : CodecSwitchOutcome()
}

/**
 * Extensible programmatic codec switching contract (zero Manifest permission expansion).
 * Future ADB/Shizuku privileged bridges can implement this interface cleanly.
 */
interface BluetoothCodecSwitchBridge {
    fun requestCodecSwitch(
        preferredCodec: HorusBluetoothCodec,
        stabilityMode: BluetoothCodecStabilityMode,
        hubState: BluetoothCodecHubState,
    ): CodecSwitchOutcome
}

class StandardNonRootCodecSwitchBridge : BluetoothCodecSwitchBridge {
    override fun requestCodecSwitch(
        preferredCodec: HorusBluetoothCodec,
        stabilityMode: BluetoothCodecStabilityMode,
        hubState: BluetoothCodecHubState,
    ): CodecSwitchOutcome {
        if (!hubState.bluetoothAudioConnected) {
            return CodecSwitchOutcome.Unavailable("No Bluetooth audio headset connected")
        }
        if (preferredCodec == HorusBluetoothCodec.UNKNOWN) {
            return CodecSwitchOutcome.Applied(hubState.activeCodec, "Auto Best follows OS negotiated codec")
        }
        val knownSupported = hubState.supportedHeadsetCodecs
        if (knownSupported.isNotEmpty() && preferredCodec !in knownSupported) {
            return CodecSwitchOutcome.HeadsetHardwareUnsupported(
                codec = preferredCodec,
                note = "Connected headset hardware does not advertise ${preferredCodec.displayLabel} (supported: ${knownSupported.joinToString { it.displayLabel }}).",
            )
        }
        if (hubState.activeCodec == preferredCodec) {
            return CodecSwitchOutcome.Applied(preferredCodec, "${preferredCodec.displayLabel} is already active")
        }
        return CodecSwitchOutcome.PrivilegedPermissionRequired(
            codec = preferredCodec,
            note = "Android requires BLUETOOTH_PRIVILEGED for programmatic A2DP codec switching. Use 'Open BT Codec Settings' to switch on-device.",
        )
    }
}

data class BluetoothCodecHubState(
    val bluetoothAudioConnected: Boolean = false,
    val deviceName: String = "No BT Headset",
    val activeCodec: HorusBluetoothCodec = HorusBluetoothCodec.UNKNOWN,
    val preferredCodec: HorusBluetoothCodec = HorusBluetoothCodec.UNKNOWN,
    val stabilityMode: BluetoothCodecStabilityMode = BluetoothCodecStabilityMode.BALANCED_STABLE,
    val supportedHeadsetCodecs: List<HorusBluetoothCodec> = emptyList(),
    val hardwareStatus: CodecHardwareSupportStatus = CodecHardwareSupportStatus.UNKNOWN,
    val sampleRateHz: Int? = null,
    val sbcHiResRescueActive: Boolean = false,
    val encoderSafeTruePeakDbtp: Float = -0.3f,
    val statusNote: String = "No Bluetooth audio route active",
)

object HorusBluetoothCodecHub {
    const val SBC_ENCODER_SAFE_CEILING_DBTP: Float = -0.5f
    const val STANDARD_CEILING_DBTP: Float = -0.3f

    /**
     * Builds truthful [BluetoothCodecHubState] from an inspected [ActiveBluetoothCodecSnapshot]
     * without ever fabricating LDAC/aptX support on SBC-only hardware.
     */
    fun evaluateSnapshot(
        snapshot: ActiveBluetoothCodecSnapshot?,
        bluetoothConnected: Boolean,
        preferredCodec: HorusBluetoothCodec = HorusBluetoothCodec.UNKNOWN,
        stabilityMode: BluetoothCodecStabilityMode = BluetoothCodecStabilityMode.BALANCED_STABLE,
    ): BluetoothCodecHubState {
        if (!bluetoothConnected || snapshot == null) {
            return BluetoothCodecHubState(
                bluetoothAudioConnected = false,
                preferredCodec = preferredCodec,
                stabilityMode = stabilityMode,
                sbcHiResRescueActive = false,
                encoderSafeTruePeakDbtp = STANDARD_CEILING_DBTP,
                statusNote = "Bluetooth A2DP/LE Audio not active",
            )
        }

        val active = HorusBluetoothCodec.fromCodecName(snapshot.activeCodecName)
        val supported = snapshot.supportedCodecs
            .map { HorusBluetoothCodec.fromCodecName(it) }
            .filter { it != HorusBluetoothCodec.UNKNOWN }
            .distinct()

        val isSbcOnlyHardware = supported.isNotEmpty() && supported.all { it == HorusBluetoothCodec.SBC }
        val sbcRescue = active.isLossySbcOrUnknown || isSbcOnlyHardware
        val ceiling = if (sbcRescue) SBC_ENCODER_SAFE_CEILING_DBTP else STANDARD_CEILING_DBTP

        val hwStatus = when {
            preferredCodec == HorusBluetoothCodec.UNKNOWN -> {
                if (active != HorusBluetoothCodec.UNKNOWN) CodecHardwareSupportStatus.SUPPORTED_ACTIVE
                else CodecHardwareSupportStatus.UNKNOWN
            }
            preferredCodec == active -> CodecHardwareSupportStatus.SUPPORTED_ACTIVE
            supported.isNotEmpty() && preferredCodec !in supported -> CodecHardwareSupportStatus.UNSUPPORTED_BY_HEADSET_HARDWARE
            supported.isNotEmpty() && preferredCodec in supported -> CodecHardwareSupportStatus.RESTRICTED_BY_ANDROID_PRIVILEGE
            else -> CodecHardwareSupportStatus.RESTRICTED_BY_ANDROID_PRIVILEGE
        }

        val note = when {
            isSbcOnlyHardware && preferredCodec != HorusBluetoothCodec.UNKNOWN && preferredCodec != HorusBluetoothCodec.SBC ->
                "Headset is SBC-only hardware (cannot physically decode ${preferredCodec.displayLabel}). SBC Hi-Res Rescue (-0.5 dBTP + Air Exciter) active."
            sbcRescue ->
                "Active: ${active.displayLabel} (${active.typicalBitrateKbps}) • SBC Hi-Res Rescue (-0.5 dBTP encoder-safe) active."
            else ->
                "Active: ${active.displayLabel} (${active.typicalBitrateKbps}) • ${stabilityMode.labelEn}."
        }

        return BluetoothCodecHubState(
            bluetoothAudioConnected = true,
            deviceName = snapshot.activeAudioRouteName ?: "Bluetooth Audio",
            activeCodec = active,
            preferredCodec = preferredCodec,
            stabilityMode = stabilityMode,
            supportedHeadsetCodecs = supported,
            hardwareStatus = hwStatus,
            sampleRateHz = snapshot.sampleRateHz,
            sbcHiResRescueActive = sbcRescue,
            encoderSafeTruePeakDbtp = ceiling,
            statusNote = note,
        )
    }

    /**
     * Public-API-safe output device check for connected Bluetooth A2DP / BLE Audio outputs.
     */
    fun isBluetoothAudioRouteActive(context: Context): Boolean = runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
            dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
        }
    }.getOrDefault(false)

    /**
     * 1-Tap Deep-Link directly to Android Bluetooth Settings for OS-level codec switching.
     */
    fun openBluetoothCodecSettings(context: Context): Boolean = runCatching {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
