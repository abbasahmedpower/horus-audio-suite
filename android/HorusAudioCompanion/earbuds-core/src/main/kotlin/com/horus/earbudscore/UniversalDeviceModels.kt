package com.horus.earbudscore

/**
 * WP-03.01 Universal Device Domain Model & Capability Registry.
 * Strictly distinguishes catalog model definitions ([EarbudModelDefinition]) from
 * live connected device instances ([ConnectedAudioDevice]).
 */
enum class DeviceIdentityConfidence {
    EXACT_MODEL_VERIFIED,
    MANUFACTURER_VERIFIED_MODEL_UNKNOWN,
    PROBABLE_MODEL,
    GENERIC_AUDIO_DEVICE,
    UNKNOWN_DEVICE,
}

enum class DeviceConnectionState {
    DISCONNECTED,
    NEARBY_OBSERVED,
    CONNECTING,
    CONNECTED_AUDIO_ONLY,
    CONNECTED_TELEMETRY_ACTIVE,
}

enum class DeviceTransport {
    BLE_ADVERTISEMENT,
    BLE_GATT,
    BLUETOOTH_CLASSIC_A2DP,
    BLUETOOTH_CLASSIC_HFP,
    BLUETOOTH_CLASSIC_RFCOMM,
    LE_AUDIO,
    UNKNOWN,
}

enum class DeviceFormFactor {
    IN_EAR_TWS,
    STEM_TWS,
    OVER_EAR_HEADPHONE,
    NECKBAND,
    SPEAKER,
    UNKNOWN,
}

data class DeviceIdentityEvidence(
    val source: TelemetrySource,
    val signalType: String,
    val rawValueRedacted: String,
    val observedAtEpochMs: Long,
    val confidenceContribution: DeviceIdentityConfidence,
)

data class DeviceIdentity(
    val manufacturer: String?,
    val productFamily: String?,
    val exactModelName: String?,
    val catalogModelId: String?,
    val advertisedName: String?,
    val hardwareRevision: String? = null,
    val colorVariant: String? = null,
    val confidence: DeviceIdentityConfidence = DeviceIdentityConfidence.UNKNOWN_DEVICE,
    val evidence: List<DeviceIdentityEvidence> = emptyList(),
)

data class DeviceFirmwareInfo(
    val version: String?,
    val source: TelemetrySource = TelemetrySource.UNKNOWN,
    val observedAtEpochMs: Long? = null,
    val officialAppRequiredForUpdate: Boolean = true,
)

enum class VisualAssetResolutionLevel {
    LEVEL_A_BUNDLED,
    LEVEL_B_APPROVED_DOWNLOAD,
    LEVEL_C_VECTOR_FALLBACK,
    LEVEL_D_USER_PHOTO,
}

enum class VisualAssetComponent {
    LEFT_EARBUD,
    RIGHT_EARBUD,
    BOTH_EARBUDS,
    CHARGING_CASE,
    OVER_EAR_HEADPHONE,
    PACKAGING_BOX,
}

data class DeviceVisualAsset(
    val component: VisualAssetComponent,
    val resolutionLevel: VisualAssetResolutionLevel,
    val resourceKeyOrPath: String,
    val sourceUrl: String? = null,
    val expectedSha256: String? = null,
    val license: String = "Bundled HORUS Original Vector (Apache-2.0)",
    val colorVariant: String? = null,
    val isGenericFallback: Boolean = false,
)

enum class DeviceCapabilityId {
    IDENTIFICATION_MANUFACTURER,
    IDENTIFICATION_MODEL,
    IDENTIFICATION_FIRMWARE,
    BATTERY_LEFT,
    BATTERY_RIGHT,
    BATTERY_CASE,
    BATTERY_CHARGING_STATE,
    CASE_LID_STATE,
    AUDIO_HARDWARE_ANC,
    AUDIO_TRANSPARENCY,
    AUDIO_HARDWARE_EQ,
    AUDIO_SOFTWARE_EQ,
    AUDIO_CODEC_OBSERVATION,
    CONTROL_TOUCH_GESTURES,
    CONTROL_WEARING_DETECTION,
    OPERATION_FIND_EARBUD_FIRMWARE,
    OPERATION_FIND_EARBUD_AUDIO_ROUTE,
    OPERATION_FIND_CASE_SPEAKER,
    OPERATION_MULTIPOINT_INFO,
    OPERATION_FIRMWARE_UPDATE,
    PLATFORM_GATT_ACCESS,
    PLATFORM_FAST_PAIR,
    PLATFORM_BLE_ADV,
}

/**
 * Exact 12-state product honesty vocabulary (WP-03 Section 21).
 */
enum class CapabilitySupportState {
    SUPPORTED_AND_VERIFIED,
    SUPPORTED_NOT_TESTED,
    PARTIAL,
    READ_ONLY,
    UNSUPPORTED_BY_HARDWARE,
    UNSUPPORTED_BY_PROTOCOL,
    PERMISSION_REQUIRED,
    DEVICE_DISCONNECTED,
    IDENTITY_UNKNOWN,
    STALE_DATA,
    NEEDS_OFFICIAL_APP,
    FAILED,
}

data class CapabilityVerification(
    val capabilityId: DeviceCapabilityId,
    val supportState: CapabilitySupportState,
    val modelScope: String,
    val firmwareScope: String? = null,
    val sourceProtocol: String? = null,
    val lastVerifiedEpochMs: Long? = null,
    val evidenceRef: String? = null,
    val failureReason: String? = null,
    val userVisible: Boolean = true,
)

data class EarbudModelDefinition(
    val catalogModelId: String,
    val manufacturer: String,
    val productFamily: String,
    val marketingModelName: String,
    val formFactor: DeviceFormFactor,
    val chargingCaseType: ChargingCaseType,
    val hardwareRevisionScope: String? = null,
    val firmwareRange: String? = null,
    val fastPairModelIds: Set<String> = emptySet(),
    val companyIds: Set<Int> = emptySet(),
    val pnpVendorIds: Set<Int> = emptySet(),
    val pnpProductIds: Set<Int> = emptySet(),
    val adapterIds: Set<String> = emptySet(),
    val declaredCapabilities: Map<DeviceCapabilityId, CapabilityVerification> = emptyMap(),
    val visualAssets: List<DeviceVisualAsset> = emptyList(),
    val evidenceSources: List<String> = emptyList(),
    val catalogVersion: String = "1.0.0",
)

data class ConnectedAudioDevice(
    val instanceId: String,
    val identity: DeviceIdentity,
    val matchedModel: EarbudModelDefinition? = null,
    val connectionState: DeviceConnectionState = DeviceConnectionState.DISCONNECTED,
    val activeTransports: Set<DeviceTransport> = emptySet(),
    val firmwareInfo: DeviceFirmwareInfo = DeviceFirmwareInfo(version = null),
    val batteryByComponent: Map<BatteryComponent, BatteryReading> = emptyMap(),
    val capabilities: Map<DeviceCapabilityId, CapabilityVerification> = emptyMap(),
    val lastSeenEpochMs: Long? = null,
    val userDisplayNameOverride: String? = null,
    val userPhotoPath: String? = null,
)

sealed class DeviceOperationResult {
    data class Succeeded(val operationId: String, val detail: String) : DeviceOperationResult()
    data class DeniedBySafetyGate(val operationId: String, val reason: String) : DeviceOperationResult()
    data class Unsupported(val operationId: String, val state: CapabilitySupportState, val reason: String) : DeviceOperationResult()
    data class Failed(val operationId: String, val reason: String, val recoverable: Boolean) : DeviceOperationResult()
}

data class DeviceDiagnosticRecord(
    val instanceId: String,
    val manufacturer: String,
    val modelName: String,
    val identityConfidence: DeviceIdentityConfidence,
    val chargingCaseType: ChargingCaseType,
    val batterySummary: Map<BatteryComponent, BatteryFreshness>,
    val capabilityStates: Map<DeviceCapabilityId, CapabilitySupportState>,
    val lastError: String? = null,
)

/**
 * Capability registry — never infers capabilities from brand name alone and never upgrades
 * SUPPORTED_NOT_TESTED to SUPPORTED_AND_VERIFIED without verification evidence.
 */
class UniversalCapabilityRegistry {
    private val capabilities = linkedMapOf<DeviceCapabilityId, CapabilityVerification>()

    fun register(record: CapabilityVerification) {
        capabilities[record.capabilityId] = record
    }

    fun registerAll(records: Collection<CapabilityVerification>) {
        records.forEach { register(it) }
    }

    fun get(id: DeviceCapabilityId): CapabilityVerification? = capabilities[id]

    fun stateOf(id: DeviceCapabilityId): CapabilitySupportState =
        capabilities[id]?.supportState ?: CapabilitySupportState.IDENTITY_UNKNOWN

    fun isVerifiedSupported(id: DeviceCapabilityId): Boolean =
        capabilities[id]?.supportState == CapabilitySupportState.SUPPORTED_AND_VERIFIED

    fun snapshot(): Map<DeviceCapabilityId, CapabilityVerification> = capabilities.toMap()

    companion object {
        fun forGenericReadOnlyDevice(modelScope: String = "generic"): UniversalCapabilityRegistry =
            UniversalCapabilityRegistry().apply {
                register(
                    CapabilityVerification(
                        capabilityId = DeviceCapabilityId.AUDIO_SOFTWARE_EQ,
                        supportState = CapabilitySupportState.SUPPORTED_AND_VERIFIED,
                        modelScope = modelScope,
                        sourceProtocol = "HORUS_HOST_DSP",
                    ),
                )
                register(
                    CapabilityVerification(
                        capabilityId = DeviceCapabilityId.AUDIO_HARDWARE_ANC,
                        supportState = CapabilitySupportState.UNSUPPORTED_BY_PROTOCOL,
                        modelScope = modelScope,
                        failureReason = "Generic Bluetooth profile does not expose hardware ANC",
                    ),
                )
                register(
                    CapabilityVerification(
                        capabilityId = DeviceCapabilityId.OPERATION_FIRMWARE_UPDATE,
                        supportState = CapabilitySupportState.NEEDS_OFFICIAL_APP,
                        modelScope = modelScope,
                        failureReason = "Firmware flashing is hard-blocked in HORUS; use official manufacturer app",
                    ),
                )
            }
    }
}
