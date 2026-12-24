package com.horus.audiocompanion.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AppleContinuityAndCodecTest {
    @Test
    fun `decodes AirPods Pro 2 Continuity packet with 0x0F unavailable and lid open`() {
        // msgType=0x07, len=0x19, mode=0x01, model=0x14,0x20 (AirPods Pro 2), flags=0x20 (left=primary)
        // pods=0x86 (left=8->80%, right=6->60%), caseAndCharge=0x5F (case=0x0F unavailable, charge=0x05 -> left+case charging)
        // lid=0x01 (bit3=0 -> lidOpen=true)
        val packet = byteArrayOf(
            0x07, 0x19, 0x01, 0x14, 0x20, 0x20,
            0x86.toByte(), 0x5F, 0x01,
        )
        val res = AppleContinuityDecoder.decode(packet)
        assertEquals(AppleContinuityStatus.SUCCESS, res.status)
        assertEquals("2014", res.modelIdHex)
        assertEquals("Apple AirPods Pro (2nd Gen)", res.modelName)
        assertEquals(80, res.left?.levelPercent)
        assertTrue(res.left?.charging == true)
        assertEquals(60, res.right?.levelPercent)
        assertFalse(res.right?.charging == true)
        assertNull(res.caseSlot?.levelPercent)
        assertNull(res.caseSlot?.charging)
        assertEquals(LidEventState.OPEN_VERIFIED, res.lidEvent)
    }

    @Test
    fun `rejects non-proximity and malformed short Apple Continuity payloads`() {
        assertEquals(
            AppleContinuityStatus.NOT_PROXIMITY_PAIRING,
            AppleContinuityDecoder.decode(byteArrayOf(0x10, 0x05, 0x01, 0x02)).status,
        )
        assertEquals(
            AppleContinuityStatus.MALFORMED_SHORT,
            AppleContinuityDecoder.decode(byteArrayOf(0x07, 0x05, 0x01)).status,
        )
    }

    @Test
    fun `unknown device fallback never fabricates Redmi identity`() {
        val identity = DeviceIdentityEvaluator.assess(
            deviceName = "Generic BLE Audio",
            hasFastPairServiceUuid = false,
            fastPairModelIdHex = null,
            manufacturerIds = emptySet(),
        )
        assertEquals(IdentityConfidence.UNKNOWN_BLUETOOTH_DEVICE, identity.confidence)
        assertNull(identity.modelNumber)
    }

    @Test
    fun `codec snapshot separates supported requested negotiated active and transport`() {
        val snap = ActiveBluetoothCodecSnapshot(
            activeCodecName = "SBC",
            sampleRateHz = 44_100,
            bitsPerSample = 16,
            channelMode = "Stereo",
            selectableCodecs = listOf("SBC", "AAC"),
            source = TelemetrySource.AUDIO_MANAGER_HEADSET,
            activeAudioRouteName = "Redmi Buds 4 Lite",
            limitationNote = null,
            transport = BluetoothAudioTransport.A2DP,
            negotiatedCodecName = "SBC",
            requestedPreference = BluetoothCodecPreference.LDAC,
            supportedCodecs = listOf("SBC", "AAC"),
        )
        assertEquals(BluetoothAudioTransport.A2DP, snap.transport)
        assertEquals("SBC", snap.negotiatedCodecName)
        assertEquals("SBC", snap.activeCodecName)
        assertEquals(BluetoothCodecPreference.LDAC, snap.requestedPreference)
        assertEquals(listOf("SBC", "AAC"), snap.supportedCodecs)
    }

    @Test
    fun `image cache rejects URLs containing raw BLE MAC addresses`() {
        assertFalse(
            EarbudsImageResolver.isPermittedOnlineImage(
                "https://example.invalid/AA:BB:CC:DD:EE:FF.png",
                "Apache-2.0",
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            EarbudsImageResolver.cacheFileForUrl(File("."), "https://example.invalid/AA:BB:CC:DD:EE:FF.png")
        }
        val safeFile = EarbudsImageResolver.cacheFileForUrl(File("."), "https://example.invalid/buds_pro.png")
        assertTrue(safeFile.name.endsWith(".img"))
    }
}
