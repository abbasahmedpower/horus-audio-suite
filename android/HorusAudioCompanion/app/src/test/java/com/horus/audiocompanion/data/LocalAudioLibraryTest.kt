package com.horus.audiocompanion.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAudioLibraryTest {
    private val sampleTracks = listOf(
        LocalAudioTrack(1L, "content://media/1", "Dawn Horizon", "Aether Band", "Solaris", 210_000L, "audio/mpeg", "Music"),
        LocalAudioTrack(2L, "content://media/2", "Night Pulse", "Horus Synth", "Cairo Nights", 185_000L, "audio/flac", "FLAC"),
        LocalAudioTrack(3L, "content://media/3", "Desert Wind", "Nile Ensemble", "Oasis", 240_000L, "audio/mp4", "Downloads"),
        LocalAudioTrack(
            4L,
            "content://media/4",
            "كِتَابُ أَحْمَدَ في المَدْرَسَةِ",
            "أحمد المنصور",
            "قصص عربية",
            300_000L,
            "audio/mpeg",
            "مكتبة المدرسة",
            category = AudioLibraryCategory.AUDIOBOOKS,
        ),
    )

    private val sampleVideos = listOf(
        LocalVideoItem(10L, "content://media/v/10", "أحمد يقرأ كِتَاب", 120_000L, "video/mp4", "Camera", 15_000_000L),
        LocalVideoItem(11L, "content://media/v/11", "حفل المدرسة", 420_000L, "video/mp4", "Movies", 45_000_000L),
        LocalVideoItem(12L, "content://media/v/12", "Café Live Session", 90_000L, "video/mkv", "Camera", 9_000_000L),
        LocalVideoItem(13L, "content://media/v/13", "Untitled Clip", 30_000L, "video/mp4", "", 2_000_000L),
    )

    @Test
    fun arabicAndEnglishNormalization_handlesAlefTehMarbutaTashkeelAndLatinAccents() {
        // Mandatory Phase 2 verification assertions:
        assertEquals(
            HorusTextNormalizer.normalize("أحمد"),
            HorusTextNormalizer.normalize("احمد"),
        )
        assertEquals(
            HorusTextNormalizer.normalize("مدرسة"),
            HorusTextNormalizer.normalize("مدرسه"),
        )
        assertEquals(
            HorusTextNormalizer.normalize("كِتَاب"),
            HorusTextNormalizer.normalize("كتاب"),
        )

        // Exact normalized canonical forms
        assertEquals("احمد", HorusTextNormalizer.normalize("أحمد"))
        assertEquals("مدرسه", HorusTextNormalizer.normalize("مدرسة"))
        assertEquals("كتاب", HorusTextNormalizer.normalize("كِتَاب"))

        // Additional Alef variants, tatweel, Latin accents, and whitespace
        assertEquals(HorusTextNormalizer.normalize("إسلام"), HorusTextNormalizer.normalize("اسلام"))
        assertEquals(HorusTextNormalizer.normalize("آمال"), HorusTextNormalizer.normalize("امال"))
        assertEquals("cafe resume", HorusTextNormalizer.normalize("  Café   Résumé  "))
    }

    @Test
    fun filterTracks_matchesTitleArtistAlbumOrFolderCaseInsensitively() {
        assertEquals(4, LocalAudioLibraryFilter.filterTracks(sampleTracks, "").size)
        assertEquals(1, LocalAudioLibraryFilter.filterTracks(sampleTracks, "horus").size)
        assertEquals(1, LocalAudioLibraryFilter.filterTracks(sampleTracks, "cairo").size)
        assertEquals(1, LocalAudioLibraryFilter.filterTracks(sampleTracks, "downloads").size)
        assertEquals(0, LocalAudioLibraryFilter.filterTracks(sampleTracks, "nonexistent").size)
    }

    @Test
    fun unifiedSearch_findsMatchingAudioAndVideoUsingArabicAndEnglishNormalization() {
        val ahmadHit = LocalAudioLibraryFilter.searchUnified(sampleTracks, sampleVideos, "احمد")
        assertEquals(1, ahmadHit.tracks.size)
        assertEquals(4L, ahmadHit.tracks.first().id)
        assertEquals(1, ahmadHit.videos.size)
        assertEquals(10L, ahmadHit.videos.first().id)
        assertEquals(2, ahmadHit.totalCount)

        val schoolHit = LocalAudioLibraryFilter.searchUnified(sampleTracks, sampleVideos, "مدرسه")
        assertEquals(1, schoolHit.tracks.size)
        assertEquals(1, schoolHit.videos.size)
        assertEquals(11L, schoolHit.videos.first().id)

        val bookHit = LocalAudioLibraryFilter.searchUnified(sampleTracks, sampleVideos, "كتاب")
        assertEquals(1, bookHit.tracks.size)
        assertEquals(1, bookHit.videos.size)

        val cafeHit = LocalAudioLibraryFilter.searchUnified(sampleTracks, sampleVideos, "cafe")
        assertEquals(0, cafeHit.tracks.size)
        assertEquals(1, cafeHit.videos.size)
        assertEquals(12L, cafeHit.videos.first().id)
    }

    @Test
    fun videoFoldersAndSortOrders_groupByFolderNameAndSortDeterministically() {
        val grouped = LocalAudioLibraryFilter.groupVideosByFolder(sampleVideos)
        assertEquals(listOf("Camera", "Movies", "Root"), grouped.keys.toList())
        assertEquals(2, grouped["Camera"]?.size)
        assertEquals(1, grouped["Movies"]?.size)
        assertEquals(1, grouped["Root"]?.size)

        val longestFirst = LocalAudioLibraryFilter.filterVideos(
            sampleVideos,
            query = "",
            sortOrder = LibrarySortOrder.DURATION_DESC,
        )
        assertEquals(listOf(11L, 10L, 12L, 13L), longestFirst.map { it.id })

        val shortestFirst = LocalAudioLibraryFilter.filterVideos(
            sampleVideos,
            query = "",
            sortOrder = LibrarySortOrder.DURATION_ASC,
        )
        assertEquals(listOf(13L, 12L, 10L, 11L), shortestFirst.map { it.id })

        val tracksByDurationDesc = LocalAudioLibraryFilter.filterTracks(
            sampleTracks,
            query = "",
            sortOrder = LibrarySortOrder.DURATION_DESC,
        )
        assertTrue(tracksByDurationDesc.first().durationMs >= tracksByDurationDesc.last().durationMs)
        assertEquals(4L, tracksByDurationDesc.first().id)
    }
}
