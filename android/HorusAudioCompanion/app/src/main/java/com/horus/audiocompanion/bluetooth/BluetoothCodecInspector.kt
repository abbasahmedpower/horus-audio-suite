package com.horus.audiocompanion.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat

enum class BluetoothAudioTransport(val label: String) {
    A2DP("Classic A2DP"),
    LE_AUDIO("BLE Audio (LC3)"),
    SCO_HFP("HFP Voice"),
    UNKNOWN("Unknown"),
}

data class ActiveBluetoothCodecSnapshot(
    val activeCodecName: String?,
    val sampleRateHz: Int?,
    val bitsPerSample: Int?,
    val channelMode: String?,
    val selectableCodecs: List<String>,
    val source: TelemetrySource,
    val activeAudioRouteName: String?,
    val limitationNote: String?,
    val transport: BluetoothAudioTransport = BluetoothAudioTransport.UNKNOWN,
    val negotiatedCodecName: String? = activeCodecName,
    val requestedPreference: BluetoothCodecPreference = BluetoothCodecPreference.SYSTEM_DEFAULT,
    val supportedCodecs: List<String> = selectableCodecs,
)

enum class CodecPreferenceOutcome {
    MATCHES_ACTIVE,
    SELECTABLE_BY_OS_SETTINGS,
    UNSUPPORTED_BY_HEADSET_OR_OS,
    SYSTEM_DEFAULT,
    UNKNOWN_ACTIVE_CODEC,
}

data class CodecPreferenceAssessment(
    val outcome: CodecPreferenceOutcome,
    val explanation: String,
)

object BluetoothCodecFormatter {
    // Standard Android AOSP BluetoothCodecConfig bitmask constants (API 28–36 compatible)
    private const val SAMPLE_RATE_44100 = 0x1 shl 0
    private const val SAMPLE_RATE_48000 = 0x1 shl 1
    private const val SAMPLE_RATE_88200 = 0x1 shl 2
    private const val SAMPLE_RATE_96000 = 0x1 shl 3
    private const val SAMPLE_RATE_176400 = 0x1 shl 4
    private const val SAMPLE_RATE_192000 = 0x1 shl 5

    private const val BITS_PER_SAMPLE_16 = 0x1 shl 0
    private const val BITS_PER_SAMPLE_24 = 0x1 shl 1
    private const val BITS_PER_SAMPLE_32 = 0x1 shl 2

    private const val CHANNEL_MODE_MONO = 0x1 shl 0
    private const val CHANNEL_MODE_STEREO = 0x1 shl 1

    fun codecTypeName(codecType: Int): String = when (codecType) {
        0 -> "SBC"
        1 -> "AAC"
        2 -> "aptX"
        3 -> "aptX HD"
        4 -> "LDAC"
        5 -> "LC3"
        6 -> "Opus"
        else -> "Unknown ($codecType)"
    }

    fun sampleRateHz(mask: Int): Int? = when (mask) {
        SAMPLE_RATE_44100 -> 44_100
        SAMPLE_RATE_48000 -> 48_000
        SAMPLE_RATE_88200 -> 88_200
        SAMPLE_RATE_96000 -> 96_000
        SAMPLE_RATE_176400 -> 176_400
        SAMPLE_RATE_192000 -> 192_000
        else -> null
    }

    fun bitsPerSample(mask: Int): Int? = when (mask) {
        BITS_PER_SAMPLE_16 -> 16
        BITS_PER_SAMPLE_24 -> 24
        BITS_PER_SAMPLE_32 -> 32
        else -> null
    }

    fun channelModeName(mask: Int): String? = when (mask) {
        CHANNEL_MODE_MONO -> "Mono"
        CHANNEL_MODE_STEREO -> "Stereo"
        else -> null
    }

    /**
     * Truthful codec preference evaluator:
     * Never claims HORUS can force LDAC/aptX/LC3 when Android OS or the headset does not expose it.
     */
    fun assessPreference(
        preferred: BluetoothCodecPreference,
        activeCodecName: String?,
        selectableCodecs: List<String>,
    ): CodecPreferenceAssessment {
        if (preferred == BluetoothCodecPreference.SYSTEM_DEFAULT) {
            return CodecPreferenceAssessment(
                outcome = CodecPreferenceOutcome.SYSTEM_DEFAULT,
                explanation = "Using Android OS negotiated codec (${activeCodecName ?: "unknown"}).",
            )
        }
        if (activeCodecName.isNullOrBlank()) {
            return CodecPreferenceAssessment(
                outcome = CodecPreferenceOutcome.UNKNOWN_ACTIVE_CODEC,
                explanation = "Active A2DP codec not exposed by Android OS yet; preference '${preferred.displayName}' saved as advisory only.",
            )
        }
        if (activeCodecName.equals(preferred.displayName, ignoreCase = true)) {
            return CodecPreferenceAssessment(
                outcome = CodecPreferenceOutcome.MATCHES_ACTIVE,
                explanation = "Android OS negotiated ${preferred.displayName} (matches preference).",
            )
        }
        val isSelectable = selectableCodecs.any { it.equals(preferred.displayName, ignoreCase = true) }
        return if (isSelectable) {
            CodecPreferenceAssessment(
                outcome = CodecPreferenceOutcome.SELECTABLE_BY_OS_SETTINGS,
                explanation = "Active codec is $activeCodecName. '${preferred.displayName}' is reported selectable by OS; switch it in Android Bluetooth / Developer Options (non-privileged apps cannot force A2DP codecs).",
            )
        } else {
            CodecPreferenceAssessment(
                outcome = CodecPreferenceOutcome.UNSUPPORTED_BY_HEADSET_OR_OS,
                explanation = "Active codec is $activeCodecName. '${preferred.displayName}' is not supported by this headset/OS; HORUS cannot force unsupported codecs.",
            )
        }
    }
}

/**
 * Read-only Android Bluetooth A2DP Codec Inspector (API 28–36 safe).
 * Reads the active negotiated codec via Android BluetoothA2dp / AudioManager APIs without ever
 * attempting unsupported hidden codec forcing.
 */
class BluetoothCodecInspector(private val context: Context) {
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    fun hasConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun inspectAsync(onResult: (ActiveBluetoothCodecSnapshot) -> Unit) {
        val routeName = detectActiveBluetoothRouteName()
        val adapter: BluetoothAdapter? = btManager?.adapter
        if (!hasConnectPermission()) {
            onResult(
                ActiveBluetoothCodecSnapshot(
                    activeCodecName = null,
                    sampleRateHz = null,
                    bitsPerSample = null,
                    channelMode = null,
                    selectableCodecs = emptyList(),
                    source = TelemetrySource.UNKNOWN,
                    activeAudioRouteName = routeName,
                    limitationNote = "BLUETOOTH_CONNECT permission required to read active A2DP codec.",
                ),
            )
            return
        }
        if (adapter == null || !adapter.isEnabled) {
            onResult(
                ActiveBluetoothCodecSnapshot(
                    activeCodecName = null,
                    sampleRateHz = null,
                    bitsPerSample = null,
                    channelMode = null,
                    selectableCodecs = emptyList(),
                    source = TelemetrySource.UNKNOWN,
                    activeAudioRouteName = routeName,
                    limitationNote = "Bluetooth adapter disabled or unavailable.",
                ),
            )
            return
        }

        val accepted = runCatching {
            adapter.getProfileProxy(
                context,
                object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                        val snapshot = runCatching {
                            extractFromA2dpProxy(proxy as BluetoothA2dp, routeName)
                        }.getOrElse { exc ->
                            ActiveBluetoothCodecSnapshot(
                                activeCodecName = null,
                                sampleRateHz = null,
                                bitsPerSample = null,
                                channelMode = null,
                                selectableCodecs = emptyList(),
                                source = TelemetrySource.UNKNOWN,
                                activeAudioRouteName = routeName,
                                limitationNote = "Android OS restricted A2DP codec status API (${exc.javaClass.simpleName}).",
                            )
                        }
                        runCatching { adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy) }
                        onResult(snapshot)
                    }

                    override fun onServiceDisconnected(profile: Int) = Unit
                },
                BluetoothProfile.A2DP,
            )
        }.getOrDefault(false)

        if (!accepted) {
            onResult(
                ActiveBluetoothCodecSnapshot(
                    activeCodecName = null,
                    sampleRateHz = null,
                    bitsPerSample = null,
                    channelMode = null,
                    selectableCodecs = emptyList(),
                    source = TelemetrySource.UNKNOWN,
                    activeAudioRouteName = routeName,
                    limitationNote = "A2DP profile proxy unavailable on this device.",
                ),
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun extractFromA2dpProxy(a2dp: BluetoothA2dp, routeName: String?): ActiveBluetoothCodecSnapshot {
        val connected = a2dp.connectedDevices
        val activeDevice: BluetoothDevice? = runCatching {
            val m = BluetoothA2dp::class.java.getMethod("getActiveDevice")
            m.invoke(a2dp) as? BluetoothDevice
        }.getOrNull() ?: connected.firstOrNull()

        if (activeDevice == null) {
            return ActiveBluetoothCodecSnapshot(
                activeCodecName = null,
                sampleRateHz = null,
                bitsPerSample = null,
                channelMode = null,
                selectableCodecs = emptyList(),
                source = TelemetrySource.UNKNOWN,
                activeAudioRouteName = routeName,
                limitationNote = "No active A2DP headset connected.",
            )
        }

        val codecStatus = runCatching {
            val m = BluetoothA2dp::class.java.getMethod("getCodecStatus", BluetoothDevice::class.java)
            m.invoke(a2dp, activeDevice)
        }.getOrNull()

        if (codecStatus == null) {
            return ActiveBluetoothCodecSnapshot(
                activeCodecName = null,
                sampleRateHz = null,
                bitsPerSample = null,
                channelMode = null,
                selectableCodecs = emptyList(),
                source = TelemetrySource.UNKNOWN,
                activeAudioRouteName = routeName ?: activeDevice.name,
                limitationNote = "Android OS did not expose BluetoothCodecStatus to non-system apps on this ROM.",
            )
        }

        val activeCfg: Any? = runCatching {
            codecStatus.javaClass.getMethod("getCodecConfig").invoke(codecStatus)
        }.getOrNull()

        val selectableRaw: List<Any> = runCatching {
            val raw = codecStatus.javaClass.getMethod("getCodecsSelectableCapabilities").invoke(codecStatus)
            when (raw) {
                is List<*> -> raw.filterNotNull()
                is Array<*> -> raw.filterNotNull()
                else -> emptyList()
            }
        }.getOrDefault(emptyList())

        val activeType = activeCfg?.let { readIntMethod(it, "getCodecType") }
        val selectableNames = selectableRaw
            .mapNotNull { readIntMethod(it, "getCodecType")?.let(BluetoothCodecFormatter::codecTypeName) }
            .distinct()

        val activeCodec = activeType?.let(BluetoothCodecFormatter::codecTypeName)
        return ActiveBluetoothCodecSnapshot(
            activeCodecName = activeCodec,
            sampleRateHz = activeCfg?.let { readIntMethod(it, "getSampleRate")?.let(BluetoothCodecFormatter::sampleRateHz) },
            bitsPerSample = activeCfg?.let { readIntMethod(it, "getBitsPerSample")?.let(BluetoothCodecFormatter::bitsPerSample) },
            channelMode = activeCfg?.let { readIntMethod(it, "getChannelMode")?.let(BluetoothCodecFormatter::channelModeName) },
            selectableCodecs = selectableNames,
            source = if (activeType != null) TelemetrySource.AUDIO_MANAGER_HEADSET else TelemetrySource.UNKNOWN,
            activeAudioRouteName = routeName ?: activeDevice.name,
            limitationNote = if (activeType == null) "Codec config unavailable from OS." else null,
            transport = detectActiveBluetoothTransport(),
            negotiatedCodecName = activeCodec,
            supportedCodecs = selectableNames,
        )
    }

    private fun detectActiveBluetoothTransport(): BluetoothAudioTransport {
        val outputs = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: return BluetoothAudioTransport.UNKNOWN
        for (out in outputs) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                (out.type == AudioDeviceInfo.TYPE_BLE_HEADSET || out.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
            ) {
                return BluetoothAudioTransport.LE_AUDIO
            }
            if (out.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) return BluetoothAudioTransport.A2DP
            if (out.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return BluetoothAudioTransport.SCO_HFP
        }
        return BluetoothAudioTransport.UNKNOWN
    }

    private fun readIntMethod(target: Any, methodName: String): Int? = runCatching {
        target.javaClass.getMethod(methodName).invoke(target) as? Int
    }.getOrNull()

    private fun detectActiveBluetoothRouteName(): String? {
        val outputs = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: return null
        val btOut = outputs.firstOrNull {
            val isBleHeadset = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                isBleHeadset ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }
        return btOut?.productName?.toString()?.takeIf { it.isNotBlank() }
    }
}
