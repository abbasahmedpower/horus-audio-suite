package com.horus.audiocompanion.capability

import android.content.Context
import com.horus.audiocompanion.bluetooth.TelemetrySource
import com.horus.audiocompanion.media.iptv.HorusMiniJson

enum class DeviceCapabilityStatus {
    OFFICIAL_SUPPORTED,
    VERIFIED_SUPPORTED,
    OBSERVED_ONLY,
    PARTIALLY_SUPPORTED,
    VERIFIED_UNSUPPORTED,
    UNKNOWN,
    NOT_TESTED,
}

/**
 * Explicit read/write capability access model per device pack JSON:
 * - READABLE: verified read-only source exists
 * - WRITABLE: documented write exists (still requires SafetyGate dry-run + explicit confirmation)
 * - UNSUPPORTED: verified absent or prohibited (e.g., OTA flashing)
 * - UNKNOWN: no verified evidence yet
 */
enum class CapabilityAccessMode {
    READABLE,
    WRITABLE,
    UNSUPPORTED,
    UNKNOWN,
}

data class DeviceCapabilityRecord(
    val capabilityId: String,
    val deviceModel: String,
    val firmwareVersion: String?,
    val evidenceSource: String,
    val verificationMethod: String,
    val status: DeviceCapabilityStatus,
    val lastVerifiedTimestamp: String?,
    val accessMode: CapabilityAccessMode = CapabilityAccessMode.UNKNOWN,
    val telemetrySource: TelemetrySource = TelemetrySource.UNKNOWN,
    val evidenceFile: String? = null,
)

data class DevicePackCapabilities(
    val packId: String,
    val modelId: String,
    val displayName: String,
    val capabilities: List<DeviceCapabilityRecord>,
)

object DeviceCapabilityPackParser {
    fun parse(rawJson: String): List<DevicePackCapabilities> {
        val root = HorusMiniJson.parse(rawJson) as? Map<*, *> ?: return emptyList()
        val packs = root["packs"] as? List<*> ?: return emptyList()
        return packs.mapNotNull { rawPack ->
            val obj = rawPack as? Map<*, *> ?: return@mapNotNull null
            val packId = obj["pack_id"]?.toString()?.trim().orEmpty()
            val modelId = obj["model_id"]?.toString()?.trim().orEmpty()
            val displayName = obj["display_name"]?.toString()?.trim().orEmpty()
            if (packId.isEmpty() || modelId.isEmpty()) return@mapNotNull null
            val rawCaps = obj["capabilities"] as? List<*> ?: emptyList<Any?>()
            val caps = rawCaps.mapNotNull { item ->
                val c = item as? Map<*, *> ?: return@mapNotNull null
                val id = c["id"]?.toString()?.trim().orEmpty()
                if (id.isEmpty()) return@mapNotNull null
                val access = c["access_mode"]?.toString()?.trim()
                    ?.let { runCatching { CapabilityAccessMode.valueOf(it) }.getOrNull() }
                    ?: CapabilityAccessMode.UNKNOWN
                val source = c["telemetry_source"]?.toString()?.trim()
                    ?.let { runCatching { TelemetrySource.valueOf(it) }.getOrNull() }
                    ?: TelemetrySource.UNKNOWN
                val status = when (access) {
                    CapabilityAccessMode.READABLE -> DeviceCapabilityStatus.VERIFIED_SUPPORTED
                    CapabilityAccessMode.WRITABLE -> DeviceCapabilityStatus.PARTIALLY_SUPPORTED
                    CapabilityAccessMode.UNSUPPORTED -> DeviceCapabilityStatus.VERIFIED_UNSUPPORTED
                    CapabilityAccessMode.UNKNOWN -> DeviceCapabilityStatus.UNKNOWN
                }
                DeviceCapabilityRecord(
                    capabilityId = id,
                    deviceModel = displayName.ifEmpty { modelId },
                    firmwareVersion = null,
                    evidenceSource = c["notes"]?.toString()?.trim().orEmpty().ifEmpty { "Device pack registry" },
                    verificationMethod = source.shortCode,
                    status = status,
                    lastVerifiedTimestamp = null,
                    accessMode = access,
                    telemetrySource = source,
                    evidenceFile = c["evidence_file"]?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
            DevicePackCapabilities(packId, modelId, displayName.ifEmpty { modelId }, caps)
        }
    }

    /**
     * R11-WP01 Single-Source Consolidation:
     * Default runtime loads project directly from the canonical catalog
     * (`device_catalog/universal_models_v1.json`) via [CanonicalCatalogBridge],
     * eliminating drift while keeping direct [parse] intact for legacy tests.
     */
    fun loadFromAssets(context: Context, assetName: String = "device_capabilities_registry.json"): List<DevicePackCapabilities> {
        if (assetName == "device_capabilities_registry.json") {
            val canonical = com.horus.audiocompanion.bluetooth.CanonicalCatalogBridge.loadCanonicalFromAssets(context)
            return com.horus.audiocompanion.bluetooth.CanonicalCatalogBridge.toLegacyCapabilityPacks(canonical)
        }
        // Legacy mirrors are intentionally isolated to explicit migration/tests.
        return runCatching {
            val raw = context.assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
            parse(raw)
        }.getOrDefault(emptyList())
    }

    fun capabilitiesForModel(packs: List<DevicePackCapabilities>, modelId: String?): List<DeviceCapabilityRecord> {
        if (!modelId.isNullOrBlank()) {
            val hit = packs.firstOrNull { it.modelId.equals(modelId, ignoreCase = true) }
            if (hit != null) return hit.capabilities
        }
        return listOf(
            DeviceCapabilityRecord(
                capabilityId = "battery_telemetry",
                deviceModel = modelId ?: "Unknown Device",
                firmwareVersion = null,
                evidenceSource = "Not yet verified for this device model",
                verificationMethod = TelemetrySource.UNKNOWN.shortCode,
                status = DeviceCapabilityStatus.UNKNOWN,
                lastVerifiedTimestamp = null,
                accessMode = CapabilityAccessMode.UNKNOWN,
                telemetrySource = TelemetrySource.UNKNOWN,
                evidenceFile = null,
            ),
            DeviceCapabilityRecord(
                capabilityId = "charge_cycle_count",
                deviceModel = modelId ?: "Unknown Device",
                firmwareVersion = null,
                evidenceSource = "Not exposed by this device",
                verificationMethod = TelemetrySource.UNKNOWN.shortCode,
                status = DeviceCapabilityStatus.UNKNOWN,
                lastVerifiedTimestamp = null,
                accessMode = CapabilityAccessMode.UNKNOWN,
                telemetrySource = TelemetrySource.UNKNOWN,
                evidenceFile = null,
            ),
            DeviceCapabilityRecord(
                capabilityId = "vendor_ota_update",
                deviceModel = modelId ?: "Unknown Device",
                firmwareVersion = null,
                evidenceSource = "Firmware flashing is disabled by HORUS SafetyGate",
                verificationMethod = TelemetrySource.UNKNOWN.shortCode,
                status = DeviceCapabilityStatus.VERIFIED_UNSUPPORTED,
                lastVerifiedTimestamp = null,
                accessMode = CapabilityAccessMode.UNSUPPORTED,
                telemetrySource = TelemetrySource.UNKNOWN,
                evidenceFile = "docs/FIRMWARE_COMPATIBILITY.md",
            ),
        )
    }
}

object DefaultRedmiBuds4LiteRegistry {
    const val TARGET_MODEL = "Xiaomi Redmi Buds 4 Lite (M2231E1)"

    fun initialRecords(): List<DeviceCapabilityRecord> = listOf(
        DeviceCapabilityRecord(
            capabilityId = "a2dp_avrcp_hfp_profiles",
            deviceModel = TARGET_MODEL,
            firmwareVersion = null,
            evidenceSource = "Xiaomi Official Specifications + Windows PnP + Android dumpsys",
            verificationMethod = "OS Bluetooth Profile Inspection",
            status = DeviceCapabilityStatus.OFFICIAL_SUPPORTED,
            lastVerifiedTimestamp = "2026-12-10",
            accessMode = CapabilityAccessMode.READABLE,
            telemetrySource = TelemetrySource.AUDIO_MANAGER_HEADSET,
            evidenceFile = "docs/reports/REDMI_BUDS_4_LITE_EVIDENCE.md",
        ),
        DeviceCapabilityRecord(
            capabilityId = "fast_pair_0xfe2c_lr_battery",
            deviceModel = TARGET_MODEL,
            firmwareVersion = null,
            evidenceSource = "Live BLE 0xFE2C Beacon Observation",
            verificationMethod = "Passive BleScannerManager",
            status = DeviceCapabilityStatus.OBSERVED_ONLY,
            lastVerifiedTimestamp = "2026-12-10",
            accessMode = CapabilityAccessMode.READABLE,
            telemetrySource = TelemetrySource.FAST_PAIR_ADVERTISEMENT,
            evidenceFile = "tests/fixtures/sanitized_traffic_log.txt",
        ),
        DeviceCapabilityRecord(
            capabilityId = "gatt_battery_service_0x180f",
            deviceModel = TARGET_MODEL,
            firmwareVersion = null,
            evidenceSource = "Absent in live GATT table dump",
            verificationMethod = "Read-only GATT inspection",
            status = DeviceCapabilityStatus.VERIFIED_UNSUPPORTED,
            lastVerifiedTimestamp = "2026-12-10",
            accessMode = CapabilityAccessMode.UNSUPPORTED,
            telemetrySource = TelemetrySource.GATT_STANDARD_BAS,
            evidenceFile = "research_archive/gatt_dump.txt",
        ),
        DeviceCapabilityRecord(
            capabilityId = "native_touch_remapping",
            deviceModel = TARGET_MODEL,
            firmwareVersion = null,
            evidenceSource = "None (Read-only SafetyGate Policy)",
            verificationMethod = "Not Tested",
            status = DeviceCapabilityStatus.UNKNOWN,
            lastVerifiedTimestamp = null,
            accessMode = CapabilityAccessMode.UNKNOWN,
            telemetrySource = TelemetrySource.UNKNOWN,
            evidenceFile = "research_archive/gatt_dump.txt",
        ),
        DeviceCapabilityRecord(
            capabilityId = "firmware_ota_update",
            deviceModel = TARGET_MODEL,
            firmwareVersion = null,
            evidenceSource = "No public signed update protocol; flashing forbidden",
            verificationMethod = "Policy Freeze",
            status = DeviceCapabilityStatus.VERIFIED_UNSUPPORTED,
            lastVerifiedTimestamp = "2026-12-10",
            accessMode = CapabilityAccessMode.UNSUPPORTED,
            telemetrySource = TelemetrySource.UNKNOWN,
            evidenceFile = "docs/FIRMWARE_COMPATIBILITY.md",
        ),
    )
}
