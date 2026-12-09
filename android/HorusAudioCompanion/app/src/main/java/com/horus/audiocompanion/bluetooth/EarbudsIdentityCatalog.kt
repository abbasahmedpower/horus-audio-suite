package com.horus.audiocompanion.bluetooth

import android.content.Context
import com.horus.audiocompanion.media.iptv.HorusIptvParser
import com.horus.audiocompanion.media.iptv.HorusMiniJson

enum class EarbudsArtworkKind {
    REDMI_BUDS_4_LITE,
    GENERIC_FALLBACK,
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
) {
    fun artworkKind(): EarbudsArtworkKind = when (artworkKey.lowercase()) {
        "redmi_buds_4_lite" -> EarbudsArtworkKind.REDMI_BUDS_4_LITE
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
            )
        }

        return EarbudsCatalogLoadResult(
            schemaVersion = schemaVersion,
            catalogVersion = catalogVersion,
            entries = valid,
            rejectedInvalidCount = rejected,
        )
    }

    fun loadFromAssets(context: Context, assetName: String = "earbuds_catalog.json"): EarbudsCatalogLoadResult =
        runCatching {
            val raw = context.assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
            parse(raw)
        }.getOrElse {
            EarbudsCatalogLoadResult(0, "", emptyList(), 0)
        }
}

/**
 * Clean-room Earbuds Identity Resolver enforcing Honesty Rule H2:
 * - Matches ONLY by exact 24-bit Fast Pair Model ID OR exact full BT device name (never partial substring guessing).
 * - Unknown devices return generic fallback artwork + real unmodified BT name only.
 */
class EarbudsIdentityResolver(
    private val catalog: List<EarbudsCatalogEntry>,
) {
    fun resolve(
        bluetoothName: String?,
        fastPairModelIdHex: String? = null,
        manufacturerIds: Set<Int> = emptySet(),
    ): ResolvedEarbudsIdentity {
        val cleanBtName = bluetoothName?.trim().orEmpty()
        val normFpId = fastPairModelIdHex?.trim()?.lowercase()?.removePrefix("0x")
            ?.takeIf { it.matches(Regex("^[0-9a-f]{6}$")) }

        // 1) Highest confidence: exact 24-bit Fast Pair Model ID match
        if (normFpId != null) {
            val fpMatch = catalog.firstOrNull { it.fastPairModelId == normFpId }
            if (fpMatch != null) {
                return fpMatch.toResolved(matchedBy = "Fast Pair Model ID (0x${normFpId.uppercase()})")
            }
        }

        // 2) Exact full Bluetooth name match (NO partial substring guessing per H2!)
        if (cleanBtName.isNotEmpty()) {
            val exactNameMatch = catalog.firstOrNull { entry ->
                entry.exactBtNames.any { it.equals(cleanBtName, ignoreCase = true) }
            }
            if (exactNameMatch != null) {
                val vidMatched = exactNameMatch.vendorIdInt()?.let { it in manufacturerIds } == true ||
                    exactNameMatch.sdpVendorIdInt()?.let { it in manufacturerIds } == true
                val reason = if (vidMatched) {
                    "Exact BT name + Vendor ID (${exactNameMatch.vendorId})"
                } else {
                    "Exact BT name"
                }
                return exactNameMatch.toResolved(matchedBy = reason)
            }
        }

        // 3) Unknown model -> Generic fallback artwork + real BT name ONLY (Honesty Rule H2)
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
        )
    }

    private fun EarbudsCatalogEntry.toResolved(matchedBy: String) = ResolvedEarbudsIdentity(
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
    )
}
