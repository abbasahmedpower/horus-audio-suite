package com.horus.audiocompanion.data

import com.horus.audiocompanion.viewmodel.LibraryAudioEmptyState
import com.horus.audiocompanion.viewmodel.LibrarySyncUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable

/**
 * Task 6 verification suite:
 * - Arabic/English queries with/without tashkeel, alef/yeh/teh-marbuta variants, underscore filenames, multi-token search
 * - 10,000-track search performance test using scan-time cached normalization
 * - Off-main-thread Dispatchers.Default 200ms debounce & stale query cancellation
 * - Permission matrix (Android 12/13/14+ denied, partial, full) & 4 distinct empty states
 * - Arabic sorting, Recently Added ordering, fast-scroll index, and diagnostics telemetry
 */
class HorusLibrarySearchAndPerfTest {

    @Test
    fun arabicAndEnglishSearch_handlesTashkeelAlefYehTehMarbutaUnderscoresAndMultiToken() {
        // Real titles observed on the user's Xiaomi Redmi Note 13 Pro MediaStore
        val tracks = listOf(
            LocalAudioTrack(1L, "content://1", "موسيقى_حزينه_جدا_💔_على_كمان_الألم(360p)", "Unknown Artist", "SoundCloud", 392_464L, "audio/mpeg", "SoundCloud", dateAddedSec = 100L),
            LocalAudioTrack(2L, "content://2", "Hamza Namira-دارى يا قلبي - حمزة نمرة", "حمزة نمرة", "SoundCloud", 160_235L, "audio/mpeg", "SoundCloud", dateAddedSec = 300L),
            LocalAudioTrack(3L, "content://3", "لا أحد يشعر بأَلَمِك", "فنان عربي", "ألبوم", 104_620L, "audio/mpeg", "SoundCloud", dateAddedSec = 200L),
            LocalAudioTrack(4L, "content://4", "أغنية كدة يا قلبي - شيرين عبد الوهاب", "شيرين", "طريقي", 178_207L, "audio/mpeg", "SoundCloud", dateAddedSec = 400L),
            LocalAudioTrack(5L, "content://5", "ياملك محمود التهامى ومي فاروق", "محمود التهامي", "إنشاد", 326_452L, "audio/mpeg", "SoundCloud", dateAddedSec = 500L),
            LocalAudioTrack(6L, "content://6", "Café Résumé Acoustic", "Élodie", "Live", 210_000L, "audio/flac", "Music", dateAddedSec = 150L),
        )

        // Underscore filename + teh-marbuta + yeh/alef-maksura variants
        val sadHits = LocalAudioLibraryFilter.filterTracks(tracks, "موسيقى حزينة")
        assertEquals(listOf(1L), sadHits.map { it.id })

        // Tashkeel stripped + alef hamza variant ("بأَلَمِك" matched by "بالمك")
        val painHits = LocalAudioLibraryFilter.filterTracks(tracks, "احد بالمك")
        assertEquals(listOf(3L), painHits.map { it.id })

        // Alef maksura vs yeh ("التهامى" == "التهامي")
        val tohamiHits = LocalAudioLibraryFilter.filterTracks(tracks, "التهامي فاروق")
        assertEquals(listOf(5L), tohamiHits.map { it.id })

        // Out-of-order multi-token bilingual match
        val hamzaHits = LocalAudioLibraryFilter.filterTracks(tracks, "قلبي حمزه")
        assertEquals(listOf(2L), hamzaHits.map { it.id })

        // Latin accents normalized
        val cafeHits = LocalAudioLibraryFilter.filterTracks(tracks, "cafe elodie")
        assertEquals(listOf(6L), cafeHits.map { it.id })

        // Recently Added sort order puts newest dateAddedSec first
        val recent = LocalAudioLibraryFilter.filterTracks(tracks, "", sortOrder = LibrarySortOrder.RECENTLY_ADDED)
        assertEquals(listOf(5L, 4L, 2L, 3L, 6L, 1L), recent.map { it.id })

        // Arabic-aware sort orders Arabic (ا، ل، م، ي) before Latin (c, h) and groups أ/ا together
        val sortedAsc = LocalAudioLibraryFilter.filterTracks(tracks, "", sortOrder = LibrarySortOrder.TITLE_ASC)
        assertEquals(listOf(4L, 3L, 1L, 5L, 6L, 2L), sortedAsc.map { it.id })

        // Fast-scroll index generates buckets with valid indices
        val buckets = LocalAudioLibraryFilter.buildFastScrollIndex(sortedAsc)
        assertTrue(buckets.isNotEmpty())
        assertEquals("ا", buckets.first().first)
        assertEquals(0, buckets.first().second)
    }

    @Test
    fun tenThousandTrackSearch_executesFastUsingCachedNormalizedText() {
        // Build 10,000 realistic mixed Arabic & English tracks with scan-time cached normalization
        val tracks = List(10_000) { i ->
            val title = when (i) {
                7777 -> "موسيقى_حزينه_جدا_على_كمان_الألم"
                8888 -> "أحمد المنصور - كِتَابُ المَدْرَسَةِ"
                else -> if (i % 2 == 0) "أغنية عربية رقم $i - ألبوم الشرق" else "Ambient Track #$i Studio Mix"
            }
            LocalAudioTrack(
                id = i.toLong() + 1L,
                uriString = "content://media/audio/$i",
                title = title,
                artist = if (i % 2 == 0) "فنان $i" else "Artist $i",
                album = "Album ${i % 100}",
                durationMs = 180_000L,
                mimeType = "audio/mpeg",
                folderName = "Folder_${i % 20}",
                dateAddedSec = i.toLong(),
            )
        }

        // Warm JIT slightly, then time 5 real Arabic/English queries across all 10,000 tracks
        LocalAudioLibraryFilter.filterTracks(tracks, "موسيقي حزينه")
        val startNs = System.nanoTime()
        val hit1 = LocalAudioLibraryFilter.filterTracks(tracks, "موسيقى حزينة")
        val hit2 = LocalAudioLibraryFilter.filterTracks(tracks, "احمد كتاب مدرسه")
        val hit3 = LocalAudioLibraryFilter.filterTracks(tracks, "ambient 9999")
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertEquals(listOf(7778L), hit1.map { it.id })
        assertEquals(listOf(8889L), hit2.map { it.id })
        assertEquals(listOf(10_000L), hit3.map { it.id })
        assertTrue(
            "3 full queries across 10,000 tracks took ${elapsedMs}ms (expected < 500ms)",
            elapsedMs < 500L,
        )
    }

    @Test
    fun debouncedBackgroundSearch_cancelsStaleQueriesAndUpdatesDiagnostics() = runBlocking {
        val tracks = listOf(
            LocalAudioTrack(1L, "content://1", "أحمد فوزي", "أحمد", "Album", 120_000L, "audio/mpeg", "Music", dateAddedSec = 10L),
            LocalAudioTrack(2L, "content://2", "حمزة نمرة", "حمزة", "Album", 150_000L, "audio/mpeg", "Music", dateAddedSec = 20L),
        )
        var audioObserverCb: (() -> Unit)? = null
        val ds = object : MediaLibraryDataSource {
            override fun hasReadAudioPermission() = true
            override fun getVideoPermissionState() = VideoPermissionState.PARTIAL_ACCESS
            override suspend fun scanDeviceLibrary() = tracks
            override suspend fun scanDeviceVideos() = emptyList<LocalVideoItem>()
            override fun observeMediaChanges(onAudioChanged: () -> Unit, onVideoChanged: () -> Unit): Closeable {
                audioObserverCb = onAudioChanged
                return Closeable {}
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val useCase = LibrarySyncUseCase(
            dataSource = ds,
            scope = scope,
            observerDebounceMs = 50L,
            searchDebounceMs = 120L,
            filterDispatcher = Dispatchers.Default,
        )

        val scanDeadline = System.currentTimeMillis() + 2000L
        while (!useCase.state.value.hasScannedOnce && System.currentTimeMillis() < scanDeadline) delay(10L)

        // Rapid keystrokes must debounce & cancel stale intermediate queries
        useCase.updateSearchQuery("ا")
        delay(20L)
        useCase.updateSearchQuery("اح")
        delay(20L)
        useCase.updateSearchQuery("حمزه")

        val filterDeadline = System.currentTimeMillis() + 2000L
        while (useCase.state.value.isFiltering && System.currentTimeMillis() < filterDeadline) delay(10L)

        assertEquals("حمزه", useCase.state.value.searchQuery)
        assertEquals(listOf(2L), useCase.state.value.filteredTracks.map { it.id })
        assertEquals(2, useCase.state.value.diagnostics.mediaStoreAudioRows)
        assertEquals(1, useCase.state.value.diagnostics.filteredAudioCount)
        assertEquals("حمزه", useCase.state.value.diagnostics.normalizedQuery)
        assertEquals(VideoPermissionState.PARTIAL_ACCESS, useCase.state.value.diagnostics.videoPermissionState)
        assertNotNull(useCase.state.value.diagnostics.lastAudioScanEpochMs)

        // ContentObserver event increments diagnostics counter
        audioObserverCb?.invoke()
        assertTrue(useCase.state.value.diagnostics.audioObserverEventCount >= 1)

        useCase.close()
        scope.cancel()
    }

    @Test
    fun permissionMatrixAndFourDistinctEmptyStates_behaveDeterministically() = runBlocking {
        // Android 12 (API 32) legacy storage
        assertEquals(
            VideoPermissionState.FULL_ACCESS,
            LocalAudioLibraryFilter.evaluateVideoPermissionState(32, false, false, true),
        )
        assertEquals(
            VideoPermissionState.DENIED,
            LocalAudioLibraryFilter.evaluateVideoPermissionState(32, false, false, false),
        )
        // Android 13 (API 33) READ_MEDIA_VIDEO only
        assertEquals(
            VideoPermissionState.FULL_ACCESS,
            LocalAudioLibraryFilter.evaluateVideoPermissionState(33, true, false, false),
        )
        assertEquals(
            VideoPermissionState.DENIED,
            LocalAudioLibraryFilter.evaluateVideoPermissionState(33, false, true, false),
        )
        // Android 14+ (API 34/35/36) full vs partial (READ_MEDIA_VISUAL_USER_SELECTED) vs denied
        assertEquals(
            VideoPermissionState.PARTIAL_ACCESS,
            LocalAudioLibraryFilter.evaluateVideoPermissionState(34, false, true, false),
        )
        assertEquals(
            VideoPermissionState.FULL_ACCESS,
            LocalAudioLibraryFilter.evaluateVideoPermissionState(35, true, true, false),
        )
        assertEquals(
            VideoPermissionState.DENIED,
            LocalAudioLibraryFilter.evaluateVideoPermissionState(36, false, false, false),
        )

        // 4 distinct audio empty states
        var granted = false
        var scanError: Throwable? = null
        var rows: List<LocalAudioTrack> = emptyList()
        val ds = object : MediaLibraryDataSource {
            override fun hasReadAudioPermission() = granted
            override fun getVideoPermissionState() = VideoPermissionState.DENIED
            override suspend fun scanDeviceLibrary(): List<LocalAudioTrack> {
                scanError?.let { throw it }
                return rows
            }
            override suspend fun scanDeviceVideos() = emptyList<LocalVideoItem>()
            override fun observeMediaChanges(onAudioChanged: () -> Unit, onVideoChanged: () -> Unit) = Closeable {}
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val uc = LibrarySyncUseCase(ds, scope, observerDebounceMs = 0L, searchDebounceMs = 0L, filterDispatcher = Dispatchers.Unconfined)

        // 1. NO_PERMISSION
        assertEquals(LibraryAudioEmptyState.NO_PERMISSION, uc.state.value.resolveAudioEmptyState())

        // 2. SCAN_FAILED
        granted = true
        scanError = SecurityException("MediaStore cursor error")
        uc.refreshAudioPermissionAndScan()
        assertEquals(LibraryAudioEmptyState.SCAN_FAILED, uc.state.value.resolveAudioEmptyState())

        // 3. LIBRARY_EMPTY
        scanError = null
        rows = emptyList()
        uc.scanDeviceLibrary()
        assertEquals(LibraryAudioEmptyState.LIBRARY_EMPTY, uc.state.value.resolveAudioEmptyState())

        // 4. NO_SEARCH_RESULTS (tracks exist, query matches 0)
        rows = listOf(LocalAudioTrack(1L, "content://1", "أغنية", "فنان", "ألبوم", 120_000L, "audio/mpeg", "Music"))
        uc.scanDeviceLibrary()
        assertNull(uc.state.value.resolveAudioEmptyState())
        uc.updateSearchQuery("غير_موجود_تماما")
        assertEquals(LibraryAudioEmptyState.NO_SEARCH_RESULTS, uc.state.value.resolveAudioEmptyState())

        uc.close()
        scope.cancel()
    }
}
