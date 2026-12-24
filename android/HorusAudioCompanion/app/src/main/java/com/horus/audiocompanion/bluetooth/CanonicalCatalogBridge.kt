package com.horus.audiocompanion.bluetooth

import android.content.Context
import com.horus.audiocompanion.capability.CapabilityAccessMode
import com.horus.audiocompanion.capability.DeviceCapabilityRecord
import com.horus.audiocompanion.capability.DeviceCapabilityStatus
import com.horus.audiocompanion.capability.DevicePackCapabilities
import com.horus.earbudscore.CanonicalCatalogDocument
import com.horus.earbudscore.CanonicalCatalogLoader
import com.horus.earbudscore.CanonicalCatalogStatus
import com.horus.earbudscore.CanonicalModelRecord
import com.horus.earbudscore.CapabilityState
import com.horus.earbudscore.DeviceCapabilityId
import com.horus.earbudscore.DeviceFormFactor

/**
 * R11-WP01 Single-Source Catalog Bridge.
 *
 * Loads `assets/device_catalog/universal_models_v1.json` once via `:earbuds-core`
 * [CanonicalCatalogLoader] and projects legacy `EarbudsCatalogEntry` and
 * `DevicePackCapabilities` views from that single canonical source so there is
 * zero silent drift between legacy and universal runtime readers.
 */
object CanonicalCatalogBridge {

    fun loadCanonicalFromAssets(context: Context): CanonicalCatalogDocument {
        val raw = runCatching {
            context.assets.open(CanonicalCatalogLoader.CANONICAL_ASSET_PATH)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
        }.getOrNull() ?: return CanonicalCatalogDocument(
            0, "", emptyList(), listOf("Canonical catalog asset missing"),
            CanonicalCatalogStatus.CANONICAL_CATALOG_MISSING,
        )
        return CanonicalCatalogLoader.parse(raw)
    }

    fun toLegacyEarbudsCatalog(doc: CanonicalCatalogDocument): EarbudsCatalogLoadResult {
        if (!doc.isAuthoritative) {
            return EarbudsCatalogLoadResult(
                schemaVersion = doc.schemaVersion,
                catalogVersion = doc.catalogVersion,
                entries = emptyList(),
                rejectedInvalidCount = doc.validationIssues.size,
            )
        }
        val entries = doc.models
            .filter {
                !it.verificationState.equals("UNTESTED_FAMILY", ignoreCase = true)
            }
            .mapNotNull { model -> model.toLegacyEarbudsEntry() }
        return EarbudsCatalogLoadResult(
            schemaVersion = doc.schemaVersion,
            catalogVersion = doc.catalogVersion,
            entries = entries,
            rejectedInvalidCount = 0,
        )
    }

    fun toLegacyCapabilityPacks(doc: CanonicalCatalogDocument): List<DevicePackCapabilities> =
        if (!doc.isAuthoritative) emptyList() else doc.models
            .filter {
                !it.verificationState.equals("UNTESTED_FAMILY", ignoreCase = true)
            }
            .map { model ->
                val records = model.capabilityEvidence.allRecords().map { ev ->
                    val access = mapAccessMode(ev.state)
                    val status = mapLegacyStatus(ev.state)
                    val source = mapAppTelemetrySource(ev.protocolOrTransport)
                    DeviceCapabilityRecord(
                        capabilityId = ev.capabilityKey,
                        deviceModel = model.definition.marketingModelName,
                        firmwareVersion = model.publishedFirmwareVersion,
                        evidenceSource = ev.notes.ifEmpty { "Canonical R11 catalog (${ev.evidenceLevel.name})" },
                        verificationMethod = ev.protocolOrTransport ?: ev.evidenceLevel.name,
                        status = status,
                        lastVerifiedTimestamp = ev.verifiedDateIso,
                        accessMode = access,
                        telemetrySource = source,
                        evidenceFile = ev.captureReference,
                    )
                }
                val resolvedModelId = model.legacyModelId ?: model.definition.catalogModelId
                DevicePackCapabilities(
                    packId = model.definition.catalogModelId.lowercase(),
                    modelId = resolvedModelId,
                    displayName = model.definition.marketingModelName,
                    capabilities = records,
                )
            }

    private fun CanonicalModelRecord.toLegacyEarbudsEntry(): EarbudsCatalogEntry? {
        val primaryVendorHex = definition.companyIds.firstOrNull()?.let { "0x%04X".format(it) } ?: return null
        val sourceUrlSafe = sourceUrl?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return null
        val verifiedDate = lastVerifiedDate?.takeIf { it.matches(Regex("""^\d{4}-\d{2}-\d{2}$""")) } ?: return null
        val sdpHex = definition.pnpVendorIds.firstOrNull()?.let { "0x%04X".format(it) }
        val fpId = definition.fastPairModelIds.firstOrNull()
        val hasAnc = definition.declaredCapabilities[DeviceCapabilityId.AUDIO_HARDWARE_ANC]?.supportState
            ?.let { it == com.horus.earbudscore.CapabilitySupportState.SUPPORTED_AND_VERIFIED || it == com.horus.earbudscore.CapabilitySupportState.NEEDS_OFFICIAL_APP }
            ?: false
        val hasCase = definition.formFactor != DeviceFormFactor.OVER_EAR_HEADPHONE &&
            definition.formFactor != DeviceFormFactor.NECKBAND &&
            definition.formFactor != DeviceFormFactor.SPEAKER
        val formFactorLegacy = when (definition.formFactor) {
            DeviceFormFactor.OVER_EAR_HEADPHONE -> EarbudsFormFactor.OVER_EAR
            DeviceFormFactor.IN_EAR_TWS,
            DeviceFormFactor.STEM_TWS,
            -> EarbudsFormFactor.IN_EAR
            else -> EarbudsFormFactor.UNKNOWN
        }
        return EarbudsCatalogEntry(
            modelId = legacyModelId ?: definition.catalogModelId,
            fastPairModelId = fpId,
            vendorId = primaryVendorHex,
            sdpVendorId = sdpHex,
            brand = definition.manufacturer,
            displayName = definition.marketingModelName,
            exactBtNames = exactBtNames,
            artworkKey = artworkKey,
            hasChargingCase = hasCase,
            supportsFastPairBatteryTlv = fpId != null,
            supportsHardwareAnc = hasAnc,
            sourceUrl = sourceUrlSafe,
            lastVerifiedDate = verifiedDate,
            notes = provenanceNotes,
            imageUrl = null,
            imageLicense = definition.visualAssets.firstOrNull()?.license,
            imageAttribution = "HORUS Audio Suite canonical catalog",
            supportedCodecs = supportedCodecs,
            publishedFirmwareVersion = publishedFirmwareVersion,
            firmwareSourceUrl = firmwareSourceUrl,
            formFactor = formFactorLegacy,
        )
    }

    private fun mapAccessMode(state: CapabilityState): CapabilityAccessMode = when (state) {
        CapabilityState.VALIDATED,
        CapabilityState.VERIFIED,
        CapabilityState.OBSERVED,
        CapabilityState.PARTIAL,
        -> CapabilityAccessMode.READABLE
        CapabilityState.UNSUPPORTED,
        CapabilityState.BLOCKED_BY_HARDWARE,
        CapabilityState.BLOCKED_BY_FIRMWARE,
        CapabilityState.BLOCKED_BY_SECURITY,
        -> CapabilityAccessMode.UNSUPPORTED
        else -> CapabilityAccessMode.UNKNOWN
    }

    private fun mapLegacyStatus(state: CapabilityState): DeviceCapabilityStatus = when (state) {
        CapabilityState.VERIFIED,
        CapabilityState.VALIDATED,
        -> DeviceCapabilityStatus.VERIFIED_SUPPORTED
        CapabilityState.OBSERVED -> DeviceCapabilityStatus.OBSERVED_ONLY
        CapabilityState.PARTIAL -> DeviceCapabilityStatus.PARTIALLY_SUPPORTED
        CapabilityState.UNSUPPORTED,
        CapabilityState.BLOCKED_BY_HARDWARE,
        CapabilityState.BLOCKED_BY_FIRMWARE,
        CapabilityState.BLOCKED_BY_SECURITY,
        -> DeviceCapabilityStatus.VERIFIED_UNSUPPORTED
        CapabilityState.NOT_TESTED -> DeviceCapabilityStatus.NOT_TESTED
        else -> DeviceCapabilityStatus.UNKNOWN
    }

    private fun mapAppTelemetrySource(protocol: String?): TelemetrySource {
        val norm = protocol?.uppercase().orEmpty()
        return when {
            norm.contains("FAST_PAIR") -> TelemetrySource.FAST_PAIR_ADVERTISEMENT
            norm.contains("GATT") && norm.contains("DIS") -> TelemetrySource.GATT_STANDARD_DIS
            norm.contains("GATT") -> TelemetrySource.GATT_STANDARD_BAS
            norm.contains("A2DP") || norm.contains("HFP") || norm.contains("AUDIO_MANAGER") -> TelemetrySource.AUDIO_MANAGER_HEADSET
            norm.contains("RFCOMM") || norm.contains("VENDOR") || norm.contains("APPLE") -> TelemetrySource.VENDOR_PROTOCOL
            else -> TelemetrySource.UNKNOWN
        }
    }
}
