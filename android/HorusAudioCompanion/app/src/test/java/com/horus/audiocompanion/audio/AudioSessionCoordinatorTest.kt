package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSessionCoordinatorTest {
    @Test
    fun acquireSession_stopsCompetingActiveStreamAndUpdatesGeneration() {
        val coord = AudioSessionCoordinator()
        var musicStopped = false
        var videoStopped = false
        coord.registerStopHandler(HorusAudioStreamType.HORUS_MUSIC) { musicStopped = true }
        coord.registerStopHandler(HorusAudioStreamType.HORUS_VIDEO) { videoStopped = true }

        val g1 = coord.acquireSession(HorusAudioStreamType.HORUS_MUSIC)
        assertEquals(HorusAudioStreamType.HORUS_MUSIC, coord.snapshot.value.activeStream)
        assertTrue(g1 > 0L)

        val g2 = coord.acquireSession(HorusAudioStreamType.HORUS_VIDEO)
        assertTrue("Expected Music to be stopped when Video starts", musicStopped)
        assertEquals(HorusAudioStreamType.HORUS_VIDEO, coord.snapshot.value.activeStream)
        assertTrue(g2 > g1)

        // Stale release from g1 must NOT clear g2
        coord.releaseSession(HorusAudioStreamType.HORUS_MUSIC, g1)
        assertEquals(HorusAudioStreamType.HORUS_VIDEO, coord.snapshot.value.activeStream)

        coord.releaseSession(HorusAudioStreamType.HORUS_VIDEO, g2)
        assertEquals(HorusAudioStreamType.NONE, coord.snapshot.value.activeStream)
    }
}
