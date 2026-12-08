package com.horus.audiocompanion.bluetooth

import java.security.MessageDigest
import java.util.UUID
import kotlin.math.ln

enum class EpistemicTag {
    OBSERVED_FACT,
    AI_HYPOTHESIS,
}

enum class HealthSeverity {
    HEALTHY,
    ADVISORY,
    WARNING,
    CRITICAL,
}

sealed interface BatteryReading {
    data class Percentage(val percent: Int, val charging: Boolean = false) : BatteryReading
    data object Unavailable : BatteryReading // Missing characteristic or 0x7F unavailable sentinel
}

data class SafetyGatePolicy(
    val allowGattWrites: Boolean = false,
    val allowFirmwareFlashing: Boolean = false,
)

/**
 * Strictly read-only BLE GATT port (no writeCharacteristic / writeDescriptor methods exposed).
 */
interface ReadOnlyBlePort {
    suspend fun readCharacteristic(serviceUuid: UUID, characteristicUuid: UUID): Result<ByteArray>
}

data class ObservableTouchEvent(
    val timestampMs: Long,
    val source: String, // e.g., "AVRCP_PLAY_PAUSE", "HID_CONSUMER", "GATT_NOTIFY_READONLY"
    val isPressed: Boolean,
)

data class BinaryTriageMetadata(
    val sizeBytes: Int,
    val sha256Hex: String,
    val shannonEntropyBitsPerByte: Double,
    val headerMagicHex: String,
    val likelyEncryptedOrCompressed: Boolean,
)

data class DiagnosticSignal(
    val code: String,
    val tag: EpistemicTag,
    val severity: HealthSeverity,
    val summary: String,
    val evidence: Map<String, String>,
)

data class DeviceHealthReport(
    val firmwareRevision: String?,
    val manufacturerName: String?,
    val battery: BatteryReading,
    val binaryTriage: BinaryTriageMetadata?,
    val overallSeverity: HealthSeverity,
    val signals: List<DiagnosticSignal>,
)

/**
 * Clean-room read-only BLE & offline firmware triage analyzer guarded by [SafetyGatePolicy].
 * Never writes undocumented GATT characteristics and never performs live firmware flashing.
 */
class FirmwareAnalyzer(
    private val blePort: ReadOnlyBlePort,
    private val safetyGate: SafetyGatePolicy = SafetyGatePolicy(),
) {
    companion object {
        val SERVICE_DEVICE_INFO: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
        val CHAR_MANUFACTURER: UUID = UUID.fromString("00002a29-0000-1000-8000-00805f9b34fb")
        val CHAR_FIRMWARE_REV: UUID = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb")

        val SERVICE_BATTERY: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val CHAR_BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")

        private const val BATTERY_UNAVAILABLE_SENTINEL = 0x7F
        private const val STUCK_HOLD_THRESHOLD_MS = 1_500L
        private const val CHATTER_MIN_INTERVAL_MS = 25L
        private const val CHATTER_BURST_COUNT = 6
    }

    init {
        require(!safetyGate.allowGattWrites && !safetyGate.allowFirmwareFlashing) {
            "FirmwareAnalyzer is strictly read-only; GATT writes and live flashing are forbidden."
        }
    }

    suspend fun inspectDeviceAndBinary(
        recentTouchEvents: List<ObservableTouchEvent>,
        offlineFirmwareBytes: ByteArray? = null,
    ): DeviceHealthReport {
        val signals = mutableListOf<DiagnosticSignal>()

        val manufacturer = blePort
            .readCharacteristic(SERVICE_DEVICE_INFO, CHAR_MANUFACTURER)
            .getOrNull()
            ?.decodeToString()
            ?.trim('\u0000', ' ')

        val firmwareRev = blePort
            .readCharacteristic(SERVICE_DEVICE_INFO, CHAR_FIRMWARE_REV)
            .getOrNull()
            ?.decodeToString()
            ?.trim('\u0000', ' ')

        val rawBatteryByte = blePort
            .readCharacteristic(SERVICE_BATTERY, CHAR_BATTERY_LEVEL)
            .getOrNull()
            ?.firstOrNull()
            ?.toInt()
            ?.and(0xFF)

        val battery = decodeBatteryByte(rawBatteryByte)
        when (battery) {
            is BatteryReading.Unavailable -> signals += DiagnosticSignal(
                code = "BATTERY_UNAVAILABLE",
                tag = EpistemicTag.OBSERVED_FACT,
                severity = HealthSeverity.ADVISORY,
                summary = "Battery level is unavailable (missing characteristic or 0x7F sentinel).",
                evidence = mapOf("raw_byte" to (rawBatteryByte?.let { "0x%02X".format(it) } ?: "NONE")),
            )

            is BatteryReading.Percentage -> if (battery.percent <= 15) {
                signals += DiagnosticSignal(
                    code = "LOW_BATTERY",
                    tag = EpistemicTag.OBSERVED_FACT,
                    severity = if (battery.percent <= 5) HealthSeverity.CRITICAL else HealthSeverity.WARNING,
                    summary = "Headset battery is low (${battery.percent}%), which can cause brownout disconnects or touch instability.",
                    evidence = mapOf(
                        "battery_percent" to battery.percent.toString(),
                        "charging" to battery.charging.toString(),
                    ),
                )
            }
        }

        signals += analyzeObservableTouchAnomalies(recentTouchEvents)

        val binaryTriage = offlineFirmwareBytes?.let { bytes ->
            val meta = triageFirmwareImage(bytes)
            if (meta.likelyEncryptedOrCompressed) {
                signals += DiagnosticSignal(
                    code = "FW_HIGH_ENTROPY",
                    tag = EpistemicTag.OBSERVED_FACT,
                    severity = HealthSeverity.ADVISORY,
                    summary = "Offline firmware image exhibits high Shannon entropy (%.2f bits/byte); likely encrypted or compressed."
                        .format(meta.shannonEntropyBitsPerByte),
                    evidence = mapOf(
                        "sha256" to meta.sha256Hex,
                        "size_bytes" to meta.sizeBytes.toString(),
                        "magic" to meta.headerMagicHex,
                    ),
                )
            }
            meta
        }

        val overall = signals.maxOfOrNull { it.severity } ?: HealthSeverity.HEALTHY
        return DeviceHealthReport(
            firmwareRevision = firmwareRev,
            manufacturerName = manufacturer,
            battery = battery,
            binaryTriage = binaryTriage,
            overallSeverity = overall,
            signals = signals,
        )
    }

    internal fun decodeBatteryByte(rawByte: Int?): BatteryReading {
        if (rawByte == null) return BatteryReading.Unavailable
        val charging = (rawByte and 0x80) != 0
        val level = rawByte and 0x7F
        return if (level == BATTERY_UNAVAILABLE_SENTINEL || level > 100) {
            BatteryReading.Unavailable
        } else {
            BatteryReading.Percentage(percent = level, charging = charging)
        }
    }

    internal fun analyzeObservableTouchAnomalies(events: List<ObservableTouchEvent>): List<DiagnosticSignal> {
        if (events.isEmpty()) return emptyList()
        val sorted = events.sortedBy { it.timestampMs }
        val findings = mutableListOf<DiagnosticSignal>()

        var activePressStart: Long? = null
        var maxHoldMs = 0L
        for (ev in sorted) {
            if (ev.isPressed && activePressStart == null) {
                activePressStart = ev.timestampMs
            } else if (!ev.isPressed && activePressStart != null) {
                maxHoldMs = maxOf(maxHoldMs, ev.timestampMs - activePressStart)
                activePressStart = null
            }
        }
        if (maxHoldMs >= STUCK_HOLD_THRESHOLD_MS) {
            findings += DiagnosticSignal(
                code = "OBSERVED_PROLONGED_TOUCH_HOLD",
                tag = EpistemicTag.OBSERVED_FACT,
                severity = HealthSeverity.WARNING,
                summary = "Observed continuous button/touch assertion lasting $maxHoldMs ms.",
                evidence = mapOf("max_hold_ms" to maxHoldMs.toString()),
            )
        }

        var fastTransitions = 0
        for (i in 1 until sorted.size) {
            val delta = sorted[i].timestampMs - sorted[i - 1].timestampMs
            if (delta in 0 until CHATTER_MIN_INTERVAL_MS) {
                fastTransitions++
            }
        }
        if (fastTransitions >= CHATTER_BURST_COUNT) {
            findings += DiagnosticSignal(
                code = "OBSERVED_TOUCH_CHATTER_BURST",
                tag = EpistemicTag.OBSERVED_FACT,
                severity = HealthSeverity.WARNING,
                summary = "Observed $fastTransitions rapid AVRCP/HID transitions (< $CHATTER_MIN_INTERVAL_MS ms apart).",
                evidence = mapOf("fast_transitions" to fastTransitions.toString()),
            )
        }

        return findings
    }

    internal fun triageFirmwareImage(bytes: ByteArray): BinaryTriageMetadata {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sha256 = digest.joinToString("") { "%02x".format(it) }
        val magic = bytes.take(8).joinToString(" ") { "%02X".format(it) }
        val entropy = computeShannonEntropy(bytes)

        return BinaryTriageMetadata(
            sizeBytes = bytes.size,
            sha256Hex = sha256,
            shannonEntropyBitsPerByte = entropy,
            headerMagicHex = magic,
            likelyEncryptedOrCompressed = entropy >= 7.5,
        )
    }

    private fun computeShannonEntropy(data: ByteArray): Double {
        if (data.isEmpty()) return 0.0
        val counts = IntArray(256)
        for (b in data) counts[b.toInt() and 0xFF]++
        val total = data.size.toDouble()
        var entropy = 0.0
        for (c in counts) {
            if (c > 0) {
                val p = c / total
                entropy -= p * (ln(p) / ln(2.0))
            }
        }
        return entropy
    }
}
