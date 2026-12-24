package com.horus.audiocompanion.media.video

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusAudioSessionRebindCoordinatorTest {

    @Test
    fun deliversValidSessions_rejectsInvalidUnset_suppressesDuplicates_andRejectsStaleGenerations() {
        val delivered = mutableListOf<AudioSessionRebindEvent>()
        val coordinator = HorusAudioSessionRebindCoordinator { delivered += it }

        // Reject AUDIO_SESSION_ID_UNSET and non-positive IDs
        val unsetRes = coordinator.onAudioSessionIdChanged(playerGeneration = 1L, audioSessionId = C.AUDIO_SESSION_ID_UNSET)
        assertTrue(unsetRes is AudioSessionRebindResult.RejectedInvalidSession)
        val negRes = coordinator.onAudioSessionIdChanged(playerGeneration = 1L, audioSessionId = -5)
        assertTrue(negRes is AudioSessionRebindResult.RejectedInvalidSession)
        assertTrue(delivered.isEmpty())

        // Valid session ID delivered once
        val bound1 = coordinator.onAudioSessionIdChanged(playerGeneration = 1L, audioSessionId = 4102)
        assertTrue(bound1 is AudioSessionRebindResult.Bound)
        assertEquals(listOf(AudioSessionRebindEvent(1L, 4102)), delivered)

        // Duplicate on same generation suppressed
        val dup = coordinator.onAudioSessionIdChanged(playerGeneration = 1L, audioSessionId = 4102)
        assertTrue(dup is AudioSessionRebindResult.IgnoredDuplicate)
        assertEquals(1, delivered.size)

        // Rebuild advances generation; new valid session ID binds cleanly
        coordinator.onPlayerGenerationAdvanced(2L)
        val bound2 = coordinator.onAudioSessionIdChanged(playerGeneration = 2L, audioSessionId = 4109)
        assertTrue(bound2 is AudioSessionRebindResult.Bound)
        assertEquals(4109, coordinator.lastBoundSessionId)
        assertEquals(2, delivered.size)

        // Late/stale callback from superseded generation 1 MUST be rejected
        val stale = coordinator.onAudioSessionIdChanged(playerGeneration = 1L, audioSessionId = 4102)
        assertTrue(stale is AudioSessionRebindResult.RejectedStaleGeneration)
        assertEquals(4109, coordinator.lastBoundSessionId)
        assertEquals(2, delivered.size)
    }
}
