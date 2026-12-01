package com.horus.audiocompanion

import com.horus.audiocompanion.multipoint.AudioSourceCoordinator
import com.horus.audiocompanion.multipoint.CapabilityStatus
import com.horus.audiocompanion.multipoint.ConnectionProfileType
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
}
