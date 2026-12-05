package com.horus.audiocompanion

import com.horus.audiocompanion.bluetooth.FastPairDecoder
import com.horus.audiocompanion.bluetooth.FastPairParseStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FastPairDecoderTest {

    @Test
    fun decodesEmptyShortAndDiscoverablePayloadsSafely() {
        val empty = FastPairDecoder.decode(byteArrayOf())
        assertEquals(FastPairParseStatus.INVALID_LENGTH, empty.status)

        assertEquals(FastPairParseStatus.INVALID_LENGTH, FastPairDecoder.decode(byteArrayOf(0x00)).status)
        assertEquals(FastPairParseStatus.INVALID_LENGTH, FastPairDecoder.decode(byteArrayOf(0x00, 0x50)).status)

        val discoverable = FastPairDecoder.decode(byteArrayOf(0x12, 0x34, 0x56))
        assertEquals(FastPairParseStatus.NO_BATTERY_TLV, discoverable.status)

        // Battery LTV > 3 bytes must return INVALID_LENGTH (matches Rust/Python conformance)
        assertEquals(
            FastPairParseStatus.INVALID_LENGTH,
            FastPairDecoder.decode(byteArrayOf(0x00, 0x43, 0x50, 0x50, 0x50, 0x50)).status,
        )

        // Multi-TLV override: second valid battery TLV overrides earlier 0x7F unknown
        val multi = FastPairDecoder.decode(byteArrayOf(0x00, 0x33, 0x7F, 0x7F, 0x7F, 0x33, 0x50, 0x50, 0x50))
        assertEquals(FastPairParseStatus.SUCCESS, multi.status)
        assertEquals(80, multi.left?.levelPercent)
    }

    @Test
    fun rejectsTruncatedAndMalformedTlvPacketsWithoutCrashing() {
        // Header says length=5, type=3 (0x53), but only 2 bytes follow
        val truncated = FastPairDecoder.decode(byteArrayOf(0x00, 0x53, 0x50, 0x50))
        assertEquals(FastPairParseStatus.TRUNCATED_PACKET, truncated.status)

        // All battery slots = 0x7F (unavailable)
        val unknown = FastPairDecoder.decode(byteArrayOf(0x00, 0x33, 0x7F, 0x7F, 0x7F))
        assertEquals(FastPairParseStatus.UNKNOWN_VALUE, unknown.status)
        assertNull(unknown.left?.levelPercent)

        // Invalid >100% value (0x70 = 112%) must decode as unavailable
        val slot = FastPairDecoder.decodeBatteryByte(0x70)
        assertFalse(slot.isAvailable)
        assertNull(slot.levelPercent)
    }

    @Test
    fun decodesValidBatteryAndChargingFlags() {
        // Left=85% not charging (0x55), Right=100% charging (0x80 | 0x64 = 0xE4), Case=40% not charging (0x28)
        val payload = FastPairDecoder.decode(byteArrayOf(0x00, 0x33, 0x55, 0xE4.toByte(), 0x28))
        assertEquals(FastPairParseStatus.SUCCESS, payload.status)
        assertEquals(85, payload.left?.levelPercent)
        assertEquals(false, payload.left?.charging)
        assertEquals(100, payload.right?.levelPercent)
        assertEquals(true, payload.right?.charging)
        assertEquals(40, payload.caseSlot?.levelPercent)
    }

    @Test
    fun fuzzOversizedAndRandomPayloadsNeverThrow() {
        val rng = Random(42)
        for (size in listOf(1, 2, 4, 15, 64, 512, 4096)) {
            repeat(50) {
                val bytes = ByteArray(size) { rng.nextInt(0, 256).toByte() }
                val res = FastPairDecoder.decode(bytes)
                assertTrue(res.status in FastPairParseStatus.entries)
            }
        }
    }
}
