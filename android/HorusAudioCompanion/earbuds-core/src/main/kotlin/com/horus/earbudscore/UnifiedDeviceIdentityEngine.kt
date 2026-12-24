package com.horus.earbudscore

/**
 * R11-WP01 — Deterministic Unified Device Identity & Explicit Ambiguity Matching.
 *
 * Enforces strict honesty invariants:
 * 1. Name, advertisement UUID, or manufacturer ID alone NEVER promotes to [IdentityMatchOutcome.EXACT_MODEL_AND_REVISION].
 * 2. Ambiguous matches preserve ambiguity ([IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED] with candidate IDs)
 *    instead of silently guessing a familiar profile.
 * 3. Contradictory identity signals always yield [IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE].
 * 4. [confidenceScore] is kept strictly separate from [evidenceLevel].
 */
enum class IdentityMatchOutcome {
    EXACT_MODEL_AND_REVISION,
    EXACT_MODEL_UNKNOWN_REVISION,
    RELATED_MODEL_UNVERIFIED,
    UNKNOWN_DEVICE,
    CONFLICTING_IDENTITY_EVIDENCE,
}

data class DeviceIdentitySignals(
    val advertisedName: String? = null,
    val classicBondedName: String? = null,
    val fastPairModelIdHex: String? = null,
    val appleContinuityModelIdHex: String? = null,
    val manufacturerIds: Set<Int> = emptySet(),
    val sdpVendorIds: Set<Int> = emptySet(),
    val sdpProductIds: Set<Int> = emptySet(),
    val observedModelNumber: String? = null,
    val observedHardwareRevision: String? = null,
    val hasFastPairServiceUuid: Boolean = false,
    val ouiVendorHint: String? = null,
)

data class IdentityMatchResult(
    val outcome: IdentityMatchOutcome,
    val matchedModel: CanonicalModelRecord? = null,
    val displayName: String,
    val manufacturer: String? = null,
    val catalogModelId: String? = null,
    val modelNumber: String? = null,
    val candidateModelIds: List<String> = emptyList(),
    val evidenceLevel: EvidenceLevel = EvidenceLevel.E0_UNKNOWN,
    val confidenceScore: Float = 0.10f,
    val legacyConfidence: DeviceIdentityConfidence = DeviceIdentityConfidence.UNKNOWN_DEVICE,
    val reasons: List<String> = emptyList(),
    val ambiguityOrConflictNotes: List<String> = emptyList(),
) {
    init {
        require(confidenceScore in 0.0f..1.0f) { "confidenceScore must be in 0.0..1.0, got $confidenceScore" }
    }
}

object UnifiedDeviceIdentityEngine {
    private val FAST_PAIR_HEX_REGEX = Regex("^[0-9a-f]{6}$")

    private val BRAND_KEYWORDS: Map<String, List<String>> = mapOf(
        "Xiaomi" to listOf("redmi", "xiaomi", "m2231e1", "mi buds", "mi true"),
        "Apple" to listOf("airpods", "beats"),
        "Samsung" to listOf("galaxy buds"),
        "Bose" to listOf("bose", "qc35", "qc45", "nc 700"),
        "Sony" to listOf("sony", "wf-1000", "wh-1000", "linkbuds"),
        "Google" to listOf("pixel buds"),
        "Huawei" to listOf("freebuds", "huawei"),
        "JBL" to listOf("jbl"),
        "Anker" to listOf("soundcore", "anker"),
        "OnePlus" to listOf("oneplus buds", "nord buds"),
        "Nothing" to listOf("nothing ear", "cmf buds"),
    )

    private val COMPANY_ID_BRANDS: Map<Int, String> = mapOf(
        0x038F to "Xiaomi",
        0x004C to "Apple",
        0x0075 to "Samsung",
        0x009E to "Bose",
        0x012D to "Sony",
        0x00E0 to "Google",
        0x027D to "Huawei",
    )

    fun match(
        signals: DeviceIdentitySignals,
        catalog: CanonicalCatalogDocument,
    ): IdentityMatchResult {
        if (!catalog.isAuthoritative) {
            return IdentityMatchResult(
                outcome = IdentityMatchOutcome.UNKNOWN_DEVICE,
                displayName = signals.advertisedName?.takeIf { it.isNotBlank() } ?: "Unknown Bluetooth Device",
                evidenceLevel = EvidenceLevel.E0_UNKNOWN,
                confidenceScore = 0.0f,
                reasons = listOf("Canonical catalog is not authoritative: ${catalog.statusReason()}"),
                ambiguityOrConflictNotes = listOf("Legacy catalogs are not trusted fallbacks"),
            )
        }
        val reasons = mutableListOf<String>()
        val conflicts = mutableListOf<String>()

        val advName = signals.advertisedName?.trim().orEmpty()
        val bondedName = signals.classicBondedName?.trim().orEmpty()
        val combinedName = listOf(advName, bondedName)
            .filter { it.isNotEmpty() && !it.equals("no device selected", ignoreCase = true) }
            .joinToString(" ")
        val primaryDisplayName = advName.takeIf { it.isNotEmpty() && !it.equals("no device selected", ignoreCase = true) }
            ?: bondedName.takeIf { it.isNotEmpty() && !it.equals("no device selected", ignoreCase = true) }
            ?: ""

        val normFpId = signals.fastPairModelIdHex?.trim()?.lowercase()?.removePrefix("0x")
            ?.takeIf { FAST_PAIR_HEX_REGEX.matches(it) }
        val normAppleId = signals.appleContinuityModelIdHex?.trim()?.uppercase()?.removePrefix("0x")
            ?.takeIf { it.isNotEmpty() }
        val normModelNumber = signals.observedModelNumber?.trim()?.takeIf { it.isNotEmpty() }
        val normHwRev = signals.observedHardwareRevision?.trim()?.takeIf { it.isNotEmpty() }
        val allVendorIds = signals.manufacturerIds + signals.sdpVendorIds

        if (signals.hasFastPairServiceUuid) reasons += "Fast Pair 0xFE2C service UUID observed"
        if (normFpId != null) reasons += "Fast Pair Model ID: 0x${normFpId.uppercase()}"
        if (normAppleId != null) reasons += "Apple Continuity Model ID: 0x$normAppleId"
        if (normModelNumber != null) reasons += "Observed model number: $normModelNumber"
        if (normHwRev != null) reasons += "Observed hardware revision: $normHwRev"
        if (signals.sdpVendorIds.isNotEmpty() && signals.sdpProductIds.isNotEmpty()) {
            reasons += "SDP VID/PID observed (${signals.sdpVendorIds.joinToString { "0x%04X".format(it) }}:${signals.sdpProductIds.joinToString { "0x%04X".format(it) }})"
        }
        signals.manufacturerIds.forEach { id ->
            COMPANY_ID_BRANDS[id]?.let { brand -> reasons += "Manufacturer ID 0x%04X ($brand)".format(id) }
        }

        // Step 1: Detect contradictory brand claims across names and strong IDs
        val detectedNameBrands = detectBrandsInText(combinedName)
        if (detectedNameBrands.size > 1) {
            conflicts += "Conflicting brand names observed: ${detectedNameBrands.joinToString(" vs ")}"
        }

        val fpMatches = if (normFpId != null) {
            catalog.models.filter { normFpId in it.definition.fastPairModelIds }
        } else {
            emptyList()
        }
        val appleMatches = if (normAppleId != null) {
            catalog.models.filter {
                it.definition.catalogModelId.equals("APPLE_$normAppleId", ignoreCase = true) ||
                    it.legacyModelId?.equals(normAppleId, ignoreCase = true) == true
            }
        } else {
            emptyList()
        }
        val modelNumMatches = if (normModelNumber != null) {
            catalog.models.filter { m ->
                m.definition.catalogModelId.equals(normModelNumber, ignoreCase = true) ||
                    m.legacyModelId?.equals(normModelNumber, ignoreCase = true) == true ||
                    m.definition.hardwareRevisionScope?.equals(normModelNumber, ignoreCase = true) == true ||
                    m.definition.catalogModelId.equals("APPLE_$normModelNumber", ignoreCase = true)
            }
        } else {
            emptyList()
        }

        val strongMatches = (fpMatches + appleMatches + modelNumMatches).distinctBy { it.definition.catalogModelId }

        if (strongMatches.size == 1) {
            val candidate = strongMatches.single()
            val modelBrand = candidate.definition.manufacturer
            if (detectedNameBrands.isNotEmpty() && detectedNameBrands.none { it.equals(modelBrand, ignoreCase = true) }) {
                conflicts += "Identifier matched $modelBrand (${candidate.definition.catalogModelId}) but Bluetooth name indicates ${detectedNameBrands.joinToString("/")}"
            }
            val knownSignalBrands = signals.manufacturerIds.mapNotNull { COMPANY_ID_BRANDS[it] }.toSet()
            if (knownSignalBrands.isNotEmpty() &&
                knownSignalBrands.none { it.equals(modelBrand, ignoreCase = true) } &&
                candidate.definition.companyIds.none { it in allVendorIds }
            ) {
                conflicts += "Identifier matched $modelBrand (${candidate.definition.catalogModelId}) but Manufacturer ID indicates ${knownSignalBrands.joinToString("/")}"
            }
        } else if (strongMatches.size > 1) {
            // Multiple distinct catalog models matched strong identifiers simultaneously
            val brands = strongMatches.map { it.definition.manufacturer }.distinct()
            if (brands.size > 1) {
                conflicts += "Strong identifiers match conflicting manufacturers: ${strongMatches.joinToString { it.definition.catalogModelId }}"
            }
        }

        if (conflicts.isNotEmpty()) {
            return IdentityMatchResult(
                outcome = IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE,
                matchedModel = null,
                displayName = primaryDisplayName.ifEmpty { "Conflicting Device" },
                manufacturer = null,
                catalogModelId = null,
                modelNumber = null,
                candidateModelIds = strongMatches.map { it.definition.catalogModelId },
                evidenceLevel = EvidenceLevel.E0_UNKNOWN,
                confidenceScore = 0.0f,
                legacyConfidence = DeviceIdentityConfidence.UNKNOWN_DEVICE,
                reasons = reasons,
                ambiguityOrConflictNotes = conflicts,
            )
        }

        // Step 2: Multiple same-brand models matched -> preserve ambiguity!
        if (strongMatches.size > 1) {
            val brand = strongMatches.first().definition.manufacturer
            return IdentityMatchResult(
                outcome = IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED,
                matchedModel = null,
                displayName = primaryDisplayName.ifEmpty { "Ambiguous $brand Device" },
                manufacturer = brand,
                catalogModelId = null,
                modelNumber = null,
                candidateModelIds = strongMatches.map { it.definition.catalogModelId },
                evidenceLevel = EvidenceLevel.E1_OBSERVED,
                confidenceScore = 0.55f,
                legacyConfidence = DeviceIdentityConfidence.MANUFACTURER_VERIFIED_MODEL_UNKNOWN,
                reasons = reasons,
                ambiguityOrConflictNotes = listOf(
                    "Multiple catalog models match observed identifiers (${strongMatches.joinToString { it.definition.catalogModelId }}); refusing to guess.",
                ),
            )
        }

        // Step 3: Single strong protocol/hardware identifier match
        if (strongMatches.size == 1) {
            val matched = strongMatches.single()
            if (matched.verificationState.equals("RESEARCH_ONLY", ignoreCase = true)) {
                return IdentityMatchResult(
                    outcome = IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED,
                    matchedModel = matched,
                    displayName = matched.definition.marketingModelName,
                    manufacturer = matched.definition.manufacturer,
                    candidateModelIds = listOf(matched.definition.catalogModelId),
                    evidenceLevel = EvidenceLevel.E0_UNKNOWN,
                    confidenceScore = 0.35f,
                    legacyConfidence = DeviceIdentityConfidence.PROBABLE_MODEL,
                    reasons = reasons + "Research-only catalog entry cannot establish production identity",
                    ambiguityOrConflictNotes = listOf("Research-only model requires independent production evidence"),
                )
            }
            val revisionConfirmed = isHardwareRevisionConfirmed(
                matched = matched,
                observedModelNumber = normModelNumber,
                observedHardwareRevision = normHwRev,
                sdpVendorIds = signals.sdpVendorIds,
                sdpProductIds = signals.sdpProductIds,
            )
            val catalogValidated = matched.identityEvidenceLevel.rank >= EvidenceLevel.E4_VALIDATED.rank

            val outcome = if (revisionConfirmed && catalogValidated) {
                IdentityMatchOutcome.EXACT_MODEL_AND_REVISION
            } else {
                IdentityMatchOutcome.EXACT_MODEL_UNKNOWN_REVISION
            }
            val legacyConf = if (catalogValidated) {
                DeviceIdentityConfidence.EXACT_MODEL_VERIFIED
            } else {
                DeviceIdentityConfidence.PROBABLE_MODEL
            }
            val notes = buildList {
                if (!catalogValidated) {
                    add("Catalog entry is ${matched.identityEvidenceLevel}; no local physical hardware revision capture.")
                } else if (!revisionConfirmed) {
                    add("Exact model matched, but hardware revision/SDP PID was not independently observed in this session.")
                }
            }
            val score = when {
                outcome == IdentityMatchOutcome.EXACT_MODEL_AND_REVISION -> 0.98f
                catalogValidated -> 0.92f
                else -> 0.78f
            }
            return IdentityMatchResult(
                outcome = outcome,
                matchedModel = matched,
                displayName = matched.definition.marketingModelName,
                manufacturer = matched.definition.manufacturer,
                catalogModelId = matched.definition.catalogModelId,
                modelNumber = matched.legacyModelId ?: matched.definition.hardwareRevisionScope,
                candidateModelIds = listOf(matched.definition.catalogModelId),
                evidenceLevel = matched.identityEvidenceLevel,
                confidenceScore = score,
                legacyConfidence = legacyConf,
                reasons = reasons + "Matched canonical catalog model ${matched.definition.catalogModelId}",
                ambiguityOrConflictNotes = notes,
            )
        }

        // Step 4: Exact Bluetooth name lookup (NEVER promotes to EXACT_MODEL_AND_REVISION!)
        if (primaryDisplayName.isNotEmpty()) {
            val exactNameMatches = catalog.models.filter { m ->
                m.exactBtNames.any { it.equals(primaryDisplayName, ignoreCase = true) } ||
                    m.definition.marketingModelName.equals(primaryDisplayName, ignoreCase = true)
            }
            if (exactNameMatches.size == 1) {
                val matched = exactNameMatches.single()
                val vendorMatches = matched.definition.companyIds.any { it in allVendorIds } ||
                    matched.definition.pnpVendorIds.any { it in allVendorIds }
                // Generic vendor IDs and the generic 0xFE2C service UUID are not
                // model-specific evidence and cannot promote a name to exact identity.
                val hasCorroboratingProtocol = false
                val catalogValidated = matched.identityEvidenceLevel.rank >= EvidenceLevel.E4_VALIDATED.rank

                return if (hasCorroboratingProtocol) {
                    IdentityMatchResult(
                        outcome = IdentityMatchOutcome.EXACT_MODEL_UNKNOWN_REVISION,
                        matchedModel = matched,
                        displayName = matched.definition.marketingModelName,
                        manufacturer = matched.definition.manufacturer,
                        catalogModelId = matched.definition.catalogModelId,
                        modelNumber = matched.legacyModelId ?: matched.definition.hardwareRevisionScope,
                        candidateModelIds = listOf(matched.definition.catalogModelId),
                        evidenceLevel = if (catalogValidated) EvidenceLevel.E1_OBSERVED else EvidenceLevel.E0_UNKNOWN,
                        confidenceScore = if (vendorMatches) 0.88f else 0.82f,
                        legacyConfidence = if (catalogValidated) DeviceIdentityConfidence.EXACT_MODEL_VERIFIED else DeviceIdentityConfidence.PROBABLE_MODEL,
                        reasons = reasons + "Exact Bluetooth name corroborated by vendor/protocol signal",
                        ambiguityOrConflictNotes = listOf(
                            "Name + vendor/UUID match cannot confirm hardware revision without model ID or SDP/PnP VID:PID.",
                        ),
                    )
                } else {
                    // Name alone -> NEVER promotes to EXACT_MODEL_AND_REVISION or verified exact model!
                    IdentityMatchResult(
                        outcome = IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED,
                        matchedModel = matched,
                        displayName = primaryDisplayName,
                        manufacturer = matched.definition.manufacturer,
                        catalogModelId = matched.definition.catalogModelId,
                        modelNumber = null,
                        candidateModelIds = listOf(matched.definition.catalogModelId),
                        evidenceLevel = EvidenceLevel.E0_UNKNOWN,
                        confidenceScore = 0.65f,
                        legacyConfidence = DeviceIdentityConfidence.PROBABLE_MODEL,
                        reasons = reasons + "Bluetooth name alone matches catalog label (uncorroborated)",
                        ambiguityOrConflictNotes = listOf(
                            "Bluetooth advertised name alone is spoofable/ambiguous and never proves exact model or revision.",
                        ),
                    )
                }
            } else if (exactNameMatches.size > 1) {
                return IdentityMatchResult(
                    outcome = IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED,
                    matchedModel = null,
                    displayName = primaryDisplayName,
                    manufacturer = exactNameMatches.first().definition.manufacturer,
                    catalogModelId = null,
                    modelNumber = null,
                    candidateModelIds = exactNameMatches.map { it.definition.catalogModelId },
                    evidenceLevel = EvidenceLevel.E0_UNKNOWN,
                    confidenceScore = 0.50f,
                    legacyConfidence = DeviceIdentityConfidence.PROBABLE_MODEL,
                    reasons = reasons,
                    ambiguityOrConflictNotes = listOf("Multiple catalog models share this Bluetooth name."),
                )
            }
        }

        // Step 5: Brand / manufacturer ID / OUI / partial family hint -> RELATED_MODEL_UNVERIFIED (never guesses model!)
        val vendorBrand = signals.manufacturerIds.firstNotNullOfOrNull { COMPANY_ID_BRANDS[it] }
            ?: detectedNameBrands.firstOrNull()
            ?: signals.ouiVendorHint?.takeIf { it.isNotBlank() }

        if (vendorBrand != null) {
            val relatedCandidates = catalog.models
                .filter { it.definition.manufacturer.equals(vendorBrand, ignoreCase = true) }
                .map { it.definition.catalogModelId }
            val hasMfgId = signals.manufacturerIds.any { COMPANY_ID_BRANDS[it].equals(vendorBrand, ignoreCase = true) }
            return IdentityMatchResult(
                outcome = IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED,
                matchedModel = null,
                displayName = primaryDisplayName.ifEmpty { "Unknown $vendorBrand Audio Device" },
                manufacturer = vendorBrand,
                catalogModelId = null,
                modelNumber = null,
                candidateModelIds = relatedCandidates,
                evidenceLevel = if (hasMfgId) EvidenceLevel.E1_OBSERVED else EvidenceLevel.E0_UNKNOWN,
                confidenceScore = if (hasMfgId) 0.60f else 0.45f,
                legacyConfidence = DeviceIdentityConfidence.MANUFACTURER_VERIFIED_MODEL_UNKNOWN,
                reasons = reasons + "Manufacturer/family signal ($vendorBrand) without exact model identifier",
                ambiguityOrConflictNotes = listOf(
                    "Manufacturer/family signal alone never promotes to a specific catalog model or revision.",
                ),
            )
        }

        // Step 6: Unknown device
        val hasGenericName = primaryDisplayName.isNotEmpty()
        return IdentityMatchResult(
            outcome = IdentityMatchOutcome.UNKNOWN_DEVICE,
            matchedModel = null,
            displayName = primaryDisplayName.ifEmpty { "Unknown Bluetooth Device" },
            manufacturer = null,
            catalogModelId = null,
            modelNumber = null,
            candidateModelIds = emptyList(),
            evidenceLevel = EvidenceLevel.E0_UNKNOWN,
            confidenceScore = if (hasGenericName) 0.15f else 0.05f,
            legacyConfidence = if (hasGenericName) DeviceIdentityConfidence.GENERIC_AUDIO_DEVICE else DeviceIdentityConfidence.UNKNOWN_DEVICE,
            reasons = reasons.ifEmpty { listOf("No recognized model or vendor identifiers observed") },
        )
    }

    private fun isHardwareRevisionConfirmed(
        matched: CanonicalModelRecord,
        observedModelNumber: String?,
        observedHardwareRevision: String?,
        sdpVendorIds: Set<Int>,
        sdpProductIds: Set<Int>,
    ): Boolean {
        val revScope = matched.definition.hardwareRevisionScope?.trim()?.takeIf { it.isNotEmpty() }
        val explicitRevMatch = revScope != null && (
            observedHardwareRevision.equals(revScope, ignoreCase = true) ||
                observedModelNumber.equals(revScope, ignoreCase = true)
            )
        val sdpVidPidMatch = matched.definition.pnpVendorIds.isNotEmpty() &&
            matched.sdpProductIds.isNotEmpty() &&
            matched.definition.pnpVendorIds.any { it in sdpVendorIds } &&
            matched.sdpProductIds.any { it in sdpProductIds }

        return explicitRevMatch || sdpVidPidMatch
    }

    private fun detectBrandsInText(text: String): Set<String> {
        if (text.isBlank()) return emptySet()
        val lower = text.lowercase()
        val hits = linkedSetOf<String>()
        BRAND_KEYWORDS.forEach { (brand, keywords) ->
            if (keywords.any { lower.contains(it) }) {
                hits += brand
            }
        }
        return hits
    }
}
