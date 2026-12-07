package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class HorusSessionBrainTest {
    @Test
    fun stateTracker_rejectsInvalidSessionsAndTracksOpenCloseLifecycle() {
        val tracker = SessionBrainStateTracker()
        // Reject sessionId <= 0 (never treat 0 as a Tier-2 announced session) and blank pkg
        assertEquals(0, tracker.onSessionOpened("com.spotify.music", 0, SessionEffectResult.APPLIED, "ok").size)
        assertEquals(0, tracker.onSessionOpened("", 42, SessionEffectResult.APPLIED, "ok").size)

        val opened = tracker.onSessionOpened(
            packageName = "com.spotify.music",
            audioSessionId = 104,
            result = SessionEffectResult.APPLIED,
            reason = "Attached LoudnessEnhancer",
            nowMs = 1000L,
        )
        assertEquals(1, opened.size)
        assertEquals(SessionEffectResult.APPLIED, opened[0].result)
        assertEquals(SessionEffectTier.TIER_2_ANNOUNCED_SESSION, opened[0].tier)

        val closed = tracker.onSessionClosed("com.spotify.music", 104, nowMs = 2000L)
        assertEquals(1, closed.size)
        assertEquals(SessionEffectResult.CLOSED, closed[0].result)
    }
}
