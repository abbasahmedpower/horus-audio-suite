package com.horus.audiocompanion.capability

enum class DeviceCapabilityStatus {
    OFFICIAL_SUPPORTED,
    VERIFIED_SUPPORTED,
    OBSERVED_ONLY,
    PARTIALLY_SUPPORTED,
    VERIFIED_UNSUPPORTED,
    UNKNOWN,
    NOT_TESTED,
}

data class DeviceCapabilityRecord(
    val capabilityId: String,
    val deviceModel: String,
    val firmwareVersion: String?,
    val evidenceSource: String,
    val verificationMethod: String,
    val status: DeviceCapabilityStatus,
    val lastVerifiedTimestamp: String?,
)

object DefaultRedmiBuds4LiteRegistry {
    const val TARGET_MODEL = "Xiaomi Redmi Buds 4 Lite (M2231E1)"

    fun initialRecords(): List<DeviceCapabilityRecord> = listOf(
        DeviceCapabilityRecord(
            capabilityId = "a2dp_avrcp_hfp_profiles",
            deviceModel = TARGET_MODEL,
            firmwareVersion = null,
            evidenceSource = "Xiaomi Official Specifications + Windows PnP",
            verificationMethod = "OS Bluetooth Profile Inspection",
            status = DeviceCapabilityStatus.OFFICIAL_SUPPORTED,
            lastVerifiedTimestamp = null,
        ),
        DeviceCapabilityRecord(
            capabilityId = "fast_pair_0xfe2c_lr_battery",
            deviceModel = TARGET_MODEL,
            firmwareVersion = null,
            evidenceSource = "Live BLE 0xFE2C Beacon Observation (Windows)",
            verificationMethod = "Passive BleakScanner",
            status = DeviceCapabilityStatus.OBSERVED_ONLY,
            lastVerifiedTimestamp = null,
        ),
        DeviceCapabilityRecord(
            capabilityId = "native_touch_remapping",
            deviceModel = TARGET_MODEL,
            firmwareVersion = null,
            evidenceSource = "None (Stock+ Freeze Policy)",
            verificationMethod = "Not Tested",
            status = DeviceCapabilityStatus.UNKNOWN,
            lastVerifiedTimestamp = null,
        ),
        DeviceCapabilityRecord(
            capabilityId = "native_multipoint",
            deviceModel = TARGET_MODEL,
            firmwareVersion = null,
            evidenceSource = "Pending physical two-host listening test",
            verificationMethod = "Two-host test matrix",
            status = DeviceCapabilityStatus.NOT_TESTED,
            lastVerifiedTimestamp = null,
        ),
        DeviceCapabilityRecord(
            capabilityId = "firmware_ota_update",
            deviceModel = TARGET_MODEL,
            firmwareVersion = null,
            evidenceSource = "No public signed update protocol",
            verificationMethod = "Policy Freeze",
            status = DeviceCapabilityStatus.VERIFIED_UNSUPPORTED,
            lastVerifiedTimestamp = null,
        ),
    )
}
