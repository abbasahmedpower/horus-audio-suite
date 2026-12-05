package com.horus.audiocompanion

import com.horus.audiocompanion.bluetooth.DeviceIdentityEvaluator
import com.horus.audiocompanion.bluetooth.IdentityConfidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
    fun confirmsRedmiWhenNameAndXiaomiOrFastPairMatch() {
        val res = DeviceIdentityEvaluator.assess(
            deviceName = "Redmi Buds 4 Lite",
            hasFastPairServiceUuid = true,
            fastPairModelIdHex = null,
            manufacturerIds = setOf(DeviceIdentityEvaluator.XIAOMI_MANUFACTURER_ID),
        )
        assertEquals(IdentityConfidence.CONFIRMED_REDMI_BUDS_4_LITE, res.confidence)
        assertEquals("M2231E1", res.modelNumber)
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
