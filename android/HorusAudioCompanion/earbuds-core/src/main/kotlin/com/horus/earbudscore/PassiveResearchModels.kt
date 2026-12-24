package com.horus.earbudscore

import java.security.MessageDigest
import java.util.UUID

enum class AddressType { PUBLIC, RANDOM, UNKNOWN }
enum class StandardGattReadStatus { PRESENT, UNSUPPORTED, READ_FAILED }

data class PassiveBleAdvertisementRecord(
    val timestampEpochMs: Long,
    val transportIdentifier: String,
    val rssiDbm: Int,
    val addressType: AddressType = AddressType.UNKNOWN,
    val manufacturerData: Map<Int, ByteArray> = emptyMap(),
    val advertisedServiceUuids: List<String> = emptyList(),
    val localName: String? = null,
) {
    init { require(rssiDbm in -127..20) }
    val redactedIdentifier: String get() = transportIdentifier
}

data class GattCharacteristicObservation(
    val serviceUuid: String,
    val characteristicUuid: String,
    val properties: Int,
    val descriptorUuids: List<String> = emptyList(),
    val standardReadValueHex: String? = null,
)

data class DiscoveredGattProfile(
    val serviceUuids: List<String>,
    val characteristics: List<GattCharacteristicObservation>,
    val pnpId: GattPnpId? = null,
    val pnpStatus: StandardGattReadStatus = StandardGattReadStatus.UNSUPPORTED,
    val battery: BatteryReading? = null,
    val batteryStatus: StandardGattReadStatus = StandardGattReadStatus.UNSUPPORTED,
)

data class ClassicBluetoothSnapshot(
    val bondedOrConnectedName: String?,
    val majorClass: Int?,
    val minorClass: Int?,
    val cachedSdpUuids: List<String> = emptyList(),
    val a2dpObserved: Boolean = false,
    val hfpObserved: Boolean = false,
    val codecObservation: String? = null,
)

data class PassiveResearchCaptureBundle(
    val capturedAtEpochMs: Long,
    val advertisements: List<PassiveBleAdvertisementRecord> = emptyList(),
    val gattProfiles: List<DiscoveredGattProfile> = emptyList(),
    val classicSnapshots: List<ClassicBluetoothSnapshot> = emptyList(),
) {
    fun toDeterministicJson(): String = PassiveResearchReportSerializer.json(this)
    fun toMarkdown(): String = PassiveResearchReportSerializer.markdown(this)
}

object PassiveResearchReportSerializer {
    fun json(bundle: PassiveResearchCaptureBundle): String = buildString {
        append("{\"capturedAtEpochMs\":").append(bundle.capturedAtEpochMs)
        append(",\"advertisements\":[")
        bundle.advertisements.sortedWith(compareBy<PassiveBleAdvertisementRecord> { it.timestampEpochMs }.thenBy { it.transportIdentifier }).forEachIndexed { i, a ->
            if (i > 0) append(',')
            append("{\"timestampEpochMs\":").append(a.timestampEpochMs)
            append(",\"transportIdentifier\":\"").append(escape(a.transportIdentifier)).append("\"")
            append(",\"rssiDbm\":").append(a.rssiDbm)
            append(",\"addressType\":\"").append(a.addressType).append("\"")
            append(",\"manufacturerData\":{")
            a.manufacturerData.toSortedMap().entries.forEachIndexed { j, e ->
                if (j > 0) append(',')
                append('"').append(e.key).append("\":\"").append(e.value.toHex()).append('"')
            }
            append("},\"advertisedServiceUuids\":[")
            a.advertisedServiceUuids.map(String::lowercase).sorted().forEachIndexed { j, u -> if (j > 0) append(','); append('"').append(escape(u)).append('"') }
            append("],\"localName\":").append(a.localName?.let { "\"${escape(it)}\"" } ?: "null").append('}')
        }
        append("],\"gattProfiles\":[],\"classicSnapshots\":[]}")
    }

    fun markdown(bundle: PassiveResearchCaptureBundle): String = buildString {
        appendLine("# Passive Bluetooth Research Capture")
        appendLine("Captured: ${bundle.capturedAtEpochMs}")
        appendLine("| Time | Identifier | RSSI | Services | Name |")
        appendLine("|---:|---|---:|---|---|")
        bundle.advertisements.sortedBy { it.timestampEpochMs }.forEach { a ->
            appendLine("| ${a.timestampEpochMs} | ${escape(a.transportIdentifier)} | ${a.rssiDbm} | ${a.advertisedServiceUuids.sorted().joinToString(", ")} | ${escape(a.localName ?: "")} |")
        }
        appendLine("\nPairing keys, link keys, LTKs, and authentication secrets are never exported.")
    }

    private fun escape(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\n")
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}

object PassiveResearchPrivacy {
    fun hashTransportIdentifier(address: String, salt: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$salt:$address".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }
}
