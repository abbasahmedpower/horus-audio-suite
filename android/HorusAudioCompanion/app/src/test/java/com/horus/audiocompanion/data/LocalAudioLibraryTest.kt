package com.horus.audiocompanion.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalAudioLibraryTest {
    private val sampleTracks = listOf(
        LocalAudioTrack(1L, "content://media/1", "Dawn Horizon", "Aether Band", "Solaris", 210_000L, "audio/mpeg", "Music"),
        LocalAudioTrack(2L, "content://media/2", "Night Pulse", "Horus Synth", "Cairo Nights", 185_000L, "audio/flac", "FLAC"),
        LocalAudioTrack(3L, "content://media/3", "Desert Wind", "Nile Ensemble", "Oasis", 240_000L, "audio/mp4", "Downloads"),
    )

    @Test
    fun filterTracks_matchesTitleArtistAlbumOrFolderCaseInsensitively() {
        assertEquals(3, LocalAudioLibraryFilter.filterTracks(sampleTracks, "").size)
        assertEquals(1, LocalAudioLibraryFilter.filterTracks(sampleTracks, "horus").size)
        assertEquals(1, LocalAudioLibraryFilter.filterTracks(sampleTracks, "cairo").size)
        assertEquals(1, LocalAudioLibraryFilter.filterTracks(sampleTracks, "downloads").size)
        assertEquals(0, LocalAudioLibraryFilter.filterTracks(sampleTracks, "nonexistent").size)
    }
}
