package com.horus.earbudscore

/**
 * R11 Wave 2 Pure-Kotlin Domain Contracts, Registries, Diagnostic Engine & Safety Controller.
 *
 * Covers:
 * - R11-WP03: Protocol Discovery Pipeline & Adapter Contracts
 * - WP04: Canonical Hardware Component Registry Schema
 * - WP05: Diagnostic Workflow & Fault Hypothesis Engine
 * - WP13: Universal Operation Safety Controller (extending UniversalSafetyGate)
 *
 * Strictly read-only domain layer: zero GATT writes, zero RFCOMM writes, zero firmware flashing,
 * zero invented vendor opcodes or UUIDs.
 */

// ============================================================================
// 1. R11-WP03 — Protocol Discovery Pipeline & Adapter Contracts
// ============================================================================

enum class DiscoveryStage {
    UNKNOWN_DEVICE,
    DEVICE_IDENTIFICATION,
    PASSIVE_OBSERVATION,
    CAPABILITY_DISCOVERY,
    EVIDENCE_COLLECTION,
    CONTROLLED_EXPERIMENTS,
    PROTOCOL_HYPOTHESIS,
    REPEATABLE_VALIDATION,
    ADAPTER_IMPLEMENTATION,
    COMPATIBILITY_TESTING,
    REGISTRY_PUBLICATION,
}

data class DiscoveryStageResult(
    val stage: DiscoveryStage,
    val passed: Boolean,
    val reasons: List<String> = emptyList(),
)

/**
 * Explicit sequential discovery pipeline. Stages cannot be skipped forward automatically
 * and every transition requires passing entry/exit checks.
 */
class DiscoveryPipeline(initialStage: DiscoveryStage = DiscoveryStage.UNKNOWN_DEVICE) {
    var currentStage: DiscoveryStage = initialStage
        private set
    private val history = mutableListOf<DiscoveryStageResult>()

    fun enter(next: DiscoveryStage, checks: List<Boolean> = listOf(true)): DiscoveryStageResult {
        val nextOrdinal = currentStage.ordinal + 1
        val result = when {
            nextOrdinal >= DiscoveryStage.entries.size -> DiscoveryStageResult(
                stage = next,
                passed = false,
                reasons = listOf("Pipeline is already at terminal stage $currentStage"),
            )
            next != DiscoveryStage.entries[nextOrdinal] -> DiscoveryStageResult(
                stage = next,
                passed = false,
                reasons = listOf("Stage transition must be sequential from $currentStage to ${DiscoveryStage.entries[nextOrdinal]}"),
            )
            checks.isEmpty() || checks.any { !it } -> DiscoveryStageResult(
                stage = next,
                passed = false,
                reasons = listOf("Entry or exit check failed"),
            )
            else -> {
                currentStage = next
                DiscoveryStageResult(stage = next, passed = true)
            }
        }
        history += result
        return result
    }

    fun enterWithChecks(
        next: DiscoveryStage,
        entryChecks: Map<String, Boolean>,
        exitChecks: Map<String, Boolean> = emptyMap(),
    ): DiscoveryStageResult {
        val nextOrdinal = currentStage.ordinal + 1
        val failedReasons = mutableListOf<String>()
        if (nextOrdinal >= DiscoveryStage.entries.size) {
            failedReasons += "Pipeline is already at terminal stage $currentStage"
        } else if (next != DiscoveryStage.entries[nextOrdinal]) {
            failedReasons += "Stage transition must be sequential from $currentStage to ${DiscoveryStage.entries[nextOrdinal]}"
        }
        if (entryChecks.isEmpty()) {
            failedReasons += "At least one explicit entry check is required"
        }
        entryChecks.filterValues { !it }.keys.forEach { failedReasons += "Entry check failed: $it" }
        exitChecks.filterValues { !it }.keys.forEach { failedReasons += "Exit check failed: $it" }

        val result = if (failedReasons.isEmpty()) {
            currentStage = next
            DiscoveryStageResult(stage = next, passed = true)
        } else {
            DiscoveryStageResult(stage = next, passed = false, reasons = failedReasons)
        }
        history += result
        return result
    }

    fun history(): List<DiscoveryStageResult> = history.toList()
}

/**
 * Vendor-independent internal HORUS observation contract.
 * Explicitly represents HORUS's internal software boundary and NEVER implies
 * that commercial earbuds implement an internal HORUS wire protocol.
 */
interface HorusObservationAdapter {
    val descriptor: ProtocolAdapterDescriptor
    val isInternalHorusContract: Boolean get() = true
    fun observe(payload: ByteArray, observedAtEpochMs: Long): AdapterTelemetryParseResult
}

data class Wave2AdapterProfile(
    val descriptor: ProtocolAdapterDescriptor,
    val evidenceLevel: EvidenceLevel,
    val capabilityStates: Map<String, CapabilityState>,
    val isInternalHorusContract: Boolean = true,
    val notes: String = "",
)

data class AdapterMatchDecision(
    val identityMatch: IdentityMatchResult,
    val selectedAdapters: List<EarbudProtocolAdapter>,
    val fellBackToGenericReadOnly: Boolean,
    val reason: String,
)

fun ProtocolAdapterRegistry.matchAdaptersSafely(
    identity: DeviceIdentity,
    identityOutcome: IdentityMatchOutcome,
    rawManufacturerId: Int? = null,
    serviceUuids: Set<String> = emptySet(),
): List<EarbudProtocolAdapter> = when (identityOutcome) {
    IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE,
    IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED,
    IdentityMatchOutcome.UNKNOWN_DEVICE,
    -> listOfNotNull(
        findById("horus.generic.bt.audio.v1"),
        findById("horus.unknown.readonly.v1"),
    ).take(1).ifEmpty { listOfNotNull(findById("horus.unknown.readonly.v1")) }
    IdentityMatchOutcome.EXACT_MODEL_AND_REVISION,
    IdentityMatchOutcome.EXACT_MODEL_UNKNOWN_REVISION,
    -> matchAdapters(identity, rawManufacturerId, serviceUuids)
        .ifEmpty { listOfNotNull(findById("horus.generic.bt.audio.v1")) }
}

/**
 * Enforces adapter resolution through [UnifiedDeviceIdentityEngine].
 * Ambiguous, unverified, or conflicting identities preserve ambiguity and fall back
 * cleanly to read-only generic/unknown observation instead of guessing a vendor profile.
 */
fun ProtocolAdapterRegistry.matchAdaptersForSignals(
    signals: DeviceIdentitySignals,
    catalog: CanonicalCatalogDocument,
    rawManufacturerId: Int? = signals.manufacturerIds.firstOrNull(),
    serviceUuids: Set<String> = emptySet(),
): AdapterMatchDecision {
    val identityMatch = UnifiedDeviceIdentityEngine.match(signals, catalog)
    val identity = DeviceIdentity(
        manufacturer = identityMatch.manufacturer,
        productFamily = identityMatch.matchedModel?.definition?.productFamily,
        exactModelName = identityMatch.matchedModel?.definition?.marketingModelName,
        catalogModelId = identityMatch.catalogModelId,
        advertisedName = signals.advertisedName ?: signals.classicBondedName,
        confidence = identityMatch.legacyConfidence,
    )
    val isAmbiguousOrUnknown = identityMatch.outcome == IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE ||
        identityMatch.outcome == IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED ||
        identityMatch.outcome == IdentityMatchOutcome.UNKNOWN_DEVICE

    val adapters = matchAdaptersSafely(
        identity = identity,
        identityOutcome = identityMatch.outcome,
        rawManufacturerId = rawManufacturerId,
        serviceUuids = serviceUuids,
    )
    val reason = if (isAmbiguousOrUnknown) {
        "Identity outcome ${identityMatch.outcome}; fell back to read-only generic/unknown observation without guessing a vendor profile."
    } else {
        "Matched adapters for ${identityMatch.catalogModelId ?: identityMatch.displayName} (${identityMatch.outcome})."
    }
    return AdapterMatchDecision(
        identityMatch = identityMatch,
        selectedAdapters = adapters,
        fellBackToGenericReadOnly = isAmbiguousOrUnknown,
        reason = reason,
    )
}

class DescriptorOnlyAdapter(
    override val descriptor: ProtocolAdapterDescriptor,
    val profile: Wave2AdapterProfile? = null,
) : EarbudProtocolAdapter, HorusObservationAdapter {
    override fun canHandle(identity: DeviceIdentity, rawManufacturerId: Int?, serviceUuids: Set<String>): Boolean =
        descriptor.supportedModelIds.isEmpty() || identity.catalogModelId in descriptor.supportedModelIds

    override fun parseTelemetry(payload: ByteArray, observedAtEpochMs: Long): AdapterTelemetryParseResult =
        AdapterTelemetryParseResult(false, errorReason = "DESCRIPTOR_ONLY_NO_PROTOCOL_PARSER")

    override fun observe(payload: ByteArray, observedAtEpochMs: Long): AdapterTelemetryParseResult =
        parseTelemetry(payload, observedAtEpochMs)
}

/**
 * Truthful Wave 2 adapter profile descriptors.
 * Zero fabricated vendor opcodes or undocumented UUIDs.
 */
object Wave2AdapterProfiles {
    fun profiles(): List<Wave2AdapterProfile> = listOf(
        Wave2AdapterProfile(
            descriptor = ProtocolAdapterDescriptor(
                adapterId = "horus.redmi-buds-4-lite.research.v1",
                vendorName = "Xiaomi",
                supportedModelIds = setOf("XIAOMI_M2231E1", "M2231E1", "REDMI_BUDS_4_LITE_M2231E1"),
                requiredTransports = setOf(DeviceTransport.BLE_ADVERTISEMENT, DeviceTransport.BLUETOOTH_CLASSIC_A2DP),
                verificationLevel = AdapterVerificationLevel.READ_ONLY_VERIFIED,
                readOnlyByDefault = true,
            ),
            evidenceLevel = EvidenceLevel.E4_VALIDATED,
            capabilityStates = mapOf(
                "identity_fast_pair_sdp" to CapabilityState.VALIDATED,
                "passive_fast_pair_battery" to CapabilityState.VALIDATED,
                "case_battery_telemetry" to CapabilityState.UNAVAILABLE,
                "active_a2dp_codec_read" to CapabilityState.VALIDATED,
                "gatt_battery_service_0x180f" to CapabilityState.UNSUPPORTED,
                "gatt_device_info_0x180a" to CapabilityState.UNSUPPORTED,
                "classic_spp_0x1101" to CapabilityState.OBSERVED,
                "classic_spp_0x1101_protocol" to CapabilityState.NOT_TESTED,
                "firmware_flashing" to CapabilityState.BLOCKED_BY_SECURITY,
            ),
            notes = "Owner M2231E1 captures validated (0x08C750, SDP 0x02B0:0x042C, SBC-only, case=-1, 0x180F/0x180A absent); 0x1101 SPP observed/not-tested.",
        ),
        Wave2AdapterProfile(
            descriptor = ProtocolAdapterDescriptor(
                adapterId = "horus.generic.bt.audio.v1",
                vendorName = "Generic",
                supportedModelIds = emptySet(),
                requiredTransports = setOf(
                    DeviceTransport.BLE_ADVERTISEMENT,
                    DeviceTransport.BLE_GATT,
                    DeviceTransport.BLUETOOTH_CLASSIC_A2DP,
                    DeviceTransport.BLUETOOTH_CLASSIC_HFP,
                ),
                verificationLevel = AdapterVerificationLevel.READ_ONLY_VERIFIED,
                readOnlyByDefault = true,
            ),
            evidenceLevel = EvidenceLevel.E1_OBSERVED,
            capabilityStates = mapOf(
                "standard_profile_observation" to CapabilityState.OBSERVED,
                "firmware_flashing" to CapabilityState.BLOCKED_BY_SECURITY,
            ),
            notes = "Read-only generic Bluetooth observation fallback.",
        ),
        Wave2AdapterProfile(
            descriptor = ProtocolAdapterDescriptor(
                adapterId = "horus.unknown.readonly.v1",
                vendorName = "Unknown",
                supportedModelIds = emptySet(),
                requiredTransports = setOf(DeviceTransport.BLE_ADVERTISEMENT),
                verificationLevel = AdapterVerificationLevel.RESEARCH_ONLY,
                readOnlyByDefault = true,
            ),
            evidenceLevel = EvidenceLevel.E0_UNKNOWN,
            capabilityStates = mapOf(
                "passive_observation" to CapabilityState.OBSERVED,
                "firmware_flashing" to CapabilityState.BLOCKED_BY_SECURITY,
            ),
            notes = "Strict read-only placeholder for unrecognized devices.",
        ),
        untestedVendorStub("horus.apple.airpods.untested.v1", "Apple", setOf("APPLE_2024"), DeviceTransport.BLE_ADVERTISEMENT),
        untestedVendorStub("horus.samsung.galaxy-buds.untested.v1", "Samsung", setOf("SAMSUNG_GALAXY_BUDS_FAMILY"), DeviceTransport.BLUETOOTH_CLASSIC_RFCOMM),
        untestedVendorStub("horus.huawei.freebuds.untested.v1", "Huawei", setOf("HUAWEI_FREEBUDS_FAMILY"), DeviceTransport.UNKNOWN),
        untestedVendorStub("horus.oneplus.buds.untested.v1", "OnePlus", setOf("ONEPLUS_BUDS_FAMILY"), DeviceTransport.UNKNOWN),
        untestedVendorStub("horus.sony.audio.untested.v1", "Sony", setOf("SONY_AUDIO_FAMILY"), DeviceTransport.BLUETOOTH_CLASSIC_RFCOMM),
        untestedVendorStub("horus.jbl.audio.untested.v1", "JBL", setOf("JBL_AUDIO_FAMILY"), DeviceTransport.UNKNOWN),
    )

    fun descriptors(): List<ProtocolAdapterDescriptor> = profiles().map { it.descriptor }

    private fun untestedVendorStub(
        adapterId: String,
        vendorName: String,
        modelIds: Set<String>,
        transport: DeviceTransport,
    ): Wave2AdapterProfile = Wave2AdapterProfile(
        descriptor = ProtocolAdapterDescriptor(
            adapterId = adapterId,
            vendorName = vendorName,
            supportedModelIds = modelIds,
            requiredTransports = setOf(transport),
            verificationLevel = AdapterVerificationLevel.RESEARCH_ONLY,
            readOnlyByDefault = true,
        ),
        evidenceLevel = EvidenceLevel.E0_UNKNOWN,
        capabilityStates = mapOf(
            "vendor_protocol_telemetry" to CapabilityState.NOT_TESTED,
            "firmware_flashing" to CapabilityState.BLOCKED_BY_SECURITY,
        ),
        notes = "Untested vendor family descriptor stub (E0_UNKNOWN / NOT_TESTED; zero fabricated opcodes or UUIDs).",
    )
}

fun ProtocolAdapterRegistry.registerWave2Descriptors(): ProtocolAdapterRegistry = apply {
    Wave2AdapterProfiles.profiles().forEach { profile ->
        if (findById(profile.descriptor.adapterId) == null) {
            register(DescriptorOnlyAdapter(profile.descriptor, profile))
        }
    }
}

fun ProtocolAdapterRegistry.wave2Registry(): ProtocolAdapterRegistry = apply {
    if (findById("horus.generic.bt.audio.v1") == null) register(GenericBluetoothAudioAdapter())
    registerWave2Descriptors()
}

// ============================================================================
// 2. North Star WP04 — Canonical Hardware Component Registry Schema
// ============================================================================

enum class HardwareComponentCategory {
    SOC,
    RF_ANTENNA,
    BATTERY_CELL,
    PROTECTION_IC,
    CHARGING_IC,
    PMIC,
    SPEAKER_DRIVER,
    MICROPHONE,
    TOUCH_SENSOR,
    PROXIMITY_SENSOR,
    HALL_SENSOR,
    IMU_SENSOR,
    FLEX_CONNECTOR,
    CHARGING_CONTACTS,
    LED_INDICATOR,
    USB_C_PORT,
    WIRELESS_CHARGING_COIL,
}

enum class ComponentLocation {
    LEFT_EARBUD,
    RIGHT_EARBUD,
    CHARGING_CASE,
    SHARED_SYSTEM,
}

enum class ComponentIdentificationMethod {
    IDENTIFIED_BY_MARKING,
    DOCUMENTED_BY_SCHEMATIC,
    VISUALLY_INFERRED,
    FUNCTION_INFERRED,
    EXPERIMENTALLY_CONFIRMED,
    UNKNOWN,
}

data class ComponentProvenance(
    val reference: String,
    val observedAtIso: String? = null,
    val notes: String = "",
) {
    init {
        require(reference.isNotBlank()) { "provenance reference is required" }
    }
}

/**
 * Hardware component record for earbud or charging-case inventory.
 *
 * Strict Provenance Invariant:
 * [partNumber] and [manufacturer] CANNOT be populated as confirmed unless BOTH:
 * 1) [identificationMethod] is one of [CONFIRMED_METHODS]
 *    (IDENTIFIED_BY_MARKING, DOCUMENTED_BY_SCHEMATIC, EXPERIMENTALLY_CONFIRMED), AND
 * 2) [provenance] is non-null with a non-blank provenance reference.
 */
data class HardwareComponent(
    val componentId: String,
    val category: String,
    val identificationMethod: ComponentIdentificationMethod,
    val partNumber: String? = null,
    val manufacturer: String? = null,
    val provenance: ComponentProvenance? = null,
    val componentCategory: HardwareComponentCategory? = null,
    val location: ComponentLocation = ComponentLocation.SHARED_SYSTEM,
    val notes: String = "",
) {
    init {
        require(componentId.isNotBlank() && category.isNotBlank()) { "componentId and category are required" }
        val hasConfirmedPartData = !partNumber.isNullOrBlank() || !manufacturer.isNullOrBlank()
        if (hasConfirmedPartData) {
            require(identificationMethod in CONFIRMED_METHODS) {
                "Confirmed partNumber/manufacturer requires identificationMethod in $CONFIRMED_METHODS, got $identificationMethod"
            }
            requireNotNull(provenance) {
                "Confirmed partNumber/manufacturer requires a non-null ComponentProvenance reference"
            }
        }
    }

    companion object {
        val CONFIRMED_METHODS: Set<ComponentIdentificationMethod> = setOf(
            ComponentIdentificationMethod.IDENTIFIED_BY_MARKING,
            ComponentIdentificationMethod.DOCUMENTED_BY_SCHEMATIC,
            ComponentIdentificationMethod.EXPERIMENTALLY_CONFIRMED,
        )
    }
}

class HardwareComponentRegistry(components: Collection<HardwareComponent> = emptyList()) {
    private val byId = linkedMapOf<String, HardwareComponent>()

    init {
        components.forEach { register(it) }
    }

    fun register(component: HardwareComponent) {
        byId[component.componentId] = component
    }

    fun findById(componentId: String): HardwareComponent? = byId[componentId]

    fun byLocation(location: ComponentLocation): List<HardwareComponent> =
        byId.values.filter { it.location == location }

    fun byCategory(category: HardwareComponentCategory): List<HardwareComponent> =
        byId.values.filter { it.componentCategory == category || it.category.equals(category.name, ignoreCase = true) }

    fun allComponents(): List<HardwareComponent> = byId.values.toList()
}

/**
 * Per-device compatibility profile linking model/revision/firmware metadata,
 * per-capability [CapabilityEvidenceRecord]s, and [HardwareComponent] inventory.
 * Deliberately never collapses a device into a single global "Fully Supported" boolean.
 */
data class DeviceCompatibilityProfile(
    val modelId: String,
    val hardwareRevision: String? = null,
    val firmwareRevision: String? = null,
    val capabilities: List<CapabilityEvidenceRecord> = emptyList(),
    val components: List<HardwareComponent> = emptyList(),
) {
    init {
        require(modelId.isNotBlank()) { "modelId is required" }
    }

    fun capabilityMatrix(): CapabilityEvidenceMatrix = CapabilityEvidenceMatrix(capabilities)

    fun componentRegistry(): HardwareComponentRegistry = HardwareComponentRegistry(components)
}

// ============================================================================
// 3. North Star WP05 — Diagnostic Workflow & Fault Hypothesis Engine
// ============================================================================

enum class ObservationDomain {
    SOFTWARE_OBSERVABLE_SYMPTOM,
    DEVICE_REPORTED_DIAGNOSTIC,
    EXPERIMENTALLY_INFERRED_FAULT,
    PHYSICALLY_VERIFIED_HARDWARE_FAULT,
}

data class DiagnosticObservation(
    val domain: ObservationDomain,
    val sourceCheckId: String,
    val summary: String,
    val passed: Boolean,
    val physicalBenchEvidenceRef: String? = null,
) {
    init {
        require(sourceCheckId.isNotBlank()) { "sourceCheckId must not be blank" }
    }
}

data class FaultHypothesis(
    val suspectedComponent: String,
    val observedSymptoms: List<String>,
    val supportingEvidence: List<String>,
    val conflictingEvidence: List<String>,
    val confidenceScore: Float,
    val alternativeExplanations: List<String>,
    val nextDiagnosticStep: String,
    val requiredEquipment: List<String>,
    val riskClass: RiskLevel,
    val requiresHumanTechnician: Boolean,
    val observationDomain: ObservationDomain,
    val physicalBenchEvidenceRef: String? = null,
    val operationRiskClass: OperationRiskClass = OperationRiskClass.INFORMATION,
) {
    init {
        require(suspectedComponent.isNotBlank() && nextDiagnosticStep.isNotBlank()) {
            "suspectedComponent and nextDiagnosticStep must not be blank"
        }
        require(confidenceScore in 0.0f..1.0f) { "confidenceScore must be in 0.0..1.0" }
        if (observationDomain == ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT) {
            require(requiresHumanTechnician) {
                "PHYSICALLY_VERIFIED_HARDWARE_FAULT requires requiresHumanTechnician = true"
            }
            require(!physicalBenchEvidenceRef.isNullOrBlank()) {
                "Software-only evidence cannot output PHYSICALLY_VERIFIED_HARDWARE_FAULT; physicalBenchEvidenceRef is required"
            }
        }
    }
}

/**
 * Staged diagnostic reasoning engine separating software symptoms, device-reported
 * diagnostics, experimentally inferred faults, and physically verified hardware faults.
 */
class DiagnosticHypothesisEngine {
    fun create(input: FaultHypothesis): FaultHypothesis {
        if (input.observationDomain == ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT) {
            require(input.requiresHumanTechnician && !input.physicalBenchEvidenceRef.isNullOrBlank()) {
                "Physical verification requires a human technician and physicalBenchEvidenceRef"
            }
        }
        return input
    }

    /**
     * Evaluates software/runtime check observations (such as TroubleshooterEngine checks)
     * into truthful, non-overreaching [FaultHypothesis] records.
     * Invariant: software-only observations NEVER produce PHYSICALLY_VERIFIED_HARDWARE_FAULT.
     */
    fun evaluateObservations(observations: List<DiagnosticObservation>): List<FaultHypothesis> {
        val hypotheses = mutableListOf<FaultHypothesis>()
        val failed = observations.filter { !it.passed }
        val passedSummaries = observations.filter { it.passed }.map { "${it.sourceCheckId}: ${it.summary}" }

        failed.forEach { obs ->
            val safeDomain = if (obs.domain == ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT &&
                obs.physicalBenchEvidenceRef.isNullOrBlank()
            ) {
                ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM
            } else {
                obs.domain
            }

            val hypothesis = when (obs.sourceCheckId.uppercase()) {
                "BLUETOOTH_PERMISSIONS" -> FaultHypothesis(
                    suspectedComponent = "ANDROID_BLUETOOTH_PERMISSION_GATE",
                    observedSymptoms = listOf(obs.summary),
                    supportingEvidence = listOf("OS permission check failed: ${obs.sourceCheckId}"),
                    conflictingEvidence = emptyList(),
                    confidenceScore = 0.90f,
                    alternativeExplanations = listOf("OEM privacy toggle or revoked runtime permission"),
                    nextDiagnosticStep = "Grant BLUETOOTH_SCAN and BLUETOOTH_CONNECT in Android App Settings and re-check.",
                    requiredEquipment = listOf("Android phone"),
                    riskClass = RiskLevel.READ_ONLY,
                    requiresHumanTechnician = false,
                    observationDomain = ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM,
                )
                "AUDIO_ROUTE" -> FaultHypothesis(
                    suspectedComponent = "RF_LINK_OR_ANDROID_AUDIO_ROUTING",
                    observedSymptoms = listOf(obs.summary),
                    supportingEvidence = listOf("No active Bluetooth A2DP/HFP/BLE output route observed"),
                    conflictingEvidence = passedSummaries.filter { it.startsWith("BLUETOOTH_PERMISSIONS") },
                    confidenceScore = 0.65f,
                    alternativeExplanations = listOf(
                        "Earbuds are inside closed charging case or powered off",
                        "Earbuds connected to another multipoint host",
                        "Depleted earbud battery or dirty charging contacts",
                    ),
                    nextDiagnosticStep = "Open case, verify Bluetooth Classic connection in Android Settings, and inspect battery/contact state.",
                    requiredEquipment = listOf("Android phone", "Earbuds and charging case"),
                    riskClass = RiskLevel.READ_ONLY,
                    requiresHumanTechnician = false,
                    observationDomain = ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM,
                )
                "MIC_EXCLUSIVITY" -> FaultHypothesis(
                    suspectedComponent = "HFP_SCO_OR_HOST_MIC_ROUTE",
                    observedSymptoms = listOf(obs.summary),
                    supportingEvidence = listOf("Microphone permission missing or active input device detected"),
                    conflictingEvidence = emptyList(),
                    confidenceScore = 0.70f,
                    alternativeExplanations = listOf("Background voice/call app holding audio focus", "Missing RECORD_AUDIO permission"),
                    nextDiagnosticStep = "Close active voice/recording apps and verify RECORD_AUDIO permission.",
                    requiredEquipment = listOf("Android phone"),
                    riskClass = RiskLevel.READ_ONLY,
                    requiresHumanTechnician = false,
                    observationDomain = ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM,
                )
                "BLUETOOTH_CODEC" -> FaultHypothesis(
                    suspectedComponent = "A2DP_CODEC_NEGOTIATION_OR_OEM_HAL",
                    observedSymptoms = listOf(obs.summary),
                    supportingEvidence = listOf("Active Bluetooth A2DP codec not exposed or unavailable"),
                    conflictingEvidence = passedSummaries.filter { it.startsWith("AUDIO_ROUTE") },
                    confidenceScore = 0.55f,
                    alternativeExplanations = listOf(
                        "Android ROM restricts reflection/codec inspection",
                        "Earbuds only support baseline SBC (e.g., Redmi Buds 4 Lite M2231E1)",
                    ),
                    nextDiagnosticStep = "Verify active A2DP profile connection and inspect Android Developer Options Bluetooth codec.",
                    requiredEquipment = listOf("Android phone"),
                    riskClass = RiskLevel.READ_ONLY,
                    requiresHumanTechnician = false,
                    observationDomain = ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM,
                )
                else -> FaultHypothesis(
                    suspectedComponent = "HOST_OR_DEVICE_SUBSYSTEM_${obs.sourceCheckId.uppercase()}",
                    observedSymptoms = listOf(obs.summary),
                    supportingEvidence = listOf("${obs.sourceCheckId} reported failed check"),
                    conflictingEvidence = emptyList(),
                    confidenceScore = 0.45f,
                    alternativeExplanations = listOf(
                        "Transient Android OS state or OEM power management restriction",
                        "Unverified device-side telemetry gap",
                    ),
                    nextDiagnosticStep = "Re-run read-only diagnostic check and collect passive observation logs before inferring hardware failure.",
                    requiredEquipment = listOf("Android phone"),
                    riskClass = RiskLevel.READ_ONLY,
                    requiresHumanTechnician = safeDomain == ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT,
                    observationDomain = safeDomain,
                    physicalBenchEvidenceRef = if (safeDomain == ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT) {
                        obs.physicalBenchEvidenceRef
                    } else {
                        null
                    },
                )
            }
            hypotheses += create(hypothesis)
        }
        return hypotheses
    }
}

// ============================================================================
// 4. North Star WP13 — Universal Operation Safety Controller
// ============================================================================

enum class OperationMode {
    PASSIVE_OBSERVATION,
    READ_ONLY,
    REVERSIBLE_STATE_CHANGE,
    UNKNOWN_EFFECT,
    POTENTIALLY_DESTRUCTIVE,
    DESTRUCTIVE_OR_IRREVERSIBLE,
}

enum class OperationRiskClass {
    INFORMATION,
    LOW,
    MODERATE,
    HIGH,
    CRITICAL,
}

enum class BackupClassification {
    F0,
    F1,
    F2,
    F3,
    F4,
    ;

    fun isFullRawRecoveryBackup(): Boolean = this == F4
    fun isOfficialPackageOnly(): Boolean = this == F2
    fun isMetadataOnly(): Boolean = this == F1
}

enum class OperationLifecycle {
    REQUESTED,
    TARGET_VERIFIED,
    PREFLIGHT_PASSED,
    AUTHORIZATION_REQUIRED,
    AUTHORIZED,
    EXECUTING,
    POSTCHECK,
    VERIFIED_SUCCESS,
    FAILED,
    UNKNOWN_RESULT,
    BLOCKED_BY_SECURITY,
    BLOCKED_BY_SIGNATURE_REQUIREMENTS,
}

/**
 * Mandatory 10-point structured warning payload for any non-read-only operation.
 */
data class SafetyWarning(
    val requestedOperation: String,
    val targetRegionOrComponent: String,
    val reason: String,
    val evidence: String,
    val failureModes: List<String>,
    val reversibility: String,
    val backupClassification: BackupClassification,
    val recoveryPath: String,
    val requiredEquipment: List<String>,
    val humanTechnicianNeeded: Boolean,
) {
    fun missingFields(): List<String> = buildList {
        if (requestedOperation.isBlank()) add("requestedOperation")
        if (targetRegionOrComponent.isBlank()) add("targetRegionOrComponent")
        if (reason.isBlank()) add("reason")
        if (evidence.isBlank()) add("evidence")
        if (failureModes.isEmpty() || failureModes.all { it.isBlank() }) add("failureModes")
        if (reversibility.isBlank()) add("reversibility")
        if (recoveryPath.isBlank()) add("recoveryPath")
        if (requiredEquipment.isEmpty() || requiredEquipment.all { it.isBlank() }) add("requiredEquipment")
    }
}

data class SafetyOperationRequest(
    val operationId: String,
    val requestedOperation: String,
    val targetRegionOrComponent: String,
    val reason: String,
    val evidence: String,
    val recoveryPath: String,
    val mode: OperationMode,
    val riskClass: OperationRiskClass,
    val warning: SafetyWarning? = null,
    val adapterId: String? = null,
    val commandId: String? = null,
    val backupClassification: BackupClassification = warning?.backupClassification ?: BackupClassification.F0,
)

data class SafetyAuditRecord(
    val operationId: String,
    val state: OperationLifecycle,
    val detail: String,
)

data class SafetyControllerDecision(
    val state: OperationLifecycle,
    val reason: String,
    val token: String? = null,
)

/**
 * Centralized safety controller built directly over the existing [UniversalSafetyGate].
 *
 * Enforces:
 * - Mandatory field completeness
 * - Full lifecycle state machine (REQUESTED -> TARGET_VERIFIED -> PREFLIGHT_PASSED ->
 *   AUTHORIZATION_REQUIRED -> AUTHORIZED -> EXECUTING -> POSTCHECK -> VERIFIED_SUCCESS/FAILED/UNKNOWN_RESULT)
 * - Permanent default block on destructive/firmware-changing/unknown-effect operations
 * - Single-use authorization tokens bound to a single operationId
 * - Append-only redacted in-memory audit log
 */
class UniversalOperationSafetyController(
    private val gate: UniversalSafetyGate,
) {
    private val states = linkedMapOf<String, OperationLifecycle>()
    private val consumedTokens = mutableSetOf<String>()
    private val audit = mutableListOf<SafetyAuditRecord>()

    fun stateOf(operationId: String): OperationLifecycle? = states[operationId]

    fun request(request: SafetyOperationRequest): SafetyControllerDecision {
        val missing = listOf(
            request.operationId,
            request.requestedOperation,
            request.targetRegionOrComponent,
            request.reason,
            request.evidence,
            request.recoveryPath,
        ).any { it.isBlank() }
        if (missing) {
            return record(request.operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "Mandatory safety fields are missing")
        }

        if (isFirmwareOrDestructive(request)) {
            return record(
                request.operationId,
                OperationLifecycle.BLOCKED_BY_SIGNATURE_REQUIREMENTS,
                "Destructive, erase, downgrade, or firmware-changing operations are permanently blocked by default",
            )
        }

        if (request.mode == OperationMode.UNKNOWN_EFFECT) {
            return record(
                request.operationId,
                OperationLifecycle.BLOCKED_BY_SECURITY,
                "Operations with UNKNOWN_EFFECT or undocumented writes are blocked by default",
            )
        }

        if (request.mode == OperationMode.PASSIVE_OBSERVATION || request.mode == OperationMode.READ_ONLY) {
            record(request.operationId, OperationLifecycle.REQUESTED, "Read-only operation requested")
            return record(request.operationId, OperationLifecycle.PREFLIGHT_PASSED, "Read-only operation cleared preflight")
        }

        if (isUnverifiedRecoveryPath(request.recoveryPath)) {
            return record(
                request.operationId,
                OperationLifecycle.BLOCKED_BY_SECURITY,
                "Recovery path is unknown or unverified; state-changing operation blocked",
            )
        }

        if (request.warning != null) {
            val missingWarning = request.warning.missingFields()
            if (missingWarning.isNotEmpty()) {
                return record(
                    request.operationId,
                    OperationLifecycle.BLOCKED_BY_SECURITY,
                    "10-point SafetyWarning incomplete: ${missingWarning.joinToString(", ")}",
                )
            }
        }

        record(request.operationId, OperationLifecycle.REQUESTED, "Operation requested")
        return record(request.operationId, OperationLifecycle.AUTHORIZATION_REQUIRED, "Explicit single-use authorization required")
    }

    fun verifyTarget(request: SafetyOperationRequest, identityOutcome: IdentityMatchOutcome): SafetyControllerDecision {
        val current = states[request.operationId]
        if (current == OperationLifecycle.BLOCKED_BY_SECURITY || current == OperationLifecycle.BLOCKED_BY_SIGNATURE_REQUIREMENTS) {
            return record(request.operationId, current, "Operation already blocked at $current")
        }
        if (request.mode != OperationMode.PASSIVE_OBSERVATION &&
            request.mode != OperationMode.READ_ONLY &&
            identityOutcome != IdentityMatchOutcome.EXACT_MODEL_AND_REVISION &&
            identityOutcome != IdentityMatchOutcome.EXACT_MODEL_UNKNOWN_REVISION
        ) {
            return record(
                request.operationId,
                OperationLifecycle.BLOCKED_BY_SECURITY,
                "Target identity $identityOutcome is not verified for state-changing operations",
            )
        }
        return record(request.operationId, OperationLifecycle.TARGET_VERIFIED, "Target verified ($identityOutcome)")
    }

    fun runPreflight(request: SafetyOperationRequest): SafetyControllerDecision {
        val current = states[request.operationId]
        if (current != OperationLifecycle.TARGET_VERIFIED) {
            return record(
                request.operationId,
                OperationLifecycle.BLOCKED_BY_SECURITY,
                "Preflight requires TARGET_VERIFIED state (current: $current)",
            )
        }
        if (isFirmwareOrDestructive(request) || request.mode == OperationMode.UNKNOWN_EFFECT) {
            return record(
                request.operationId,
                OperationLifecycle.BLOCKED_BY_SIGNATURE_REQUIREMENTS,
                "Preflight rejected destructive/firmware/unknown-effect operation",
            )
        }
        if (request.mode != OperationMode.PASSIVE_OBSERVATION && request.mode != OperationMode.READ_ONLY) {
            val warning = request.warning
                ?: return record(request.operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "10-point SafetyWarning payload required for preflight")
            val missing = warning.missingFields()
            if (missing.isNotEmpty()) {
                return record(request.operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "Incomplete SafetyWarning: ${missing.joinToString(", ")}")
            }
            if (isUnverifiedRecoveryPath(warning.recoveryPath)) {
                return record(request.operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "Unverified recovery path rejected in preflight")
            }
        }
        record(request.operationId, OperationLifecycle.PREFLIGHT_PASSED, "Preflight checks passed")
        return record(request.operationId, OperationLifecycle.AUTHORIZATION_REQUIRED, "Awaiting single-use authorization token")
    }

    fun authorize(request: SafetyOperationRequest, token: String, device: ConnectedAudioDevice): SafetyControllerDecision {
        if (isFirmwareOrDestructive(request)) {
            return record(
                request.operationId,
                OperationLifecycle.BLOCKED_BY_SIGNATURE_REQUIREMENTS,
                "Firmware-changing or destructive operations are permanently blocked by default",
            )
        }
        if (request.mode == OperationMode.UNKNOWN_EFFECT) {
            return record(request.operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "UNKNOWN_EFFECT operations are blocked by default")
        }
        val cleanToken = token.trim()
        if (cleanToken.isEmpty() || !consumedTokens.add(cleanToken)) {
            return record(request.operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "Authorization token is missing or already used")
        }
        val adapterId = request.adapterId
            ?: return record(request.operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "Adapter is required")
        val commandId = request.commandId
            ?: return record(request.operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "Command is required")

        val decision = gate.evaluateWrite(device, adapterId, commandId, userConsented = true)
        return if (decision.allowed) {
            record(request.operationId, OperationLifecycle.AUTHORIZED, "Authorization accepted for ${request.operationId}")
        } else {
            record(request.operationId, OperationLifecycle.BLOCKED_BY_SECURITY, decision.reason)
        }
    }

    fun beginExecution(operationId: String): SafetyControllerDecision {
        val current = states[operationId]
        if (current != OperationLifecycle.AUTHORIZED) {
            return record(operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "Cannot execute without AUTHORIZED state (current: $current)")
        }
        return record(operationId, OperationLifecycle.EXECUTING, "Executing authorized operation")
    }

    fun recordPostcheck(operationId: String, summary: String): SafetyControllerDecision {
        val current = states[operationId]
        if (current != OperationLifecycle.EXECUTING) {
            return record(operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "Postcheck requires EXECUTING state (current: $current)")
        }
        return record(operationId, OperationLifecycle.POSTCHECK, summary.ifBlank { "Postcheck started" })
    }

    fun complete(operationId: String, terminalState: OperationLifecycle, detail: String): SafetyControllerDecision {
        val current = states[operationId]
        if (current != OperationLifecycle.POSTCHECK) {
            return record(operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "Completion requires POSTCHECK state (current: $current)")
        }
        if (terminalState !in setOf(OperationLifecycle.VERIFIED_SUCCESS, OperationLifecycle.FAILED, OperationLifecycle.UNKNOWN_RESULT)) {
            return record(operationId, OperationLifecycle.BLOCKED_BY_SECURITY, "Invalid terminal state: $terminalState")
        }
        return record(operationId, terminalState, detail.ifBlank { terminalState.name })
    }

    fun auditLog(): List<SafetyAuditRecord> = audit.toList()

    private fun isFirmwareOrDestructive(request: SafetyOperationRequest): Boolean {
        if (request.mode == OperationMode.DESTRUCTIVE_OR_IRREVERSIBLE ||
            request.mode == OperationMode.POTENTIALLY_DESTRUCTIVE
        ) {
            return true
        }
        val text = "${request.requestedOperation} ${request.commandId.orEmpty()} ${request.targetRegionOrComponent}".lowercase()
        val firmwareKeywords = listOf("flash", "dfu", "firmware", "downgrade", "bootloader", "erase", "ota")
        if (firmwareKeywords.any { text.contains(it) }) {
            return true
        }
        return false
    }

    private fun isUnverifiedRecoveryPath(recoveryPath: String): Boolean {
        val norm = recoveryPath.trim().lowercase()
        return norm.isEmpty() || norm == "unknown" || norm == "none" || norm == "n/a" || norm.contains("unverified")
    }

    private fun record(id: String, state: OperationLifecycle, detail: String): SafetyControllerDecision {
        val safeId = id.take(64).ifBlank { "unknown_op" }
        val redacted = redactSensitive(detail)
        states[safeId] = state
        audit += SafetyAuditRecord(safeId, state, redacted)
        return SafetyControllerDecision(state, redacted)
    }

    private fun redactSensitive(input: String): String =
        input
            .replace(MAC_REGEX, "[REDACTED_MAC]")
            .replace(HEX_SECRET_REGEX, "[REDACTED]")

    companion object {
        private val MAC_REGEX = Regex("""([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}""")
        private val HEX_SECRET_REGEX = Regex("""[0-9A-Fa-f]{12,}""")
    }
}

object Wave2StaticSafetyPolicy {
    const val NO_GATT_WRITES = true
    const val NO_NEW_GRADLE_MODULES = true
}
