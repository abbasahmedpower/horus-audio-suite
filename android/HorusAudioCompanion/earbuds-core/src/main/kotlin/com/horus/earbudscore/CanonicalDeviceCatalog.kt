package com.horus.earbudscore

/**
 * R11-WP01 — Single-Source Canonical Device Catalog & Pure-JVM Loader.
 *
 * Loads and validates the authoritative `device_catalog/universal_models_v1.json`
 * directly inside `:earbuds-core` without Android SDK or external JSON dependencies.
 * All `:app` readers (universal bridge, legacy identity resolver, legacy capability packs)
 * project from this single canonical catalog so there is zero silent drift.
 */
data class CanonicalModelRecord(
    val definition: EarbudModelDefinition,
    val legacyModelId: String? = null,
    val exactBtNames: List<String> = emptyList(),
    val sdpProductIds: Set<Int> = emptySet(),
    val supportedCodecs: List<String> = emptyList(),
    val artworkKey: String = "generic_earbuds",
    val sourceUrl: String? = null,
    val lastVerifiedDate: String? = null,
    val publishedFirmwareVersion: String? = null,
    val firmwareSourceUrl: String? = null,
    val verificationState: String = "RESEARCH_ONLY",
    val provenanceConfidence: String? = null,
    val provenanceNotes: String = "",
    val identityEvidenceLevel: EvidenceLevel = EvidenceLevel.E0_UNKNOWN,
    val revisionLimitation: String? = null,
    val capabilityEvidence: CapabilityEvidenceMatrix = CapabilityEvidenceMatrix(),
)

enum class CanonicalCatalogStatus {
    CANONICAL_CATALOG_VALID,
    CANONICAL_CATALOG_INVALID,
    CANONICAL_CATALOG_MISSING,
    CANONICAL_CATALOG_CONFLICTED,
    LEGACY_CATALOG_UNTRUSTED,
}

data class CanonicalCatalogDocument(
    val schemaVersion: Int,
    val catalogVersion: String,
    val models: List<CanonicalModelRecord>,
    val validationIssues: List<String> = emptyList(),
    val status: CanonicalCatalogStatus = CanonicalCatalogStatus.CANONICAL_CATALOG_VALID,
) {
    val isAuthoritative: Boolean
        get() = status == CanonicalCatalogStatus.CANONICAL_CATALOG_VALID

    val isUsableForProvisionalDisplay: Boolean
        get() = models.isNotEmpty()

    fun statusReason(): String = validationIssues.joinToString("; ").ifEmpty { status.name }


    fun findByCatalogModelId(id: String?): CanonicalModelRecord? {
        if (id.isNullOrBlank()) return null
        return models.firstOrNull {
            it.definition.catalogModelId.equals(id.trim(), ignoreCase = true) ||
                it.legacyModelId?.equals(id.trim(), ignoreCase = true) == true
        }
    }

    fun findByFastPairId(fpHex: String?): CanonicalModelRecord? {
        val norm = fpHex?.trim()?.lowercase()?.removePrefix("0x").orEmpty()
        if (norm.isEmpty()) return null
        return models.firstOrNull { norm in it.definition.fastPairModelIds }
    }
}

object CanonicalCatalogLoader {
    const val CANONICAL_ASSET_PATH = "device_catalog/universal_models_v1.json"

    fun parse(rawJson: String): CanonicalCatalogDocument {
        val root = CoreMiniJson.parse(rawJson) as? Map<*, *>
            ?: return CanonicalCatalogDocument(
                0, "", emptyList(), listOf("Root JSON must be an object"),
                CanonicalCatalogStatus.CANONICAL_CATALOG_INVALID,
            )
        val schemaVersion = (root["schema_version"] as? Number)?.toInt() ?: 0
        val catalogVersion = root["catalog_version"]?.toString()?.trim().orEmpty()
        val rawModels = root["models"] as? List<*>
            ?: return CanonicalCatalogDocument(
                schemaVersion, catalogVersion, emptyList(), listOf("models must be an array"),
                CanonicalCatalogStatus.CANONICAL_CATALOG_INVALID,
            )
        val issues = mutableListOf<String>()

        fun normalized(value: Any?): String = value?.toString()?.trim()?.lowercase().orEmpty()
        val modelIdCounts = rawModels.mapNotNull { (it as? Map<*, *>)?.get("catalog_model_id") }
            .map(::normalized).filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
        val fastPairIdCounts = rawModels.flatMap { item ->
            val obj = item as? Map<*, *> ?: return@flatMap emptyList()
            parseStringList(obj["fast_pair_model_ids"]).map(::normalized)
        }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
        val exactNameCounts = rawModels.flatMap { item ->
            val obj = item as? Map<*, *> ?: return@flatMap emptyList()
            parseStringList(obj["exact_bt_names"]).map(::normalized)
        }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
        val duplicateModelIds = modelIdCounts.filterValues { it > 1 }.keys
        val duplicateFastPairIds = fastPairIdCounts.filterValues { it > 1 }.keys
        val duplicateExactNames = exactNameCounts.filterValues { it > 1 }.keys
        duplicateModelIds.forEach { issues += "Duplicate catalog_model_id quarantined: $it" }
        duplicateFastPairIds.forEach { issues += "Conflicting fast_pair_model_id quarantined: $it" }
        duplicateExactNames.forEach { issues += "Duplicate device identity key quarantined: $it" }

        val parsedModels = rawModels.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val modelId = obj["catalog_model_id"]?.toString()?.trim().orEmpty()
            val normalizedModelId = modelId.lowercase()
            val manufacturer = obj["manufacturer"]?.toString()?.trim().orEmpty()
            val marketingName = obj["marketing_model_name"]?.toString()?.trim().orEmpty()
            val rawNames = parseStringList(obj["exact_bt_names"])
            val rawFastPairIds = parseStringList(obj["fast_pair_model_ids"]).map { it.lowercase().removePrefix("0x") }
            if (modelId.isEmpty() || manufacturer.isEmpty() || marketingName.isEmpty()) {
                issues += "Skipped catalog entry missing catalog_model_id/manufacturer/marketing_model_name"
                return@mapNotNull null
            }
            if (normalizedModelId in duplicateModelIds || rawFastPairIds.any { it in duplicateFastPairIds } ||
                rawNames.any { it.lowercase() in duplicateExactNames }) {
                issues += "Quarantined conflicting catalog entry: $modelId"
                return@mapNotNull null
            }

            val legacyModelId = obj["legacy_model_id"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val productFamily = obj["product_family"]?.toString()?.trim().orEmpty()
            val formFactor = parseEnum(obj["form_factor"]?.toString(), DeviceFormFactor.UNKNOWN)
            val caseType = parseEnum(obj["charging_case_type"]?.toString(), ChargingCaseType.RELAYED_THROUGH_EARBUDS)
            val hwRev = obj["hardware_revision_scope"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val revLimitation = obj["revision_limitation"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val fwRange = obj["firmware_range"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val fpIds = rawFastPairIds.toSet()
            val companyIds = parseStringList(obj["company_ids"]).mapNotNull { parseHexId(it) }.toSet()
            val sdpVendorIds = parseStringList(obj["sdp_vendor_ids"]).mapNotNull { parseHexId(it) }.toSet()
            val sdpProductIds = parseStringList(obj["sdp_product_ids"]).mapNotNull { parseHexId(it) }.toSet()
            val adapterIds = parseStringList(obj["adapter_ids"]).toSet()
            val exactBtNames = rawNames
            val supportedCodecs = parseStringList(obj["supported_codecs"])
            val evidenceSources = parseStringList(obj["evidence_sources"])
            val verificationState = obj["verification_state"]?.toString()?.trim().orEmpty().ifEmpty { "RESEARCH_ONLY" }
            val provenanceConfidence = obj["provenance_confidence"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val provenanceNotes = obj["provenance_notes"]?.toString()?.trim().orEmpty()
            val identityEvidenceLevel = parseEnum(obj["identity_evidence_level"]?.toString(), EvidenceLevel.E0_UNKNOWN)
            val artworkKey = obj["artwork_key"]?.toString()?.trim().orEmpty().ifEmpty { "generic_earbuds" }
            val sourceUrl = obj["source_url"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: evidenceSources.firstOrNull { it.startsWith("https://", ignoreCase = true) }
            val lastVerifiedDate = obj["last_verified_date"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val publishedFw = obj["published_firmware_version"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val fwSourceUrl = obj["firmware_source_url"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }

            // Parse legacy capability map (WP-03 backward compatibility)
            val rawCaps = obj["capabilities"] as? Map<*, *> ?: emptyMap<Any?, Any?>()
            val declaredCaps = linkedMapOf<DeviceCapabilityId, CapabilityVerification>()
            rawCaps.forEach { (k, v) ->
                val capId = parseEnumOrNull<DeviceCapabilityId>(k?.toString()) ?: return@forEach
                val capState = parseEnumOrNull<CapabilitySupportState>(v?.toString()) ?: return@forEach
                declaredCaps[capId] = CapabilityVerification(
                    capabilityId = capId,
                    supportState = capState,
                    modelScope = modelId,
                    evidenceRef = evidenceSources.firstOrNull(),
                )
            }

            // Parse rich R11 per-capability evidence records
            val rawEvidenceValue = obj["capability_evidence"]
            if (rawEvidenceValue != null && rawEvidenceValue !is List<*>) {
                issues += "$modelId/capability_evidence invalid: expected an array"
            }
            val rawEvidenceList = rawEvidenceValue as? List<*> ?: emptyList<Any?>()
            val evidenceRecords = rawEvidenceList.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: run {
                    issues += "$modelId/capability_evidence invalid record quarantined"
                    return@mapNotNull null
                }
                val key = map["capability_key"]?.toString()?.trim().orEmpty()
                if (key.isEmpty()) {
                    issues += "$modelId/capability_evidence missing capability_key"
                    return@mapNotNull null
                }
                val capId = parseEnumOrNull<DeviceCapabilityId>(map["capability_id"]?.toString())
                val rawState = map["state"]?.toString()
                val rawLevel = map["evidence_level"]?.toString()
                val state = parseEnumOrNull<CapabilityState>(rawState)
                val level = parseEnumOrNull<EvidenceLevel>(rawLevel)
                if ((rawState != null && state == null) || (rawLevel != null && level == null)) {
                    issues += "$modelId/$key invalid evidence declaration quarantined"
                    return@mapNotNull null
                }
                val safeState = state ?: CapabilityState.UNKNOWN
                val safeLevel = level ?: EvidenceLevel.E0_UNKNOWN
                val rawConfidence = map["confidence_score"]
                val confidence = (rawConfidence as? Number)?.toFloat()?.takeIf { it in 0.0f..1.0f }
                if (rawConfidence != null && confidence == null) {
                    issues += "$modelId/$key invalid confidence_score declaration quarantined"
                    return@mapNotNull null
                }
                val rec = CapabilityEvidenceRecord(
                    capabilityKey = key,
                    capabilityId = capId,
                    deviceModelScope = modelId,
                    revisionOrLimitation = map["revision_or_limitation"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: revLimitation,
                    state = safeState,
                    evidenceLevel = safeLevel,
                    confidenceScore = confidence,
                    protocolOrTransport = map["protocol_or_transport"]?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                    captureReference = map["capture_reference"]?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                    reproducibleTestRef = map["reproducible_test_ref"]?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                    verifiedDateIso = map["verified_date"]?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                    notes = map["notes"]?.toString()?.trim().orEmpty(),
                )
                val violations = EvidencePromotionPolicy.validateRecordConsistency(rec)
                if (violations.isNotEmpty()) {
                    issues += "$modelId/$key quarantined: ${violations.joinToString("; ")}"
                    return@mapNotNull null
                }
                rec
            }

            // If legacy declaredCaps has entries not yet in capability_evidence, mirror them truthfully as E0_UNKNOWN unless proven
            val mergedRecords = linkedMapOf<String, CapabilityEvidenceRecord>()
            evidenceRecords.forEach { mergedRecords[it.capabilityKey] = it }
            declaredCaps.forEach { (capId, ver) ->
                val alreadyRepresented = mergedRecords.values.any { it.capabilityId == capId }
                if (!alreadyRepresented) {
                    val key = capId.name.lowercase()
                    mergedRecords[key] = CapabilityEvidenceRecord(
                        capabilityKey = key,
                        capabilityId = capId,
                        deviceModelScope = modelId,
                        revisionOrLimitation = revLimitation,
                        state = ver.supportState.toCapabilityState(),
                        evidenceLevel = EvidenceLevel.E0_UNKNOWN,
                        confidenceScore = null,
                        protocolOrTransport = ver.sourceProtocol,
                        captureReference = ver.evidenceRef,
                        notes = ver.failureReason.orEmpty(),
                    )
                }
            }

            val bundledKey = obj["bundled_vector_key"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val license = obj["image_license"]?.toString()?.trim().orEmpty()
                .ifEmpty { "Bundled HORUS Original Vector (Apache-2.0)" }
            val visualComponent = if (formFactor == DeviceFormFactor.OVER_EAR_HEADPHONE) {
                VisualAssetComponent.OVER_EAR_HEADPHONE
            } else {
                VisualAssetComponent.BOTH_EARBUDS
            }
            val visualAssets = if (bundledKey != null) {
                listOf(
                    DeviceVisualAsset(
                        component = visualComponent,
                        resolutionLevel = VisualAssetResolutionLevel.LEVEL_A_BUNDLED,
                        resourceKeyOrPath = bundledKey,
                        license = license,
                        isGenericFallback = false,
                    ),
                )
            } else {
                emptyList()
            }

            CanonicalModelRecord(
                definition = EarbudModelDefinition(
                    catalogModelId = modelId,
                    manufacturer = manufacturer,
                    productFamily = productFamily,
                    marketingModelName = marketingName,
                    formFactor = formFactor,
                    chargingCaseType = caseType,
                    hardwareRevisionScope = hwRev,
                    firmwareRange = fwRange,
                    fastPairModelIds = fpIds,
                    companyIds = companyIds,
                    pnpVendorIds = sdpVendorIds,
                    pnpProductIds = sdpProductIds,
                    adapterIds = adapterIds,
                    declaredCapabilities = declaredCaps,
                    visualAssets = visualAssets,
                    evidenceSources = evidenceSources,
                    catalogVersion = catalogVersion,
                ),
                legacyModelId = legacyModelId,
                exactBtNames = exactBtNames,
                sdpProductIds = sdpProductIds,
                supportedCodecs = supportedCodecs,
                artworkKey = artworkKey,
                sourceUrl = sourceUrl,
                lastVerifiedDate = lastVerifiedDate,
                publishedFirmwareVersion = publishedFw,
                firmwareSourceUrl = fwSourceUrl,
                verificationState = verificationState,
                provenanceConfidence = provenanceConfidence,
                provenanceNotes = provenanceNotes,
                identityEvidenceLevel = identityEvidenceLevel,
                revisionLimitation = revLimitation,
                capabilityEvidence = CapabilityEvidenceMatrix(mergedRecords.values),
            )
        }

        val status = when {
            issues.any { it.startsWith("Duplicate ") || it.startsWith("Conflicting ") || it.startsWith("Quarantined ") } ->
                CanonicalCatalogStatus.CANONICAL_CATALOG_CONFLICTED
            issues.isNotEmpty() -> CanonicalCatalogStatus.CANONICAL_CATALOG_INVALID
            parsedModels.isEmpty() -> CanonicalCatalogStatus.CANONICAL_CATALOG_INVALID
            else -> CanonicalCatalogStatus.CANONICAL_CATALOG_VALID
        }
        return CanonicalCatalogDocument(
            schemaVersion = schemaVersion,
            catalogVersion = catalogVersion,
            models = parsedModels,
            validationIssues = issues,
            status = status,
        )
    }

    fun parseHexId(raw: String?): Int? {
        val clean = raw?.trim()?.removePrefix("0x")?.removePrefix("0X").orEmpty()
        return clean.toIntOrNull(16)
    }

    private fun parseStringList(raw: Any?): List<String> =
        (raw as? List<*>)?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }.orEmpty()

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, fallback: T): T =
        parseEnumOrNull<T>(raw) ?: fallback

    private inline fun <reified T : Enum<T>> parseEnumOrNull(raw: String?): T? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return enumValues<T>().firstOrNull { it.name.equals(clean, ignoreCase = true) }
    }
}

/**
 * Compact, zero-dependency pure-Kotlin JSON parser internal to `:earbuds-core`.
 * Allows `:earbuds-core` to load and validate canonical catalog JSON on pure JVM
 * without pulling Android SDK or third-party JSON dependencies into `:earbuds-core`.
 */
internal object CoreMiniJson {
    fun parse(input: String): Any? = runCatching { Parser(input).parseRoot() }.getOrNull()

    private class Parser(private val s: String) {
        private var pos = 0

        fun parseRoot(): Any? {
            skipWs()
            val value = parseValue()
            skipWs()
            return if (pos == s.length) value else null
        }

        private fun parseValue(): Any? {
            skipWs()
            if (pos >= s.length) throw IllegalArgumentException("EOF")
            return when (s[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char ${s[pos]} at $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = linkedMapOf<String, Any?>()
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return map
            }
            while (pos < s.length) {
                skipWs()
                val key = parseString()
                skipWs()
                if (pos >= s.length || s[pos] != ':') throw IllegalArgumentException("Expected ':'")
                pos++
                val value = parseValue()
                map[key] = value
                skipWs()
                if (pos < s.length && s[pos] == ',') {
                    pos++
                } else if (pos < s.length && s[pos] == '}') {
                    pos++
                    return map
                } else {
                    throw IllegalArgumentException("Expected ',' or '}'")
                }
            }
            throw IllegalArgumentException("Unterminated object")
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = mutableListOf<Any?>()
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return list
            }
            while (pos < s.length) {
                list += parseValue()
                skipWs()
                if (pos < s.length && s[pos] == ',') {
                    pos++
                } else if (pos < s.length && s[pos] == ']') {
                    pos++
                    return list
                } else {
                    throw IllegalArgumentException("Expected ',' or ']'")
                }
            }
            throw IllegalArgumentException("Unterminated array")
        }

        private fun parseString(): String {
            if (pos >= s.length || s[pos] != '"') throw IllegalArgumentException("Expected '\"'")
            pos++
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) throw IllegalArgumentException("Bad escape")
                        when (val esc = s[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                val hex = s.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Unknown escape \\$esc")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val token = s.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun <T> expectLiteral(lit: String, value: T): T {
            if (!s.startsWith(lit, pos)) throw IllegalArgumentException("Expected $lit")
            pos += lit.length
            return value
        }

        private fun skipWs() {
            while (pos < s.length && s[pos] in " \t\r\n") pos++
        }
    }
}
