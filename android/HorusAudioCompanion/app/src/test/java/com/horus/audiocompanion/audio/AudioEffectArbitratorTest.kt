package com.horus.audiocompanion.audio

import com.horus.audiocompanion.audio.boost.ArbitrationDecision
import com.horus.audiocompanion.audio.boost.AudioEffectArbitrator
import com.horus.audiocompanion.audio.boost.DeviceRouteKey
import com.horus.audiocompanion.audio.boost.ExternalEffectState
import com.horus.audiocompanion.audio.boost.HorusAudioArbitrationFlags
import com.horus.audiocompanion.audio.boost.HorusEffectOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R-03 (ISS-01) deterministic unit tests for [AudioEffectArbitrator]:
 * - Zero double-attachment between OEM_DUAL_ENGINE, VOLUME_BOOST_ENGINE, IN_APP_FLOAT32_PCM_DSP, and BYPASSED_PASSTHROUGH.
 * - Deterministic release of competing owner before winner attaches.
 * - Stale route-generation rejection & route-change teardown.
 * - Honest ExternalEffectState reporting (UNKNOWN_OR_SYSTEM_MANAGED).
 */
class AudioEffectArbitratorTest {

    private val speakerRoute = DeviceRouteKey("xiaomi", "23117RA68G", 35, "Phone Speaker")
    private val btRoute = DeviceRouteKey("xiaomi", "23117RA68G", 35, "Bluetooth A2DP")

    @Test
    fun mutualExclusion_preventsDoubleAttachmentBetweenOemDualEngineAndVolumeBoostEngine() {
        val arb = AudioEffectArbitrator(initialRouteKey = speakerRoute, initialRouteGeneration = 1L)
        var oemReleased = 0
        var vbReleased = 0

        val oemGrant = arb.acquire(
            audioSessionId = 404,
            requestedOwner = HorusEffectOwner.OEM_DUAL_ENGINE,
            routeKey = speakerRoute,
            routeGeneration = 1L,
            packageName = "com.example.youtube",
            releaseCallback = { oemReleased++ },
        )
        assertTrue(oemGrant is ArbitrationDecision.Granted)
        assertEquals(HorusEffectOwner.OEM_DUAL_ENGINE, arb.ownerFor(404))
        assertEquals(1, arb.activeLeaseCount())

        // Competing VOLUME_BOOST_ENGINE on same session MUST be denied (prevents ISS-01 gain stacking)
        val vbDenied = arb.acquire(
            audioSessionId = 404,
            requestedOwner = HorusEffectOwner.VOLUME_BOOST_ENGINE,
            routeKey = speakerRoute,
            routeGeneration = 1L,
            packageName = "com.example.youtube",
            releaseCallback = { vbReleased++ },
        )
        assertTrue(vbDenied is ArbitrationDecision.DeniedAlreadyOwned)
        val denied = vbDenied as ArbitrationDecision.DeniedAlreadyOwned
        assertEquals(HorusEffectOwner.OEM_DUAL_ENGINE, denied.currentOwner)
        assertEquals(HorusEffectOwner.VOLUME_BOOST_ENGINE, denied.requestedOwner)
        assertEquals(0, oemReleased)
        assertEquals(0, vbReleased)

        // If OEM releases (e.g. attach failure), VOLUME_BOOST_ENGINE cleanly acquires fallback ownership
        assertTrue(arb.releaseSession(404, expectedOwner = HorusEffectOwner.OEM_DUAL_ENGINE))
        assertEquals(1, oemReleased)
        assertEquals(HorusEffectOwner.NONE, arb.ownerFor(404))

        val vbGrant = arb.acquire(
            audioSessionId = 404,
            requestedOwner = HorusEffectOwner.VOLUME_BOOST_ENGINE,
            routeKey = speakerRoute,
            routeGeneration = 1L,
            packageName = "com.example.youtube",
            releaseCallback = { vbReleased++ },
        )
        assertTrue(vbGrant is ArbitrationDecision.Granted)
        assertEquals(HorusEffectOwner.VOLUME_BOOST_ENGINE, arb.ownerFor(404))
    }

    @Test
    fun higherPriorityInternalPcmAndPassthrough_deterministicallyReleasePriorOwnerBeforeGrant() {
        val arb = AudioEffectArbitrator(initialRouteKey = speakerRoute, initialRouteGeneration = 1L)
        val timeline = mutableListOf<String>()

        val oemGrant = arb.acquire(
            audioSessionId = 6793,
            requestedOwner = HorusEffectOwner.OEM_DUAL_ENGINE,
            releaseCallback = { timeline += "release:OEM_DUAL_ENGINE" },
        )
        assertTrue(oemGrant is ArbitrationDecision.Granted)

        // Internal Float32 PCM DSP displaces OEM_DUAL_ENGINE deterministically
        val pcmGrant = arb.acquire(
            audioSessionId = 6793,
            requestedOwner = HorusEffectOwner.IN_APP_FLOAT32_PCM_DSP,
            releaseCallback = { timeline += "release:IN_APP_FLOAT32_PCM_DSP" },
        )
        assertTrue(pcmGrant is ArbitrationDecision.Granted)
        assertEquals(HorusEffectOwner.OEM_DUAL_ENGINE, (pcmGrant as ArbitrationDecision.Granted).displacedOwner)
        assertEquals(listOf("release:OEM_DUAL_ENGINE"), timeline)
        assertEquals(HorusEffectOwner.IN_APP_FLOAT32_PCM_DSP, arb.ownerFor(6793))

        // Compressed passthrough displaces IN_APP_FLOAT32_PCM_DSP deterministically
        val passGrant = arb.acquire(
            audioSessionId = 6793,
            requestedOwner = HorusEffectOwner.BYPASSED_PASSTHROUGH,
        )
        assertTrue(passGrant is ArbitrationDecision.Granted)
        assertEquals(HorusEffectOwner.IN_APP_FLOAT32_PCM_DSP, (passGrant as ArbitrationDecision.Granted).displacedOwner)
        assertEquals(listOf("release:OEM_DUAL_ENGINE", "release:IN_APP_FLOAT32_PCM_DSP"), timeline)
        assertEquals(HorusEffectOwner.BYPASSED_PASSTHROUGH, arb.ownerFor(6793))
    }

    @Test
    fun routeGenerationAdvance_releasesPriorLeasesAndRejectsStaleGenerationRequests() {
        val arb = AudioEffectArbitrator(initialRouteKey = speakerRoute, initialRouteGeneration = 1L)
        var released = 0
        arb.acquire(
            audioSessionId = 900,
            requestedOwner = HorusEffectOwner.OEM_DUAL_ENGINE,
            routeKey = speakerRoute,
            routeGeneration = 1L,
            releaseCallback = { released++ },
        )

        val nextGen = arb.advanceRouteGeneration(btRoute)
        assertEquals(2L, nextGen)
        assertEquals(1, released)
        assertEquals(0, arb.activeLeaseCount())
        assertEquals(btRoute, arb.activeRouteKey)

        // Delayed request from stale routeGeneration=1 MUST be rejected
        val stale = arb.acquire(
            audioSessionId = 900,
            requestedOwner = HorusEffectOwner.OEM_DUAL_ENGINE,
            routeKey = speakerRoute,
            routeGeneration = 1L,
        )
        assertTrue(stale is ArbitrationDecision.RejectedStaleRouteGeneration)
        assertEquals(1L, (stale as ArbitrationDecision.RejectedStaleRouteGeneration).requestedGeneration)
        assertEquals(2L, stale.activeGeneration)

        // Fresh request on routeGeneration=2 succeeds
        val fresh = arb.acquire(
            audioSessionId = 900,
            requestedOwner = HorusEffectOwner.OEM_DUAL_ENGINE,
            routeKey = btRoute,
            routeGeneration = 2L,
        )
        assertTrue(fresh is ArbitrationDecision.Granted)
        assertEquals(2L, (fresh as ArbitrationDecision.Granted).lease.key.routeGeneration)
    }

    @Test
    fun externalSystemEffects_reportedHonestlyAsUnknownOrSystemManaged_andRollbackFlagWorks() {
        val arb = AudioEffectArbitrator(initialRouteKey = btRoute, initialRouteGeneration = 1L)
        val res = arb.acquire(audioSessionId = 515, requestedOwner = HorusEffectOwner.OEM_DUAL_ENGINE)
        assertTrue(res is ArbitrationDecision.Granted)
        val lease = (res as ArbitrationDecision.Granted).lease
        assertEquals(
            "HORUS must honestly report OEM/system effects as UNKNOWN_OR_SYSTEM_MANAGED",
            ExternalEffectState.UNKNOWN_OR_SYSTEM_MANAGED,
            lease.externalEffectState,
        )

        // Invalid session IDs rejected
        assertTrue(arb.acquire(audioSessionId = -1, requestedOwner = HorusEffectOwner.OEM_DUAL_ENGINE) is ArbitrationDecision.RejectedInvalidSession)
        assertTrue(arb.acquire(audioSessionId = 0, requestedOwner = HorusEffectOwner.OEM_DUAL_ENGINE) is ArbitrationDecision.RejectedInvalidSession)
        assertTrue(arb.acquire(audioSessionId = 0, requestedOwner = HorusEffectOwner.VOLUME_BOOST_ENGINE, allowSessionZero = true) is ArbitrationDecision.Granted)

        // Feature flag defaults true and supports rollback
        assertTrue(HorusAudioArbitrationFlags.enableAudioEffectArbitrator)
        try {
            HorusAudioArbitrationFlags.enableAudioEffectArbitrator = false
            assertFalse(HorusAudioArbitrationFlags.enableAudioEffectArbitrator)
        } finally {
            HorusAudioArbitrationFlags.enableAudioEffectArbitrator = true
        }
    }
}
