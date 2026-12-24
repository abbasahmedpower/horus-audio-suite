package com.horus.audiocompanion.bluetooth

import android.content.Context
import com.horus.audiocompanion.media.iptv.HorusIptvParser
import com.horus.audiocompanion.media.iptv.HorusMiniJson

enum class EarbudsArtworkKind {
    REDMI_BUDS_4_LITE,
    OVER_EAR_HEADPHONES,
    GENERIC_FALLBACK,
}

enum class EarbudsFormFactor {
    IN_EAR,
    OVER_EAR,
    UNKNOWN,
}

enum class EarbudsImageSlot(val fileStem: String) {
    FULL("full"),
    LEFT("left"),
    RIGHT("right"),
    CASE("case"),
}

data class EarbudsImageAssetSpec(
    val url: String,
    val sha256: String,
    val license: String,
    val sourcePage: String,
    val fetchedDate: String,
)

data class EarbudsFourViewImages(
    val full: EarbudsImageAssetSpec? = null,
    val left: EarbudsImageAssetSpec? = null,
    val right: EarbudsImageAssetSpec? = null,
    val caseView: EarbudsImageAssetSpec? = null,
) {
    fun specFor(slot: EarbudsImageSlot): EarbudsImageAssetSpec? = when (slot) {
        EarbudsImageSlot.FULL -> full
        EarbudsImageSlot.LEFT -> left
        EarbudsImageSlot.RIGHT -> right
        EarbudsImageSlot.CASE -> caseView
    }
}

data class EarbudsCatalogEntry(
    val modelId: String,
    val fastPairModelId: String?,
    val vendorId: String,
    val sdpVendorId: String?,
    val brand: String,
    val displayName: String,
    val exactBtNames: List<String>,
    val artworkKey: String,
    val hasChargingCase: Boolean,
    val supportsFastPairBatteryTlv: Boolean,
    val supportsHardwareAnc: Boolean,
    val sourceUrl: String,
    val lastVerifiedDate: String,
    val notes: String = "",
    val imageUrl: String? = null,
    val imageLicense: String? = null,
    val imageAttribution: String? = null,
    val supportedCodecs: List<String> = emptyList(),
    val publishedFirmwareVersion: String? = null,
    val firmwareSourceUrl: String? = null,
    val images: EarbudsFourViewImages = EarbudsFourViewImages(),
    val formFactor: EarbudsFormFactor = EarbudsFormFactor.UNKNOWN,
) {
    fun artworkKind(): EarbudsArtworkKind = when (artworkKey.lowercase()) {
        "redmi_buds_4_lite" -> EarbudsArtworkKind.REDMI_BUDS_4_LITE
        "over_ear_headphones" -> EarbudsArtworkKind.OVER_EAR_HEADPHONES
        else -> EarbudsArtworkKind.GENERIC_FALLBACK
    }

    fun vendorIdInt(): Int? = parseHexId(vendorId)
    fun sdpVendorIdInt(): Int? = sdpVendorId?.let { parseHexId(it) }

    companion object {
        fun parseHexId(raw: String?): Int? {
            val clean = raw?.trim()?.removePrefix("0x")?.removePrefix("0X").orEmpty()
            return clean.toIntOrNull(16)
        }
    }
}

data class EarbudsCatalogLoadResult(
    val schemaVersion: Int,
    val catalogVersion: String,
    val entries: List<EarbudsCatalogEntry>,
    val rejectedInvalidCount: Int,
)

data class ResolvedEarbudsIdentity(
    val isCatalogMatch: Boolean,
    val displayName: String,
    val brand: String?,
    val modelId: String?,
    val vendorId: String?,
    val artworkKind: EarbudsArtworkKind,
    val matchedBy: String,
    val sourceUrl: String?,
    val lastVerifiedDate: String?,
    val hasChargingCase: Boolean,
    val supportsHardwareAnc: Boolean,
    val stage: IdentificationStage = IdentificationStage.UNKNOWN_FALLBACK,
    val confidenceScore: Float = 0.10f,
    val telemetrySource: TelemetrySource = TelemetrySource.UNKNOWN,
    val ouiVendor: String? = null,
    val imageUrl: String? = null,
    val imageLicense: String? = null,
    val imageAttribution: String? = null,
    val supportedCodecs: List<String> = emptyList(),
    val publishedFirmwareVersion: String? = null,
    val firmwareSourceUrl: String? = null,
    val images: EarbudsFourViewImages = EarbudsFourViewImages(),
    val formFactor: EarbudsFormFactor = EarbudsFormFactor.UNKNOWN,
)

/**
 * Honesty Rule H1 battery slot formatter:
 * Never returns "0%" or a fabricated value when battery was not read (`null` or out of `0..100`).
 */
object EarbudsBatteryFormatter {
    fun formatPercentOrUnavailable(percent: Int?, unavailableLabel: String): String {
        if (percent == null || percent !in 0..100) return unavailableLabel
        return "$percent%"
    }
}

/**
 * Strict validator & parser for `assets/earbuds_catalog.json` (Honesty Rule H3):
 * Every entry MUST contain valid `model_id`, `vendor_id`, `https://` `source_url`, and ISO `last_verified_date`.
 * Entries without a valid `source_url` are rejected as INVALID.
 */
object EarbudsCatalogParser {
    private val isoDateRegex = Regex("""^\d{4}-\d{2}-\d{2}$""")
    private val sha256Regex = Regex("""^[0-9a-fA-F]{64}$""")

    fun parseImageAssetSpec(raw: Any?): EarbudsImageAssetSpec? {
        val obj = raw as? Map<*, *> ?: return null
        val url = obj["url"]?.toString()?.trim().orEmpty()
        val sha256 = obj["sha256"]?.toString()?.trim()?.lowercase().orEmpty()
        val license = obj["license"]?.toString()?.trim().orEmpty()
        val sourcePage = obj["source_page"]?.toString()?.trim().orEmpty()
        val fetchedDate = obj["fetched_date"]?.toString()?.trim().orEmpty()
        if (!url.startsWith("https://", ignoreCase = true) || !HorusIptvParser.isSafeStreamUrl(url)) return null
        if (!sha256Regex.matches(sha256)) return null
        if (license.isEmpty()) return null
        if (!sourcePage.startsWith("https://", ignoreCase = true) || !HorusIptvParser.isSafeStreamUrl(sourcePage)) return null
        if (!isoDateRegex.matches(fetchedDate)) return null
        return EarbudsImageAssetSpec(
            url = url,
            sha256 = sha256,
            license = license,
            sourcePage = sourcePage,
            fetchedDate = fetchedDate,
        )
    }

    fun parseFourViewImages(raw: Any?): Pair<EarbudsFourViewImages, Boolean> {
        if (raw == null) return EarbudsFourViewImages() to true
        val obj = raw as? Map<*, *> ?: return EarbudsFourViewImages() to false
        val slots = listOf("full", "left", "right", "case")
        val parsed = mutableMapOf<String, EarbudsImageAssetSpec?>()
        for (slot in slots) {
            val slotVal = obj[slot]
            if (slotVal == null) {
                parsed[slot] = null
            } else {
                val spec = parseImageAssetSpec(slotVal) ?: return EarbudsFourViewImages() to false
                parsed[slot] = spec
            }
        }
        return EarbudsFourViewImages(
            full = parsed["full"],
            left = parsed["left"],
            right = parsed["right"],
            caseView = parsed["case"],
        ) to true
    }

    fun parse(rawJson: String): EarbudsCatalogLoadResult {
        val root = HorusMiniJson.parse(rawJson) as? Map<*, *>
            ?: return EarbudsCatalogLoadResult(0, "", emptyList(), 0)
        val schemaVersion = (root["schema_version"] as? Number)?.toInt() ?: 0
        val catalogVersion = root["catalog_version"]?.toString()?.trim().orEmpty()
        val rawEntries = root["entries"] as? List<*> ?: emptyList<Any?>()

        val valid = mutableListOf<EarbudsCatalogEntry>()
        var rejected = 0

        for (item in rawEntries) {
            val obj = item as? Map<*, *>
            if (obj == null) {
                rejected++
                continue
            }
            val modelId = obj["model_id"]?.toString()?.trim().orEmpty()
            val vendorId = obj["vendor_id"]?.toString()?.trim().orEmpty()
            val sourceUrl = obj["source_url"]?.toString()?.trim().orEmpty()
            val lastVerifiedDate = obj["last_verified_date"]?.toString()?.trim().orEmpty()
            val displayName = obj["display_name"]?.toString()?.trim().orEmpty()
            val brand = obj["brand"]?.toString()?.trim().orEmpty()

            // Honesty Rule H3: entries without required attribution fields or valid https source_url are INVALID
            val validSource = sourceUrl.startsWith("https://", ignoreCase = true) &&
                HorusIptvParser.isSafeStreamUrl(sourceUrl)
            val validVendor = EarbudsCatalogEntry.parseHexId(vendorId) != null
            val validDate = isoDateRegex.matches(lastVerifiedDate)

            if (modelId.isEmpty() || displayName.isEmpty() || !validVendor || !validSource || !validDate) {
                rejected++
                continue
            }

            val fastPairModelId = obj["fast_pair_model_id"]?.toString()?.trim()?.lowercase()
                ?.takeIf { it.matches(Regex("^[0-9a-f]{6}$")) }
            val sdpVendorId = obj["sdp_vendor_id"]?.toString()?.trim()?.takeIf { EarbudsCatalogEntry.parseHexId(it) != null }
            val exactNames = (obj["exact_bt_names"] as? List<*>)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .orEmpty()
            val artworkKey = obj["artwork_key"]?.toString()?.trim().orEmpty().ifEmpty { "generic_earbuds" }
            val supportedCodecs = (obj["supported_codecs"] as? List<*>)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .orEmpty()
            val imageUrl = obj["image_url"]?.toString()?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) }
            val fwSource = obj["firmware_source_url"]?.toString()?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) }

            val (fourViews, imagesValid) = parseFourViewImages(obj["images"])
            if (!imagesValid) {
                rejected++
                continue
            }

            valid += EarbudsCatalogEntry(
                modelId = modelId,
                fastPairModelId = fastPairModelId,
                vendorId = vendorId,
                sdpVendorId = sdpVendorId,
                brand = brand.ifEmpty { "Unknown" },
                displayName = displayName,
                exactBtNames = exactNames,
                artworkKey = artworkKey,
                hasChargingCase = (obj["has_charging_case"] as? Boolean) ?: true,
                supportsFastPairBatteryTlv = (obj["supports_fast_pair_battery_tlv"] as? Boolean) ?: false,
                supportsHardwareAnc = (obj["supports_hardware_anc"] as? Boolean) ?: false,
                sourceUrl = sourceUrl,
                lastVerifiedDate = lastVerifiedDate,
                notes = obj["notes"]?.toString()?.trim().orEmpty(),
                imageUrl = imageUrl,
                imageLicense = obj["image_license"]?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                imageAttribution = obj["image_attribution"]?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                supportedCodecs = supportedCodecs,
                publishedFirmwareVersion = obj["published_firmware_version"]?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                firmwareSourceUrl = fwSource,
                images = fourViews,
            )
        }

        return EarbudsCatalogLoadResult(
            schemaVersion = schemaVersion,
            catalogVersion = catalogVersion,
            entries = valid,
            rejectedInvalidCount = rejected,
        )
    }

    /**
     * R11-WP01 Single-Source Consolidation:
     * Default runtime loads project directly from the canonical catalog
     * (`device_catalog/universal_models_v1.json`) via [CanonicalCatalogBridge],
     * eliminating silent drift across assets while keeping explicit legacy
     * [assetName] fallback for compatibility tests.
     */
    fun loadFromAssets(context: Context, assetName: String = "earbuds_catalog.json"): EarbudsCatalogLoadResult {
        if (assetName == "earbuds_catalog.json") {
            val canonical = CanonicalCatalogBridge.loadCanonicalFromAssets(context)
            return CanonicalCatalogBridge.toLegacyEarbudsCatalog(canonical)
        }
        // Legacy mirrors remain available only to explicitly named migration/tests;
        // they are never a trusted production fallback for the canonical asset.
        return runCatching {
            val raw = context.assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
            parse(raw)
        }.getOrElse { EarbudsCatalogLoadResult(0, "", emptyList(), 0) }
    }
}

/**
 * 4-Stage Earbuds Identification Pipeline enforcing Honesty Rule H2:
 * 1) Fast Pair 24-bit Model ID -> catalog match (confidence 0.98)
 * 2) Exact full Bluetooth name -> catalog match (confidence 0.90 w/ VID, 0.85 name only)
 * 3) Name / Vendor ID / IEEE MAC OUI heuristic fallback (confidence 0.55..0.68, NEVER fabricates modelId!)
 * 4) Generic unknown Bluetooth device fallback (confidence 0.10, generic icon, real BT name only)
 */
class EarbudsIdentityResolver(
    private val catalog: List<EarbudsCatalogEntry>,
) {
    companion object {
        private val KNOWN_AUDIO_OUIS: Map<String, String> = mapOf(
            "28:6C:07" to "Xiaomi",
            "64:CE:01" to "Xiaomi",
            "7C:1C:68" to "Xiaomi",
            "D4:97:0B" to "Xiaomi",
            "04:52:C7" to "Bose",
            "2C:41:A1" to "Bose",
            "00:1A:80" to "Sony",
            "AC:80:0A" to "Sony",
            "3C:5A:B4" to "Google",
            "F4:F5:D8" to "Google",
        )

        fun lookupOuiVendor(macAddress: String?): String? {
            if (macAddress.isNullOrBlank()) return null
            val parts = macAddress.trim().uppercase().replace('-', ':').split(':').filter { it.length == 2 }
            if (parts.size < 3) return null
            return KNOWN_AUDIO_OUIS["${parts[0]}:${parts[1]}:${parts[2]}"]
        }

        fun inferFormFactor(artworkKey: String?, bluetoothName: String?): EarbudsFormFactor {
            val key = artworkKey?.lowercase().orEmpty()
            val name = bluetoothName?.lowercase().orEmpty()
            return when {
                key.contains("over_ear") ||
                    name.contains("wh-1000") ||
                    name.contains("headphone") ||
                    name.contains("over-ear") ||
                    name.contains("qc35") ||
                    name.contains("qc45") ||
                    name.contains("airpods max") ||
                    name.contains("studio") -> EarbudsFormFactor.OVER_EAR
                key.contains("buds") ||
                    name.contains("buds") ||
                    name.contains("airpods") ||
                    name.contains("pods") ||
                    name.contains("earbuds") ||
                    name.contains("wf-1000") ||
                    name.contains("tws") -> EarbudsFormFactor.IN_EAR
                else -> EarbudsFormFactor.UNKNOWN
            }
        }
    }

    fun resolve(
        bluetoothName: String?,
        fastPairModelIdHex: String? = null,
        manufacturerIds: Set<Int> = emptySet(),
        macAddress: String? = null,
    ): ResolvedEarbudsIdentity {
        val cleanBtName = bluetoothName?.trim().orEmpty()
        val ouiVendor = lookupOuiVendor(macAddress)
        val normFpId = fastPairModelIdHex?.trim()?.lowercase()?.removePrefix("0x")
            ?.takeIf { it.matches(Regex("^[0-9a-f]{6}$")) }

        // Stage 1: Exact 24-bit Fast Pair Model ID match (0.98)
        if (normFpId != null) {
            val fpMatch = catalog.firstOrNull { it.fastPairModelId == normFpId }
            if (fpMatch != null) {
                return fpMatch.toResolved(
                    matchedBy = "Fast Pair Model ID (0x${normFpId.uppercase()})",
                    stage = IdentificationStage.FAST_PAIR_MODEL_ID,
                    confidenceScore = 0.98f,
                    telemetrySource = TelemetrySource.FAST_PAIR_ADVERTISEMENT,
                    ouiVendor = ouiVendor,
                )
            }
        }

        // An exact catalog name may be accepted only with its matching company ID.
        // Partial names and names without corroboration remain provisional and never
        // project a catalog model or catalog capabilities.
        if (cleanBtName.isNotEmpty()) {
            val exactNameMatch = catalog.firstOrNull { entry ->
                entry.exactBtNames.any { it.equals(cleanBtName, ignoreCase = true) } ||
                    entry.displayName.equals(cleanBtName, ignoreCase = true)
            }
            val matchingVendorId = exactNameMatch?.vendorIdInt()
            if (exactNameMatch != null && matchingVendorId != null && matchingVendorId in manufacturerIds) {
                return exactNameMatch.toResolved(
                    matchedBy = "Exact Bluetooth name + vendor ID (0x%04X)".format(matchingVendorId),
                    stage = IdentificationStage.CATALOG_EXACT_NAME,
                    confidenceScore = 0.90f,
                    telemetrySource = TelemetrySource.AUDIO_MANAGER_HEADSET,
                    ouiVendor = ouiVendor,
                )
            }
        }

        // Stage 3: Name / Vendor ID / IEEE OUI heuristics (non-catalog, modelId stays null, generic fallback art)
        val lower = cleanBtName.lowercase()
        val heuristic: Pair<String, Float>? = when {
            0x038F in manufacturerIds -> "Xiaomi" to 0.68f
            0x009E in manufacturerIds -> "Bose" to 0.68f
            0x00E0 in manufacturerIds -> "Google" to 0.65f
            lower.contains("xiaomi") || lower.contains("redmi") || lower.startsWith("mi ") -> "Xiaomi" to 0.60f
            lower.contains("bose") -> "Bose" to 0.60f
            lower.contains("sony") || lower.contains("wf-1000") || lower.contains("wh-1000") -> "Sony" to 0.60f
            lower.contains("galaxy buds") -> "Samsung" to 0.60f
            lower.contains("pixel buds") -> "Google" to 0.60f
            ouiVendor != null -> ouiVendor to 0.55f
            else -> null
        }
        if (heuristic != null) {
            return ResolvedEarbudsIdentity(
                isCatalogMatch = false,
                displayName = cleanBtName.ifEmpty { "Unknown ${heuristic.first} Audio Device" },
                brand = heuristic.first,
                modelId = null,
                vendorId = manufacturerIds.firstOrNull()?.let { "0x%04X".format(it) },
                artworkKind = EarbudsArtworkKind.GENERIC_FALLBACK,
                matchedBy = if (ouiVendor != null) "Heuristic (OUI/Name: $ouiVendor)" else "Heuristic (Name/VID: ${heuristic.first})",
                sourceUrl = null,
                lastVerifiedDate = null,
                hasChargingCase = true,
                supportsHardwareAnc = false,
                stage = IdentificationStage.NAME_OR_OUI_HEURISTIC,
                confidenceScore = heuristic.second,
                telemetrySource = TelemetrySource.UNKNOWN,
                ouiVendor = ouiVendor,
                formFactor = inferFormFactor(null, cleanBtName),
            )
        }

        // Stage 4: Unknown model -> Generic fallback artwork + real BT name ONLY (Honesty Rule H2)
        return ResolvedEarbudsIdentity(
            isCatalogMatch = false,
            displayName = cleanBtName.ifEmpty { "Unknown Bluetooth Device" },
            brand = null,
            modelId = null,
            vendorId = manufacturerIds.firstOrNull()?.let { "0x%04X".format(it) },
            artworkKind = EarbudsArtworkKind.GENERIC_FALLBACK,
            matchedBy = "Unmatched (generic fallback)",
            sourceUrl = null,
            lastVerifiedDate = null,
            hasChargingCase = true,
            supportsHardwareAnc = false,
            stage = IdentificationStage.UNKNOWN_FALLBACK,
            confidenceScore = 0.10f,
            telemetrySource = TelemetrySource.UNKNOWN,
            ouiVendor = ouiVendor,
            formFactor = inferFormFactor(null, cleanBtName),
        )
    }

    private fun EarbudsCatalogEntry.toResolved(
        matchedBy: String,
        stage: IdentificationStage,
        confidenceScore: Float,
        telemetrySource: TelemetrySource,
        ouiVendor: String?,
    ) = ResolvedEarbudsIdentity(
        isCatalogMatch = true,
        displayName = displayName,
        brand = brand,
        modelId = modelId,
        vendorId = vendorId,
        artworkKind = artworkKind(),
        matchedBy = matchedBy,
        sourceUrl = sourceUrl,
        lastVerifiedDate = lastVerifiedDate,
        hasChargingCase = hasChargingCase,
        supportsHardwareAnc = supportsHardwareAnc,
        stage = stage,
        confidenceScore = confidenceScore,
        telemetrySource = telemetrySource,
        ouiVendor = ouiVendor,
        imageUrl = imageUrl,
        imageLicense = imageLicense,
        imageAttribution = imageAttribution,
        supportedCodecs = supportedCodecs,
        publishedFirmwareVersion = publishedFirmwareVersion,
        firmwareSourceUrl = firmwareSourceUrl,
        images = images,
        formFactor = inferFormFactor(artworkKey, displayName),
    )
}
