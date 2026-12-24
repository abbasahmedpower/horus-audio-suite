package com.horus.audiocompanion.bluetooth

import com.horus.audiocompanion.capability.CapabilityAccessMode
import com.horus.audiocompanion.capability.DeviceCapabilityPackParser
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.earbudscore.CanonicalCatalogLoader
import com.horus.earbudscore.CapabilityState
import com.horus.earbudscore.DeviceIdentitySignals
import com.horus.earbudscore.EvidenceLevel
import com.horus.earbudscore.IdentityMatchOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * R11-WP01 Layer B Repository Integration Tests:
 * - Single-source catalog consolidation parity (zero drift across canonical & legacy projections)
 * - UniversalCompanionBridge R11 identity match outcomes & per-capability evidence exposure
 * - Backward-compatible DeviceIdentityEvaluator unified projection
 */
class R11CatalogConsolidationAndIdentityBridgeTest {

    private fun assetFile(relativePath: String): File {
        val candidates = listOf(
            File("src/main/assets/$relativePath"),
            File("app/src/main/assets/$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Asset $relativePath not found from ${File(".").absolutePath}")
    }

    @Test
    fun singleSourceCatalogBridge_eliminatesDriftAcrossLegacyEarbudsAndCapabilityViews() {
        val canonical = CanonicalCatalogLoader.parse(
            assetFile(CanonicalCatalogLoader.CANONICAL_ASSET_PATH).readText(Charsets.UTF_8),
        )
        assertTrue("Canonical catalog must have zero validation issues", canonical.validationIssues.isEmpty())

        val projectedLegacyCatalog = CanonicalCatalogBridge.toLegacyEarbudsCatalog(canonical)
        val projectedLegacyPacks = CanonicalCatalogBridge.toLegacyCapabilityPacks(canonical)
        assertEquals(0, projectedLegacyCatalog.rejectedInvalidCount)

        // Compare against legacy mirror files to verify zero silent drift on shared models
        val mirrorEarbuds = EarbudsCatalogParser.parse(assetFile("earbuds_catalog.json").readText(Charsets.UTF_8))
        val mirrorPacks = DeviceCapabilityPackParser.parse(assetFile("device_capabilities_registry.json").readText(Charsets.UTF_8))

        mirrorEarbuds.entries.forEach { legacyEntry ->
            val projected = projectedLegacyCatalog.entries.firstOrNull {
                it.modelId.equals(legacyEntry.modelId, ignoreCase = true)
            }
            assertNotNull("Canonical projection missing legacy model ${legacyEntry.modelId}", projected)
            assertEquals(legacyEntry.fastPairModelId, projected!!.fastPairModelId)
            assertEquals(legacyEntry.vendorId, projected.vendorId)
            assertEquals(legacyEntry.sdpVendorId, projected.sdpVendorId)
            assertEquals(legacyEntry.displayName, projected.displayName)
        }

        val projectedRedmiCaps = DeviceCapabilityPackParser.capabilitiesForModel(projectedLegacyPacks, "M2231E1")
            .associateBy { it.capabilityId }
        val mirrorRedmiCaps = DeviceCapabilityPackParser.capabilitiesForModel(mirrorPacks, "M2231E1")
            .associateBy { it.capabilityId }

        assertEquals(CapabilityAccessMode.READABLE, projectedRedmiCaps["passive_fast_pair_battery"]?.accessMode)
        assertEquals(mirrorRedmiCaps["gatt_battery_service_0x180f"]?.accessMode, projectedRedmiCaps["gatt_battery_service_0x180f"]?.accessMode)
        assertEquals(mirrorRedmiCaps["gatt_device_info_0x180a"]?.accessMode, projectedRedmiCaps["gatt_device_info_0x180a"]?.accessMode)
        assertEquals(CapabilityAccessMode.UNSUPPORTED, projectedRedmiCaps["firmware_flashing"]?.accessMode)
        assertEquals(CapabilityAccessMode.READABLE, projectedRedmiCaps["classic_spp_0x1101"]?.accessMode)
    }

    @Test
    fun universalCompanionBridge_exposesR11IdentityOutcomesAndPerCapabilityEvidence() {
        val raw = assetFile(UniversalModelCatalogLoader.ASSET_PATH).readText(Charsets.UTF_8)
        val catalog = UniversalModelCatalogLoader.parse(raw)
        val bridge = UniversalCompanionBridge(catalog)
        val now = 1_700_000_000_000L

        // Redmi M2231E1 with revision + Fast Pair ID -> EXACT_MODEL_AND_REVISION + E4_VALIDATED
        val redmiState = bridge.evaluate(
            AuthoritativeBatterySnapshot(
                deviceAddress = "AA:BB:CC:DD:EE:01",
                deviceName = "Redmi Buds 4 Lite",
                modelNumber = "M2231E1",
                fastPairModelIdHex = "08c750",
                connectionState = HorusConnectionState.CONNECTED,
                leftPercent = 85,
                rightPercent = 80,
                batteryTelemetrySource = TelemetrySource.FAST_PAIR_ADVERTISEMENT,
                lastUpdatedEpochMs = now - 2_000L,
            ),
            nowEpochMs = now,
        )
        assertEquals(IdentityMatchOutcome.EXACT_MODEL_AND_REVISION, redmiState.identityMatchOutcome)
        assertEquals(EvidenceLevel.E4_VALIDATED, redmiState.identityEvidenceLevel)
        assertEquals(CapabilityState.UNSUPPORTED, redmiState.capabilityEvidence["gatt_device_info_0x180a"]?.state)
        assertEquals(CapabilityState.BLOCKED_BY_SECURITY, redmiState.capabilityEvidence["firmware_flashing"]?.state)

        // Conflicting signal (Redmi name + Bose Fast Pair ID) -> CONFLICTING_IDENTITY_EVIDENCE + UNVERIFIED_READ_ONLY
        val conflictState = bridge.evaluate(
            AuthoritativeBatterySnapshot(
                deviceAddress = "AA:BB:CC:DD:EE:09",
                deviceName = "Redmi Buds 4 Lite",
                fastPairModelIdHex = "cd8256",
                connectionState = HorusConnectionState.CONNECTED,
            ),
            nowEpochMs = now,
        )
        assertEquals(IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE, conflictState.identityMatchOutcome)
        assertEquals(UniversalDeviceVerificationMode.UNVERIFIED_READ_ONLY, conflictState.verificationMode)
        assertNull(conflictState.catalogModelId)
    }

    @Test
    fun deviceIdentityEvaluator_unifiedBridgePreservesLegacySemantics() {
        val canonical = CanonicalCatalogLoader.parse(
            assetFile(CanonicalCatalogLoader.CANONICAL_ASSET_PATH).readText(Charsets.UTF_8),
        )
        val match = DeviceIdentityEvaluator.assessUnified(
            DeviceIdentitySignals(
                advertisedName = "Redmi Buds 4 Lite",
                fastPairModelIdHex = "08c750",
                manufacturerIds = setOf(DeviceIdentityEvaluator.XIAOMI_MANUFACTURER_ID),
                sdpVendorIds = setOf(0x02B0),
                sdpProductIds = setOf(0x042C),
            ),
            canonical,
        )
        assertEquals(IdentityMatchOutcome.EXACT_MODEL_AND_REVISION, match.outcome)
        val legacy = DeviceIdentityEvaluator.toLegacyAssessment(match)
        assertEquals(IdentityConfidence.CONFIRMED_REDMI_BUDS_4_LITE, legacy.confidence)
        assertEquals("M2231E1", legacy.modelNumber)

        val conflict = DeviceIdentityEvaluator.assessUnified(
            DeviceIdentitySignals(
                advertisedName = "Redmi Buds 4 Lite",
                classicBondedName = "Galaxy Buds2",
            ),
            canonical,
        )
        assertEquals(IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE, conflict.outcome)
        assertEquals(IdentityConfidence.CONFLICTING_IDENTITY, DeviceIdentityEvaluator.toLegacyAssessment(conflict).confidence)
    }
}
