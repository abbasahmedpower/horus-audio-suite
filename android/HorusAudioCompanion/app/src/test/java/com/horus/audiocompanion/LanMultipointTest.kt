package com.horus.audiocompanion

import com.horus.audiocompanion.multipoint.HorusLanMultipointEngine
import com.horus.audiocompanion.multipoint.HorusLanProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanMultipointTest {
    @Test
    fun beaconJsonRoundTripPreservesFields() {
        val json = HorusLanProtocol.buildBeaconJson(
            peerId = "pc-win-01",
            hostName = "Abbas-PC",
            platform = "WINDOWS",
            tcpPort = 47822,
            headset = "Redmi Buds 4 Lite",
            audioActive = true,
        )
        val parsed = HorusLanProtocol.parseBeaconJson(json, "192.168.1.45", nowMs = 5000L)
        assertNotNull(parsed)
        assertEquals("pc-win-01", parsed!!.peerId)
        assertEquals("Abbas-PC", parsed.hostName)
        assertEquals("WINDOWS", parsed.platform)
        assertEquals("192.168.1.45", parsed.ipAddress)
        assertEquals(47822, parsed.tcpPort)
        assertEquals("Redmi Buds 4 Lite", parsed.activeHeadset)
        assertTrue(parsed.audioActive)
    }

    @Test
    fun loopbackTcpHandoffSucceeds() {
        val engine = HorusLanMultipointEngine(localPeerId = "test-peer", localHostName = "TestPhone")
        val started = engine.start(
            udpPort = 0,
            tcpPort = 0,
            headsetProvider = { "Redmi Buds 4 Lite" },
            audioActiveProvider = { true },
            onPeersChanged = {},
            onHandoffRequested = { fromHost, headset -> "Released $headset for $fromHost" },
        )
        assertTrue(started)
        try {
            val result = engine.sendHandoffRequest(
                ipAddress = "127.0.0.1",
                tcpPort = engine.boundTcpPort,
                targetHeadset = "Redmi Buds 4 Lite",
            )
            assertTrue(result.isSuccess)
            assertTrue(result.getOrThrow().contains("Released Redmi Buds 4 Lite for TestPhone"))
        } finally {
            engine.stop()
        }
    }
}
