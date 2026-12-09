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
    fun documentedGoogleFastPairSpecVectors_decodeModelIdsAndHonestBatteryBytes() {
        // Vector A (Option b — Google Fast Pair Service Advertising Configuration Spec):
        // Source: https://developers.google.com/nearby/fast-pair/specifications/configuration
        // Discoverable 24-bit Model ID 0xCD8256 (Bose NC 700 reference vector) under 0xFE2C Service Data:
        // Hex: CD 82 56
        val boseModelBytes = byteArrayOf(0xCD.toByte(), 0x82.toByte(), 0x56.toByte())
        val boseDecoded = FastPairDecoder.decode(boseModelBytes)
        assertEquals("cd 82 56", boseDecoded.rawHex)
        assertEquals("Discoverable", boseDecoded.mode)
        assertEquals("cd8256", boseDecoded.modelIdHex)
        assertEquals(FastPairParseStatus.NO_BATTERY_TLV, boseDecoded.status)

        // Vector B (Option b — Google Fast Pair Anti-Spoofing / Cryptographic Test Cases):
        // Source: https://developers.google.com/nearby/fast-pair/specification/advanced/cryptographic-test-cases
        // Discoverable 24-bit Model ID 0x00000A under 0xFE2C Service Data:
        // Hex: 00 00 0A
        val refModelBytes = byteArrayOf(0x00, 0x00, 0x0A)
        val refDecoded = FastPairDecoder.decode(refModelBytes)
        assertEquals("00 00 0a", refDecoded.rawHex)
        assertEquals("00000a", refDecoded.modelIdHex)

        // Vector C (Option b — Google Fast Pair Battery Notification Extension Spec):
        // Source: https://developers.google.com/nearby/fast-pair/specifications/extensions/batterynotification
        // Flags=0x00, Length=3/Type=0b0011 (Show UI -> 0x33), Left=80% discharging (0x50),
        // Right=100% charging (0x80 | 0x64 = 0xE4), Case=unknown sentinel (0x7F):
        // Hex: 00 33 50 E4 7F
        val batteryShowUiBytes = byteArrayOf(0x00, 0x33, 0x50, 0xE4.toByte(), 0x7F)
        val batteryDecoded = FastPairDecoder.decode(batteryShowUiBytes)
        assertEquals("00 33 50 e4 7f", batteryDecoded.rawHex)
        assertEquals(FastPairParseStatus.SUCCESS, batteryDecoded.status)
        assertEquals(80, batteryDecoded.left?.levelPercent)
        assertEquals(false, batteryDecoded.left?.charging)
        assertEquals(100, batteryDecoded.right?.levelPercent)
        assertEquals(true, batteryDecoded.right?.charging)
        assertNull("0x7F sentinel MUST decode as null (unread), never 0%", batteryDecoded.caseSlot?.levelPercent)

        // Vector D (Option b — GFPS Battery Notification Extension Spec, Hide UI type 0x4, all unread 0x7F):
        // Hex: 00 34 7F 7F 7F
        val batteryHideUiUnknown = byteArrayOf(0x00, 0x34, 0x7F, 0x7F, 0x7F)
        val unknownDecoded = FastPairDecoder.decode(batteryHideUiUnknown)
        assertEquals("00 34 7f 7f 7f", unknownDecoded.rawHex)
        assertEquals(FastPairParseStatus.UNKNOWN_VALUE, unknownDecoded.status)
        assertNull(unknownDecoded.left?.levelPercent)
        assertNull(unknownDecoded.right?.levelPercent)
        assertNull(unknownDecoded.caseSlot?.levelPercent)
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
