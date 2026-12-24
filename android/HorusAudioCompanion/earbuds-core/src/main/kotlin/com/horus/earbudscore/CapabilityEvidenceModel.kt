package com.horus.earbudscore

/**
 * R11-WP01 — Evidence-First Capability & Verification Truthfulness Model.
 *
 * Strictly separates [EvidenceLevel] (what empirical proof exists) from
 * [confidenceScore] (a heuristic or signal-strength score in 0.0..1.0).
 * Confidence NEVER replaces evidence and NEVER auto-promotes an [EvidenceLevel].
 */
enum class EvidenceLevel(val rank: Int) {
    E0_UNKNOWN(0),
    E1_OBSERVED(1),
    E2_HYPOTHESIZED(2),
    E3_EXPERIMENTAL(3),
    E4_VALIDATED(4),
    E5_VERIFIED(5),
}

/**
 * Per-capability operational & verification state.
 * Capabilities are tracked individually and are never collapsed into a single
 * global "Fully Supported" boolean.
 */
enum class CapabilityState {
    UNKNOWN,
    NOT_TESTED,
    OBSERVED,
    HYPOTHESIZED,
    EXPERIMENTAL,
    VALIDATED,
    VERIFIED,
    PARTIAL,
    UNSUPPORTED,
    UNAVAILABLE,
    STALE,
    BLOCKED_BY_HARDWARE,
    BLOCKED_BY_FIRMWARE,
    BLOCKED_BY_SECURITY,
    NEEDS_HUMAN,
}

fun CapabilityState.toLegacySupportState(): CapabilitySupportState = when (this) {
    CapabilityState.VERIFIED,
    CapabilityState.VALIDATED,
    -> CapabilitySupportState.SUPPORTED_AND_VERIFIED
    CapabilityState.NOT_TESTED,
    CapabilityState.OBSERVED,
    CapabilityState.HYPOTHESIZED,
    CapabilityState.EXPERIMENTAL,
    -> CapabilitySupportState.SUPPORTED_NOT_TESTED
    CapabilityState.PARTIAL -> CapabilitySupportState.PARTIAL
    CapabilityState.BLOCKED_BY_HARDWARE -> CapabilitySupportState.UNSUPPORTED_BY_HARDWARE
    CapabilityState.UNSUPPORTED,
    CapabilityState.UNAVAILABLE,
    CapabilityState.BLOCKED_BY_FIRMWARE,
    -> CapabilitySupportState.UNSUPPORTED_BY_PROTOCOL
    CapabilityState.BLOCKED_BY_SECURITY -> CapabilitySupportState.NEEDS_OFFICIAL_APP
    CapabilityState.STALE -> CapabilitySupportState.STALE_DATA
    CapabilityState.UNKNOWN,
    CapabilityState.NEEDS_HUMAN,
    -> CapabilitySupportState.IDENTITY_UNKNOWN
}

fun CapabilitySupportState.toCapabilityState(): CapabilityState = when (this) {
    CapabilitySupportState.SUPPORTED_AND_VERIFIED -> CapabilityState.VALIDATED
    CapabilitySupportState.SUPPORTED_NOT_TESTED -> CapabilityState.NOT_TESTED
    CapabilitySupportState.PARTIAL -> CapabilityState.PARTIAL
    CapabilitySupportState.READ_ONLY -> CapabilityState.OBSERVED
    CapabilitySupportState.UNSUPPORTED_BY_HARDWARE -> CapabilityState.BLOCKED_BY_HARDWARE
    CapabilitySupportState.UNSUPPORTED_BY_PROTOCOL -> CapabilityState.UNSUPPORTED
    CapabilitySupportState.PERMISSION_REQUIRED -> CapabilityState.NEEDS_HUMAN
    CapabilitySupportState.DEVICE_DISCONNECTED -> CapabilityState.UNAVAILABLE
    CapabilitySupportState.IDENTITY_UNKNOWN -> CapabilityState.UNKNOWN
    CapabilitySupportState.STALE_DATA -> CapabilityState.STALE
    CapabilitySupportState.NEEDS_OFFICIAL_APP -> CapabilityState.BLOCKED_BY_SECURITY
    CapabilitySupportState.FAILED -> CapabilityState.UNAVAILABLE
}

/**
 * Per-capability evidence record preserving the strict boundary between
 * empirical [evidenceLevel] and optional [confidenceScore].
 */
enum class EvidenceFreshness {
    CURRENT, STALE, UNKNOWN_FRESHNESS, INVALIDATED_BY_DEVICE_REVISION,
    INVALIDATED_BY_FIRMWARE_CHANGE, NEEDS_REVALIDATION,
}

data class EvidenceFreshnessPolicy(
    val capabilityKey: String,
    val maxAgeDays: Long? = null,
    val invalidatesOnFirmwareChange: Boolean = false,
    val invalidatesOnHardwareRevisionChange: Boolean = true,
)

data class CapabilityEvidenceRecord(
    val capabilityKey: String,
    val capabilityId: DeviceCapabilityId? = null,
    val deviceModelScope: String,
    val revisionOrLimitation: String? = null,
    val state: CapabilityState = CapabilityState.UNKNOWN,
    val evidenceLevel: EvidenceLevel = EvidenceLevel.E0_UNKNOWN,
    val confidenceScore: Float? = null,
    val protocolOrTransport: String? = null,
    val captureReference: String? = null,
    val reproducibleTestRef: String? = null,
    val verifiedDateIso: String? = null,
    val notes: String = "",
    val observedAtIso: String? = verifiedDateIso,
    val firmwareRevision: String? = null,
    val hardwareRevision: String? = null,
    val evidenceProvenance: String? = captureReference,
    val testProcedure: String? = reproducibleTestRef,
    val observationResult: String? = null,
) {
    init {
        require(capabilityKey.isNotBlank()) { "capabilityKey must not be blank" }
        require(deviceModelScope.isNotBlank()) { "deviceModelScope must not be blank" }
        confidenceScore?.let { score ->
            require(score in 0.0f..1.0f) { "confidenceScore must be in 0.0..1.0, got $score" }
        }
    }

    fun toLegacyVerification(): CapabilityVerification = CapabilityVerification(
        capabilityId = capabilityId ?: DeviceCapabilityId.PLATFORM_BLE_ADV,
        supportState = state.toLegacySupportState(),
        modelScope = deviceModelScope,
        firmwareScope = revisionOrLimitation,
        sourceProtocol = protocolOrTransport,
        evidenceRef = captureReference,
        failureReason = notes.takeIf { it.isNotBlank() },
    )
}

data class EvidencePromotionRequest(
    val current: CapabilityEvidenceRecord,
    val targetLevel: EvidenceLevel,
    val targetState: CapabilityState? = null,
    val deviceModel: String? = current.deviceModelScope,
    val revisionOrLimitation: String? = current.revisionOrLimitation,
    val protocolOrTransport: String? = current.protocolOrTransport,
    val captureReference: String? = current.captureReference,
    val reproducibleTestRef: String? = current.reproducibleTestRef,
    val verifiedDateIso: String? = current.verifiedDateIso,
    val notes: String? = null,
    /** Current runtime freshness must be explicit before E5 can be promoted. */
    val currentFreshness: EvidenceFreshness = EvidenceFreshness.CURRENT,
)

sealed class EvidencePromotionDecision {
    data class Approved(
        val updatedRecord: CapabilityEvidenceRecord,
        val auditReason: String,
    ) : EvidencePromotionDecision()

    data class Rejected(
        val missingRequirements: List<String>,
        val reason: String,
    ) : EvidencePromotionDecision()
}

/**
 * Non-automatic evidence promotion policy.
 *
 * Rules:
 * - High confidence score alone NEVER promotes [EvidenceLevel].
 * - [EvidenceLevel.E4_VALIDATED] requires a specific model, protocol/transport, capture reference, and ISO date.
 * - [EvidenceLevel.E5_VERIFIED] requires prior [EvidenceLevel.E4_VALIDATED] plus all 6 verification fields:
 *   specific device model, hardware revision or limitation, protocol/transport, capture reference,
 *   reproducible test reference, and ISO verification date (YYYY-MM-DD).
 */
object EvidencePromotionPolicy {
    private val ISO_DATE_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")
    private val NON_SPECIFIC_MODELS = setOf("unknown", "generic", "unspecified", "any", "all")

    /** Explicit guard: confidence score alone can never promote evidence. */
    fun canAutoPromoteFromConfidence(confidenceScore: Float?): Boolean = false

    fun promote(request: EvidencePromotionRequest): EvidencePromotionDecision {
        val current = request.current
        if (request.targetLevel.rank <= current.evidenceLevel.rank) {
            return EvidencePromotionDecision.Rejected(
                missingRequirements = listOf("strictly_higher_target_level"),
                reason = "Target level ${request.targetLevel} is not strictly higher than ${current.evidenceLevel}; use explicit demotion for downgrades.",
            )
        }

        val missing = mutableListOf<String>()
        if (request.targetLevel == EvidenceLevel.E5_VERIFIED && request.currentFreshness != EvidenceFreshness.CURRENT) {
            missing += "current_freshness_${request.currentFreshness.name.lowercase()}"
        }
        val model = request.deviceModel?.trim().orEmpty()
        val hasSpecificModel = model.isNotEmpty() && model.lowercase() !in NON_SPECIFIC_MODELS
        val revision = request.revisionOrLimitation?.trim().orEmpty()
        val protocol = request.protocolOrTransport?.trim().orEmpty()
        val capture = request.captureReference?.trim().orEmpty()
        val testRef = request.reproducibleTestRef?.trim().orEmpty()
        val dateIso = request.verifiedDateIso?.trim().orEmpty()
        val hasValidDate = ISO_DATE_REGEX.matches(dateIso)

        when (request.targetLevel) {
            EvidenceLevel.E0_UNKNOWN -> {
                missing += "cannot_promote_to_E0_UNKNOWN"
            }
            EvidenceLevel.E1_OBSERVED -> {
                if (protocol.isEmpty()) missing += "protocol_or_transport"
                if (capture.isEmpty()) missing += "capture_reference"
            }
            EvidenceLevel.E2_HYPOTHESIZED,
            EvidenceLevel.E3_EXPERIMENTAL,
            -> {
                if (!hasSpecificModel) missing += "specific_device_model"
                if (protocol.isEmpty()) missing += "protocol_or_transport"
            }
            EvidenceLevel.E4_VALIDATED -> {
                if (!hasSpecificModel) missing += "specific_device_model"
                if (protocol.isEmpty()) missing += "protocol_or_transport"
                if (capture.isEmpty()) missing += "capture_reference"
                if (!hasValidDate) missing += "verified_date_iso"
            }
            EvidenceLevel.E5_VERIFIED -> {
                if (current.evidenceLevel.rank < EvidenceLevel.E4_VALIDATED.rank) {
                    missing += "prior_E4_VALIDATED_evidence"
                }
                if (!hasSpecificModel) missing += "specific_device_model"
                if (revision.isEmpty()) missing += "revision_or_limitation"
                if (protocol.isEmpty()) missing += "protocol_or_transport"
                if (capture.isEmpty()) missing += "capture_reference"
                if (testRef.isEmpty()) missing += "reproducible_test_ref"
                if (!hasValidDate) missing += "verified_date_iso"
            }
        }

        if (missing.isNotEmpty()) {
            return EvidencePromotionDecision.Rejected(
                missingRequirements = missing,
                reason = "Promotion to ${request.targetLevel} blocked; missing required evidence: ${missing.joinToString(", ")}",
            )
        }

        val resolvedState = request.targetState ?: defaultStateForLevel(request.targetLevel, current.state)
        val updated = current.copy(
            deviceModelScope = model.ifEmpty { current.deviceModelScope },
            revisionOrLimitation = revision.ifEmpty { current.revisionOrLimitation },
            state = resolvedState,
            evidenceLevel = request.targetLevel,
            protocolOrTransport = protocol.ifEmpty { current.protocolOrTransport },
            captureReference = capture.ifEmpty { current.captureReference },
            reproducibleTestRef = testRef.ifEmpty { current.reproducibleTestRef },
            verifiedDateIso = dateIso.ifEmpty { current.verifiedDateIso },
            notes = request.notes?.trim()?.takeIf { it.isNotEmpty() } ?: current.notes,
        )
        return EvidencePromotionDecision.Approved(
            updatedRecord = updated,
            auditReason = "Promoted ${current.capabilityKey} from ${current.evidenceLevel} to ${request.targetLevel} with explicit evidence.",
        )
    }

    /**
     * Audits an existing record for unsupported/fabricated claims (e.g., E5_VERIFIED or
     * VERIFIED state without required capture/test/date/revision fields).
     */
    fun validateRecordConsistency(record: CapabilityEvidenceRecord): List<String> {
        val issues = mutableListOf<String>()
        val modelLower = record.deviceModelScope.trim().lowercase()
        val hasSpecificModel = modelLower.isNotEmpty() && modelLower !in NON_SPECIFIC_MODELS
        val hasValidDate = record.verifiedDateIso?.let { ISO_DATE_REGEX.matches(it.trim()) } == true

        if (record.evidenceLevel == EvidenceLevel.E5_VERIFIED || record.state == CapabilityState.VERIFIED) {
            if (!hasSpecificModel) issues += "E5_VERIFIED requires specific deviceModelScope"
            if (record.revisionOrLimitation.isNullOrBlank()) issues += "E5_VERIFIED requires revisionOrLimitation"
            if (record.protocolOrTransport.isNullOrBlank()) issues += "E5_VERIFIED requires protocolOrTransport"
            if (record.captureReference.isNullOrBlank()) issues += "E5_VERIFIED requires captureReference"
            if (record.reproducibleTestRef.isNullOrBlank()) issues += "E5_VERIFIED requires reproducibleTestRef"
            if (!hasValidDate) issues += "E5_VERIFIED requires valid ISO verifiedDateIso"
            if (record.evidenceLevel != EvidenceLevel.E5_VERIFIED) {
                issues += "CapabilityState.VERIFIED requires EvidenceLevel.E5_VERIFIED"
            }
        }
        if (record.evidenceLevel == EvidenceLevel.E4_VALIDATED) {
            if (!hasSpecificModel) issues += "E4_VALIDATED requires specific deviceModelScope"
            if (record.protocolOrTransport.isNullOrBlank()) issues += "E4_VALIDATED requires protocolOrTransport"
            if (record.captureReference.isNullOrBlank()) issues += "E4_VALIDATED requires captureReference"
            if (!hasValidDate) issues += "E4_VALIDATED requires valid ISO verifiedDateIso"
        }
        return issues
    }

    private fun defaultStateForLevel(level: EvidenceLevel, currentState: CapabilityState): CapabilityState {
        if (currentState in setOf(
                CapabilityState.UNSUPPORTED,
                CapabilityState.UNAVAILABLE,
                CapabilityState.BLOCKED_BY_HARDWARE,
                CapabilityState.BLOCKED_BY_FIRMWARE,
                CapabilityState.BLOCKED_BY_SECURITY,
            )
        ) {
            return currentState
        }
        return when (level) {
            EvidenceLevel.E0_UNKNOWN -> CapabilityState.UNKNOWN
            EvidenceLevel.E1_OBSERVED -> CapabilityState.OBSERVED
            EvidenceLevel.E2_HYPOTHESIZED -> CapabilityState.HYPOTHESIZED
            EvidenceLevel.E3_EXPERIMENTAL -> CapabilityState.EXPERIMENTAL
            EvidenceLevel.E4_VALIDATED -> CapabilityState.VALIDATED
            EvidenceLevel.E5_VERIFIED -> CapabilityState.VERIFIED
        }
    }
}

/**
 * Per-capability evidence container. Deliberately exposes per-capability state and
 * evidence distributions without ever collapsing a device into a single global
 * "Fully Supported" boolean.
 */
class CapabilityEvidenceMatrix(records: Collection<CapabilityEvidenceRecord> = emptyList()) {
    private val historyByKey: LinkedHashMap<String, MutableList<CapabilityEvidenceRecord>> = linkedMapOf()
    private val latestByCapabilityId: LinkedHashMap<DeviceCapabilityId, CapabilityEvidenceRecord> = linkedMapOf()

    init { records.forEach(::append) }

    /** Adds an observation without deleting or replacing contradictory history. */
    fun append(record: CapabilityEvidenceRecord) {
        historyByKey.getOrPut(record.capabilityKey) { mutableListOf() }.add(record)
        record.capabilityId?.let { latestByCapabilityId[it] = record }
    }

    fun recordFor(capabilityKey: String): CapabilityEvidenceRecord? = historyByKey[capabilityKey]?.lastOrNull()
    fun recordFor(capabilityId: DeviceCapabilityId): CapabilityEvidenceRecord? = latestByCapabilityId[capabilityId]
    fun historyFor(capabilityKey: String): List<CapabilityEvidenceRecord> = historyByKey[capabilityKey]?.toList().orEmpty()
    fun hasContradiction(capabilityKey: String): Boolean = historyFor(capabilityKey).map { it.state }.distinct().size > 1
    fun derivedStateOf(capabilityKey: String): CapabilityState {
        val history = historyFor(capabilityKey)
        if (history.isEmpty()) return CapabilityState.UNKNOWN
        if (history.map { it.state }.distinct().size > 1) return CapabilityState.NEEDS_HUMAN
        return history.last().state
    }

    fun stateOf(capabilityKey: String): CapabilityState = derivedStateOf(capabilityKey)
    fun stateOf(capabilityId: DeviceCapabilityId): CapabilityState = latestByCapabilityId[capabilityId]?.state ?: CapabilityState.UNKNOWN
    fun evidenceOf(capabilityKey: String): EvidenceLevel = recordFor(capabilityKey)?.evidenceLevel ?: EvidenceLevel.E0_UNKNOWN
    fun allRecords(): List<CapabilityEvidenceRecord> = historyByKey.values.flatten()
    fun freshnessOf(capabilityKey: String, policy: EvidenceFreshnessPolicy, nowIso: String, currentFirmwareRevision: String? = null, currentHardwareRevision: String? = null): EvidenceFreshness =
        EvidenceFreshnessEvaluator.evaluate(historyFor(capabilityKey).lastOrNull(), policy, nowIso, currentFirmwareRevision, currentHardwareRevision)
    fun countsByState(): Map<CapabilityState, Int> = allRecords().groupingBy { it.state }.eachCount()
    fun countsByEvidenceLevel(): Map<EvidenceLevel, Int> = allRecords().groupingBy { it.evidenceLevel }.eachCount()
    fun consistencyViolations(): Map<String, List<String>> = allRecords().mapNotNull { rec ->
        val issues = EvidencePromotionPolicy.validateRecordConsistency(rec)
        if (issues.isEmpty()) null else rec.capabilityKey to issues
    }.toMap()
}

object EvidenceFreshnessEvaluator {
    fun evaluate(record: CapabilityEvidenceRecord?, policy: EvidenceFreshnessPolicy, nowIso: String, currentFirmwareRevision: String?, currentHardwareRevision: String?): EvidenceFreshness {
        if (record == null) return EvidenceFreshness.UNKNOWN_FRESHNESS
        if (policy.invalidatesOnFirmwareChange && record.firmwareRevision != null && currentFirmwareRevision != null && record.firmwareRevision != currentFirmwareRevision) return EvidenceFreshness.INVALIDATED_BY_FIRMWARE_CHANGE
        if (policy.invalidatesOnHardwareRevisionChange && record.hardwareRevision != null && currentHardwareRevision != null && record.hardwareRevision != currentHardwareRevision) return EvidenceFreshness.INVALIDATED_BY_DEVICE_REVISION
        val observed = record.observedAtIso ?: record.verifiedDateIso ?: return EvidenceFreshness.UNKNOWN_FRESHNESS
        val maxAge = policy.maxAgeDays ?: return EvidenceFreshness.CURRENT
        val age = runCatching { java.time.LocalDate.parse(nowIso).toEpochDay() - java.time.LocalDate.parse(observed).toEpochDay() }.getOrNull() ?: return EvidenceFreshness.UNKNOWN_FRESHNESS
        return if (age > maxAge) EvidenceFreshness.STALE else EvidenceFreshness.CURRENT
    }
}
