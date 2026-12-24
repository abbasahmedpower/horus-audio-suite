package com.horus.audiocompanion.bluetooth

import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.earbudscore.AppleContinuityCoreAdapter
import com.horus.earbudscore.BatteryComponent
import com.horus.earbudscore.BatteryFreshness
import com.horus.earbudscore.CapabilitySupportState
import com.horus.earbudscore.CaseOpenPopupStateMachine
import com.horus.earbudscore.ChargingCaseType
import com.horus.earbudscore.DeviceIdentityConfidence
import com.horus.earbudscore.NearbyPopupObservation
import com.horus.earbudscore.PopupDecision
import com.horus.earbudscore.StandardFastPairParser
import com.horus.earbudscore.VisualAssetResolutionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UniversalCompanionBridgeTest {

    private fun loadCatalogFromRepoAsset(): UniversalCatalogDocument {
        val candidates = listOf(
            File("src/main/assets/${UniversalModelCatalogLoader.ASSET_PATH}"),
            File("app/src/main/assets/${UniversalModelCatalogLoader.ASSET_PATH}"),
        )
        val file = candidates.first { it.isFile }
        return UniversalModelCatalogLoader.parse(file.readText())
    }

    @Test
    fun differentialParity_fastPairDecoderMatchesEarbudsCoreStandardParser() {
        val vectors = listOf(
            byteArrayOf(),
            byteArrayOf(0x00, 0x50),
            byteArrayOf(0x08, 0xC7.toByte(), 0x50),
            byteArrayOf(0x00, 0x33, 0x50, 0xE4.toByte(), 0x7F),
            byteArrayOf(0x00, 0x34, 0x7F, 0x7F, 0x7F),
            byteArrayOf(0x00, 0x33, 0x7F, 0x7F, 0x7F, 0x33, 0x55, 0xD2.toByte(), 0x7F),
            byteArrayOf(0x00, 0x53, 0x50, 0x50),
            byteArrayOf(0x00, 0x43, 0x50, 0x50, 0x50, 0x50),
        )

        vectors.forEach { bytes ->
            val appRes = FastPairDecoder.decode(bytes)
            val coreRes = StandardFastPairParser.parse(bytes, observedAtEpochMs = 1_000L)
            val byComp = coreRes.batteryReadings.associateBy { it.component }

            assertEquals(byComp[BatteryComponent.LEFT_EARBUD]?.percent, appRes.left?.levelPercent)
            assertEquals(byComp[BatteryComponent.LEFT_EARBUD]?.isCharging, appRes.left?.charging)
            assertEquals(byComp[BatteryComponent.RIGHT_EARBUD]?.percent, appRes.right?.levelPercent)
            assertEquals(byComp[BatteryComponent.RIGHT_EARBUD]?.isCharging, appRes.right?.charging)
            assertEquals(byComp[BatteryComponent.CHARGING_CASE]?.percent, appRes.caseSlot?.levelPercent)
            assertEquals(byComp[BatteryComponent.CHARGING_CASE]?.isCharging, appRes.caseSlot?.charging)
        }
    }

    @Test
    fun differentialParity_appleContinuityMatchesCoreAdapterIncluding0x0FUnknown() {
        val core = AppleContinuityCoreAdapter()
        val airpodsPro2WithUnknownCase = byteArrayOf(
            0x07, 0x19, 0x01, 0x14, 0x20, 0x20,
            0x86.toByte(), 0x5F, 0x01,
        )
        val appRes = AppleContinuityDecoder.decode(airpodsPro2WithUnknownCase)
        val coreRes = core.parseTelemetry(airpodsPro2WithUnknownCase, observedAtEpochMs = 1_000L)
        val byComp = coreRes.batteryReadings.associateBy { it.component }

        assertEquals(AppleContinuityStatus.SUCCESS, appRes.status)
        assertTrue(coreRes.accepted)
        assertEquals(byComp[BatteryComponent.LEFT_EARBUD]?.percent, appRes.left?.levelPercent)
        assertEquals(byComp[BatteryComponent.LEFT_EARBUD]?.isCharging, appRes.left?.charging)
        assertEquals(byComp[BatteryComponent.RIGHT_EARBUD]?.percent, appRes.right?.levelPercent)
        assertEquals(byComp[BatteryComponent.RIGHT_EARBUD]?.isCharging, appRes.right?.charging)
        assertNull("0x0F nibble must yield null percent", appRes.caseSlot?.levelPercent)
        assertNull("0x0F nibble must yield null charging", appRes.caseSlot?.charging)
        assertNull(byComp[BatteryComponent.CHARGING_CASE]?.percent)
        assertNull(byComp[BatteryComponent.CHARGING_CASE]?.isCharging)

        // Malformed & non-proximity parity
        val nonProximity = byteArrayOf(0x10, 0x05, 0x01, 0x02)
        assertEquals(AppleContinuityStatus.NOT_PROXIMITY_PAIRING, AppleContinuityDecoder.decode(nonProximity).status)
        assertFalse(core.parseTelemetry(nonProximity, 1_000L).accepted)

        val shortProximity = byteArrayOf(0x07, 0x05, 0x01)
        assertEquals(AppleContinuityStatus.MALFORMED_SHORT, AppleContinuityDecoder.decode(shortProximity).status)
        assertFalse(core.parseTelemetry(shortProximity, 1_000L).accepted)
    }

    @Test
    fun universalBridge_loadsCatalog_redmiCaseNotExposed_boseResearchOnly_unknownReadOnly() {
        val catalog = loadCatalogFromRepoAsset()
        assertEquals(1, catalog.schemaVersion)
        assertTrue(catalog.models.size >= 3)

        val bridge = UniversalCompanionBridge(catalog)
        val now = 1_700_000_000_000L

        // 1) Redmi Buds 4 Lite (08c750): OWNER_DEVICE_VERIFIED, CASE_BATTERY_NOT_EXPOSED
        val redmiSnap = AuthoritativeBatterySnapshot(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Redmi Buds 4 Lite",
            modelNumber = "M2231E1",
            fastPairModelIdHex = "08c750",
            connectionState = HorusConnectionState.CONNECTED,
            leftPercent = 90,
            leftCharging = false,
            rightPercent = 80,
            rightCharging = false,
            casePercent = null,
            batteryTelemetrySource = TelemetrySource.FAST_PAIR_ADVERTISEMENT,
            lastUpdatedEpochMs = now - 5_000L,
        )
        val redmiState = bridge.evaluate(redmiSnap, nowEpochMs = now)
        assertEquals(DeviceIdentityConfidence.EXACT_MODEL_VERIFIED, redmiState.identityConfidence)
        assertEquals(UniversalDeviceVerificationMode.REAL_DEVICE, redmiState.verificationMode)
        assertEquals(ChargingCaseType.CASE_BATTERY_NOT_EXPOSED, redmiState.chargingCaseType)
        assertEquals(BatteryFreshness.LIVE, redmiState.leftBattery?.freshness)
        assertEquals(90, redmiState.leftBattery?.percent)
        assertEquals(BatteryFreshness.NOT_SUPPORTED, redmiState.caseBattery?.freshness)
        assertNull(redmiState.caseBattery?.percent)
        assertEquals(CapabilitySupportState.UNSUPPORTED_BY_HARDWARE, redmiState.hardwareAncState)
        assertEquals(VisualAssetResolutionLevel.LEVEL_A_BUNDLED, redmiState.visualAsset.resolutionLevel)
        assertTrue(redmiState.isReadOnly)
        assertFalse("Device key must never expose raw MAC", redmiState.deviceKey.contains("aa:bb", ignoreCase = true))

        // 2) Bose NC 700 (cd8256): RESEARCH_ONLY / PROBABLE, single headphone reading never fabricates L/R/Case
        val boseSnap = AuthoritativeBatterySnapshot(
            deviceAddress = "AA:BB:CC:DD:EE:02",
            deviceName = "Bose NC 700",
            fastPairModelIdHex = "cd8256",
            connectionState = HorusConnectionState.CONNECTED,
            batteryTelemetrySource = TelemetrySource.GATT_STANDARD_BAS,
            lastUpdatedEpochMs = now - 60_000L,
        )
        val boseState = bridge.evaluate(boseSnap, nowEpochMs = now, singleGenericPercent = 75)
        assertEquals(DeviceIdentityConfidence.PROBABLE_MODEL, boseState.identityConfidence)
        assertEquals(UniversalDeviceVerificationMode.RESEARCH_ONLY_PROBABLE, boseState.verificationMode)
        assertEquals(75, boseState.singleHeadphoneBattery?.percent)
        assertEquals(BatteryFreshness.RECENT, boseState.singleHeadphoneBattery?.freshness)
        assertNull("Single generic headphone must not fabricate Left", boseState.leftBattery)
        assertNull("Single generic headphone must not fabricate Right", boseState.rightBattery)
        assertNull("Single generic headphone must not fabricate Case", boseState.caseBattery)
        assertTrue(boseState.isReadOnly)

        // 3) Unknown device: UNVERIFIED_READ_ONLY, vector fallback unless custom user photo provided
        val unknownSnap = AuthoritativeBatterySnapshot(
            deviceAddress = "AA:BB:CC:DD:EE:99",
            deviceName = "Generic Headset XYZ",
            connectionState = HorusConnectionState.DISCONNECTED,
        )
        val unknownState = bridge.evaluate(unknownSnap, nowEpochMs = now)
        assertEquals(DeviceIdentityConfidence.GENERIC_AUDIO_DEVICE, unknownState.identityConfidence)
        assertEquals(UniversalDeviceVerificationMode.UNVERIFIED_READ_ONLY, unknownState.verificationMode)
        assertEquals(VisualAssetResolutionLevel.LEVEL_C_VECTOR_FALLBACK, unknownState.visualAsset.resolutionLevel)
        assertTrue(unknownState.isReadOnly)

        val withPhoto = bridge.evaluate(unknownSnap, nowEpochMs = now, userPhotoPath = "/data/local/custom.img")
        assertEquals(VisualAssetResolutionLevel.LEVEL_D_USER_PHOTO, withPhoto.visualAsset.resolutionLevel)
        assertTrue(withPhoto.hasUserCustomPhoto)
    }

    @Test
    fun caseOpenPopupStateMachine_deduplicatesAndProtectsAgainstUntrustedNeighbors() {
        val sm = CaseOpenPopupStateMachine(reopenCooldownMs = 20_000L, staleTimeoutMs = 60_000L)
        val t0 = 100_000L

        assertEquals(
            PopupDecision.SUPPRESS_NEIGHBOR_UNTRUSTED,
            sm.onObservation(NearbyPopupObservation("neighbor-1", isBondedOrUserConfirmed = false, lidOpen = true, observedAtEpochMs = t0)),
        )
        assertEquals(
            PopupDecision.SHOW_POPUP,
            sm.onObservation(NearbyPopupObservation("my-buds", isBondedOrUserConfirmed = true, lidOpen = true, observedAtEpochMs = t0)),
        )
        assertEquals(
            PopupDecision.UPDATE_EXISTING_POPUP,
            sm.onObservation(NearbyPopupObservation("my-buds", isBondedOrUserConfirmed = true, lidOpen = true, observedAtEpochMs = t0 + 5_000L)),
        )
        sm.onUserDismissed("my-buds", t0 + 6_000L)
        assertEquals(
            PopupDecision.SUPPRESS_DUPLICATE,
            sm.onObservation(NearbyPopupObservation("my-buds", isBondedOrUserConfirmed = true, lidOpen = true, observedAtEpochMs = t0 + 10_000L)),
        )
        assertEquals(
            PopupDecision.SHOW_POPUP,
            sm.onObservation(NearbyPopupObservation("my-buds", isBondedOrUserConfirmed = true, lidOpen = true, observedAtEpochMs = t0 + 30_000L)),
        )
        assertEquals(
            PopupDecision.DISMISS_CASE_CLOSED,
            sm.onObservation(NearbyPopupObservation("my-buds", isBondedOrUserConfirmed = true, lidOpen = false, observedAtEpochMs = t0 + 35_000L)),
        )
    }

    @Test
    fun universalBridge_sanitizesMinusOneAnd127SentinelsWithoutThrowing() {
        val catalog = loadCatalogFromRepoAsset()
        val bridge = UniversalCompanionBridge(catalog)
        val now = 1_700_000_000_000L

        val sentinelMinusOneSnap = AuthoritativeBatterySnapshot(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Redmi Buds 4 Lite",
            modelNumber = "M2231E1",
            fastPairModelIdHex = "08c750",
            connectionState = HorusConnectionState.CONNECTED,
            leftPercent = -1,
            rightPercent = 127,
            casePercent = -1,
            batteryTelemetrySource = TelemetrySource.FAST_PAIR_ADVERTISEMENT,
            lastUpdatedEpochMs = now - 1_000L,
        )
        val state1 = bridge.evaluate(sentinelMinusOneSnap, nowEpochMs = now)
        assertNull("left=-1 sentinel must sanitize to null", state1.leftBattery?.percent)
        assertNull("right=127 sentinel must sanitize to null", state1.rightBattery?.percent)
        assertNull("case=-1 sentinel must sanitize to null", state1.caseBattery?.percent)

        val genericSentinelSnap = AuthoritativeBatterySnapshot(
            deviceAddress = "AA:BB:CC:DD:EE:05",
            deviceName = "Generic Headset",
            connectionState = HorusConnectionState.CONNECTED,
            leftPercent = 127,
            rightPercent = -1,
            casePercent = 127,
            batteryTelemetrySource = TelemetrySource.GATT_STANDARD_BAS,
            lastUpdatedEpochMs = now - 1_000L,
        )
        val state2 = bridge.evaluate(genericSentinelSnap, nowEpochMs = now)
        assertNull(state2.leftBattery?.percent)
        assertNull(state2.rightBattery?.percent)
        assertNull(state2.caseBattery?.percent)
    }
}
