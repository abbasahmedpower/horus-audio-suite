package com.horus.audiocompanion

import com.horus.audiocompanion.bluetooth.DeviceIdentityEvaluator
import com.horus.audiocompanion.bluetooth.IdentityConfidence
import com.horus.earbudscore.CanonicalCatalogLoader
import com.horus.earbudscore.DeviceIdentitySignals
import com.horus.earbudscore.IdentityMatchOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DeviceIdentityEvaluatorTest {

    @Test
    fun neverIdentifiesRedmiFromFastPairUuidAlone() {
        val res = DeviceIdentityEvaluator.assess(
            deviceName = null,
            hasFastPairServiceUuid = true,
            fastPairModelIdHex = null,
            manufacturerIds = emptySet(),
        )
        assertEquals(IdentityConfidence.UNKNOWN_BLUETOOTH_DEVICE, res.confidence)
        assertNull(res.modelNumber)
    }

    @Test
    fun legacyAssessKeepsNameOnlyRedmiMatchProvisionalWithoutCatalog() {
        val res = DeviceIdentityEvaluator.assess(
            deviceName = "Redmi Buds 4 Lite",
            hasFastPairServiceUuid = true,
            fastPairModelIdHex = null,
            manufacturerIds = setOf(DeviceIdentityEvaluator.XIAOMI_MANUFACTURER_ID),
        )
        // R11 Truthfulness policy: legacy assess() has no canonical catalog, so name +
        // generic 0xFE2C + Xiaomi company ID stays PROBABLE and modelNumber stays null.
        assertEquals(IdentityConfidence.PROBABLE_REDMI_BUDS_4_LITE, res.confidence)
        assertNull(res.modelNumber)
    }

    @Test
    fun confirmsRedmiViaUnifiedCanonicalCatalogWithVerifiedFastPairAndSdpSignals() {
        val catalogFile = File("src/main/assets/device_catalog/universal_models_v1.json")
        assertTrue("Canonical catalog asset must exist at ${catalogFile.path}", catalogFile.exists())
        val catalog = CanonicalCatalogLoader.parse(catalogFile.readText(Charsets.UTF_8))
        assertTrue("Canonical catalog must be authoritative", catalog.isAuthoritative)

        val match = DeviceIdentityEvaluator.assessUnified(
            signals = DeviceIdentitySignals(
                advertisedName = "Redmi Buds 4 Lite",
                hasFastPairServiceUuid = true,
                fastPairModelIdHex = "08c750",
                manufacturerIds = setOf(DeviceIdentityEvaluator.XIAOMI_MANUFACTURER_ID),
                sdpVendorIds = setOf(0x02B0),
                sdpProductIds = setOf(0x042C),
            ),
            catalog = catalog,
        )
        assertTrue(
            "Expected exact model match from canonical catalog, got ${match.outcome}",
            match.outcome == IdentityMatchOutcome.EXACT_MODEL_AND_REVISION ||
                match.outcome == IdentityMatchOutcome.EXACT_MODEL_UNKNOWN_REVISION,
        )
        val legacy = DeviceIdentityEvaluator.toLegacyAssessment(match)
        assertEquals(IdentityConfidence.CONFIRMED_REDMI_BUDS_4_LITE, legacy.confidence)
        assertEquals("M2231E1", legacy.modelNumber)
    }

    @Test
    fun classifiesUnknownXiaomiAndConflictingIdentities() {
        val xiaomi = DeviceIdentityEvaluator.assess(
            deviceName = "Xiaomi Buds",
            hasFastPairServiceUuid = false,
            fastPairModelIdHex = null,
            manufacturerIds = setOf(DeviceIdentityEvaluator.XIAOMI_MANUFACTURER_ID),
        )
        assertEquals(IdentityConfidence.UNKNOWN_XIAOMI_DEVICE, xiaomi.confidence)

        val conflict = DeviceIdentityEvaluator.assess(
            deviceName = "Redmi Buds 4 Lite",
            hasFastPairServiceUuid = false,
            fastPairModelIdHex = null,
            manufacturerIds = emptySet(),
            classicBondedName = "Galaxy Buds2",
        )
        assertEquals(IdentityConfidence.CONFLICTING_IDENTITY, conflict.confidence)
    }
}
