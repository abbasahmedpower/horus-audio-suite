package com.horus.earbudscore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassiveResearchFoundationTest {
    @Test fun advertisementSerializationIsDeterministicAndRedacted() {
        val record = PassiveBleAdvertisementRecord(3L, PassiveResearchPrivacy.hashTransportIdentifier("AA:BB:CC:DD:EE:FF", "test"), -55, manufacturerData = mapOf(0x1234 to byteArrayOf(1, 2, 3)), localName = "buds")
        val json = PassiveResearchCaptureBundle(4L, listOf(record)).toDeterministicJson()
        assertTrue(json.contains("4660")); assertTrue(json.contains("010203")); assertFalse(json.contains("LTK")); assertFalse(json.contains("linkKey")); assertFalse(json.contains("AA:BB:CC"))
    }

    @Test fun standardGattPresenceAndAbsenceAreExplicit() {
        val pnp = StandardGattPnpParser.parse(byteArrayOf(1, 0x8F.toByte(), 3, 0x2C, 4, 0, 1))
        assertEquals(0x038F, pnp?.vendorId)
        assertEquals(StandardGattReadStatus.UNSUPPORTED, DiscoveredGattProfile(emptyList(), emptyList()).batteryStatus)
        assertEquals(42, StandardGattBatteryParser.parse(byteArrayOf(42), BatteryComponent.UNKNOWN_COMPONENT, 10L).percent)
    }

    @Test fun passiveIdentityCannotBeExactVerified() {
        val catalog = CanonicalCatalogDocument(1, "test", emptyList())
        val result = UnifiedDeviceIdentityEngine.match(DeviceIdentitySignals(advertisedName = "M2231E1", manufacturerIds = setOf(0x038F)), catalog)
        assertTrue(result.evidenceLevel.rank <= EvidenceLevel.E1_OBSERVED.rank)
        assertFalse(result.outcome == IdentityMatchOutcome.EXACT_MODEL_AND_REVISION)
    }
}
