package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class AvSyncCompensationTest {
    @Test
    fun routeSpecificOffsets_areIsolatedAndClamped() {
        val ctrl = AvSyncCompensationController()
        val s1 = ctrl.onRouteOrCodecChanged("REDMI_BUDS_A2DP_AAC")
        assertEquals(0, s1.offsetMs)
        assertEquals(AvOffsetTrust.UNVERIFIED_DEFAULT, s1.trust)

        val updated = ctrl.setOffsetForActiveRoute(999, AvOffsetTrust.USER_ESTIMATED)
        assertEquals(500, updated.offsetMs)

        // Switching route invalidates previous route's offset cleanly
        val s2 = ctrl.onRouteOrCodecChanged("WIRED_HEADSET")
        assertEquals(0, s2.offsetMs)
        assertEquals(AvOffsetTrust.UNVERIFIED_DEFAULT, s2.trust)

        // Switching back restores the route-specific offset
        val restored = ctrl.onRouteOrCodecChanged("REDMI_BUDS_A2DP_AAC")
        assertEquals(500, restored.offsetMs)
    }
}
