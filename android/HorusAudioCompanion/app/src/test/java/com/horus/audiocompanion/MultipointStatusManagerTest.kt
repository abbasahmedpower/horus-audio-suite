package com.horus.audiocompanion

import com.horus.audiocompanion.multipoint.AudioSourceCoordinator
import com.horus.audiocompanion.multipoint.CapabilityStatus
import com.horus.audiocompanion.multipoint.ConnectionProfileType
import com.horus.audiocompanion.multipoint.HorusLanProtocol
import com.horus.audiocompanion.multipoint.MultipointStatusManager
import com.horus.audiocompanion.multipoint.OrchestrationMode
import org.junit.Assert.assertEquals
import org.junit.Test

class MultipointStatusManagerTest {
    @Test
    fun defaultsToModeBWhenNativeMultipointNotVerified() {
        val coordinator = AudioSourceCoordinator()
        assertEquals(CapabilityStatus.NOT_TESTED, coordinator.currentState().nativeMultipointStatus)
        assertEquals(OrchestrationMode.MODE_B_CALL_PRIORITY_RESUMPTION, coordinator.effectiveMode())
    }

    @Test
    fun tracksProfileSelectionAndCallTransitions() {
        val coordinator = AudioSourceCoordinator()
        coordinator.selectProfile(ConnectionProfileType.ANDROID_FEDORA)
        assertEquals(ConnectionProfileType.ANDROID_FEDORA, coordinator.currentState().selectedProfile)

        coordinator.onCallStateChanged(true, "Android Phone")
        assertEquals("Android Phone", coordinator.currentState().currentCallSource)

        coordinator.onCallStateChanged(false, "Android Phone")
        assertEquals("None", coordinator.currentState().currentCallSource)
    }

    @Test
    fun softwareLanPeerDiscovery_neverFabricatesNativeFirmwareMultipointStatus() {
        val manager = MultipointStatusManager()
        val peerJson = HorusLanProtocol.buildBeaconJson(
            peerId = "pc-01",
            hostName = "Workstation",
            platform = "WINDOWS",
            tcpPort = 47822,
            headset = "Redmi Buds 4 Lite",
            audioActive = true,
        )
        val peer = HorusLanProtocol.parseBeaconJson(peerJson, "192.168.1.50", nowMs = 1000L)!!

        manager.updateDiscoveredPeers(listOf(peer))
        assertEquals(1, manager.state.value.discoveredPeers.size)
        assertEquals(
            "Software LAN peer discovery must NEVER mark native firmware multipoint as supported",
            CapabilityStatus.NOT_TESTED,
            manager.state.value.nativeMultipointStatus,
        )
        assertEquals(OrchestrationMode.MODE_B_CALL_PRIORITY_RESUMPTION, manager.state.value.mode)

        // Only explicit hardware verification upgrades to Mode A
        manager.updateObservedLink(
            earbudsName = "DualLink Pro Buds",
            pairedList = listOf("DualLink Pro Buds"),
            activeRoute = "BT A2DP",
            a2dpConnected = true,
            hfpConnected = true,
            callActive = false,
            nativeMultipointVerified = CapabilityStatus.VERIFIED_SUPPORTED,
        )
        assertEquals(CapabilityStatus.VERIFIED_SUPPORTED, manager.state.value.nativeMultipointStatus)
        assertEquals(OrchestrationMode.MODE_A_NATIVE_MULTIPOINT, manager.state.value.mode)
    }
}
