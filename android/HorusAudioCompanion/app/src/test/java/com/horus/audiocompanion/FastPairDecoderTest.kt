package com.horus.audiocompanion

import com.horus.audiocompanion.bluetooth.FastPairDecoder
import com.horus.audiocompanion.bluetooth.FastPairParseStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastPairDecoderTest {
    @Test
    fun decodesRedmiBuds4LitePayloadAndUnavailableCase() {
        val bytes = byteArrayOf(
            0x00, 0x50, 0xCA.toByte(), 0x1C, 0x83.toByte(), 0x44, 0x02,
            0x11, 0xAD.toByte(), 0x34, 0x46, 0x50, 0x7F
        )
        val payload = FastPairDecoder.decode(bytes)
        assertEquals(FastPairParseStatus.SUCCESS, payload.status)
        assertEquals(70, payload.left?.levelPercent)
        assertFalse(payload.left?.charging ?: true)
        assertEquals(80, payload.right?.levelPercent)
        assertNull(payload.caseSlot?.levelPercent)
        assertFalse(payload.caseSlot?.isAvailable ?: true)
    }

    @Test
    fun rejectsTruncatedPacketEmptyAndInvalidBatteryOver100() {
        assertEquals(FastPairParseStatus.INVALID_LENGTH, FastPairDecoder.decode(byteArrayOf()).status)

        val truncated = byteArrayOf(0x00, 0x50)
        assertEquals(FastPairParseStatus.TRUNCATED_PACKET, FastPairDecoder.decode(truncated).status)

        val invalid = FastPairDecoder.decodeBatteryByte(120)
        assertNull(invalid.levelPercent)
    }

    @Test
    fun decodesChargingFlag() {
        val slot = FastPairDecoder.decodeBatteryByte(0xE4)
        assertTrue(slot.charging)
        assertEquals(100, slot.levelPercent)
    }
}
