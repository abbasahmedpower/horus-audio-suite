package com.horus.audiocompanion.viewmodel

import com.horus.audiocompanion.data.AudioLibraryCategory
import com.horus.audiocompanion.data.LibraryPreferences
import com.horus.audiocompanion.data.LibraryPreferencesStore
import com.horus.audiocompanion.data.LibrarySortOrder
import com.horus.audiocompanion.data.LocalAudioTrack
import com.horus.audiocompanion.data.LocalVideoItem
import com.horus.audiocompanion.data.MediaLibraryDataSource
import com.horus.audiocompanion.data.MusicLibraryTab
import com.horus.audiocompanion.data.VideoLibraryTab
import com.horus.audiocompanion.data.VideoPermissionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class LibrarySyncUseCaseTest {

    private class FakeMediaLibraryDataSource(
        var audioGranted: Boolean = false,
        var videoPerm: VideoPermissionState = VideoPermissionState.DENIED,
        var audioTracks: List<LocalAudioTrack> = emptyList(),
        var videoItems: List<LocalVideoItem> = emptyList(),
        var throwOnAudioScan: Throwable? = null,
        var throwOnVideoScan: Throwable? = null,
    ) : MediaLibraryDataSource {
        val audioScanCalls = AtomicInteger(0)
        val videoScanCalls = AtomicInteger(0)
        val observerClosed = AtomicBoolean(false)
        private var onAudioChangedCb: (() -> Unit)? = null
        private var onVideoChangedCb: (() -> Unit)? = null

        override fun hasReadAudioPermission(): Boolean = audioGranted
        override fun getVideoPermissionState(): VideoPermissionState = videoPerm

        override suspend fun scanDeviceLibrary(): List<LocalAudioTrack> {
            audioScanCalls.incrementAndGet()
            throwOnAudioScan?.let { throw it }
            return if (audioGranted) audioTracks else emptyList()
        }

        override suspend fun scanDeviceVideos(): List<LocalVideoItem> {
            videoScanCalls.incrementAndGet()
            throwOnVideoScan?.let { throw it }
            return if (videoPerm != VideoPermissionState.DENIED) videoItems else emptyList()
        }

        override fun observeMediaChanges(onAudioChanged: () -> Unit, onVideoChanged: () -> Unit): Closeable {
            onAudioChangedCb = onAudioChanged
            onVideoChangedCb = onVideoChanged
            return Closeable { observerClosed.set(true) }
        }

        fun emitAudioMediaChange() = onAudioChangedCb?.invoke()
        fun emitVideoMediaChange() = onVideoChangedCb?.invoke()
    }

    private class FakeLibraryPreferencesStore(
        initial: LibraryPreferences = LibraryPreferences(),
    ) : LibraryPreferencesStore {
        private val flow = MutableStateFlow(initial)
        override val libraryPreferences: Flow<LibraryPreferences> = flow

        override suspend fun setAudioSortOrder(sortOrder: LibrarySortOrder) {
            flow.value = flow.value.copy(audioSortOrder = sortOrder)
        }

        override suspend fun setVideoSortOrder(sortOrder: LibrarySortOrder) {
            flow.value = flow.value.copy(videoSortOrder = sortOrder)
        }

        override suspend fun setAudioCategory(category: AudioLibraryCategory) {
            flow.value = flow.value.copy(audioCategory = category)
        }

        override suspend fun setMusicTab(tab: MusicLibraryTab) {
            flow.value = flow.value.copy(musicTab = tab)
        }

        override suspend fun setVideoTab(tab: VideoLibraryTab) {
            flow.value = flow.value.copy(videoTab = tab)
        }

        fun snapshot(): LibraryPreferences = flow.value
    }

    private fun sampleTrack(id: Long, title: String) = LocalAudioTrack(
        id = id,
        uriString = "content://media/audio/$id",
        title = title,
        artist = "Artist",
        album = "Album",
        durationMs = 180_000L,
        mimeType = "audio/mpeg",
        folderName = "Music",
    )

    private fun sampleVideo(id: Long, title: String) = LocalVideoItem(
        id = id,
        uriString = "content://media/video/$id",
        title = title,
        durationMs = 60_000L,
        mimeType = "video/mp4",
        folderName = "Camera",
        sizeBytes = 5_000_000L,
    )

    @Test
    fun deniedToGrantedOnResume_scansImmediatelyWithoutAppRestart() = runBlocking {
        val ds = FakeMediaLibraryDataSource(
            audioGranted = false,
            videoPerm = VideoPermissionState.DENIED,
            audioTracks = listOf(sampleTrack(1L, "Track One")),
            videoItems = listOf(sampleVideo(10L, "Clip One")),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val useCase = LibrarySyncUseCase(
            ds,
            scope,
            observerDebounceMs = 20L,
            searchDebounceMs = 0L,
            filterDispatcher = Dispatchers.Unconfined,
        )

        assertFalse(useCase.state.value.hasAudioPermission)
        assertFalse(useCase.state.value.hasVideoPermission)
        assertEquals(VideoPermissionState.DENIED, useCase.state.value.videoPermissionState)
        assertEquals(0, ds.audioScanCalls.get())
        assertEquals(0, ds.videoScanCalls.get())

        // User grants both permissions in Settings and returns to app (ON_RESUME)
        ds.audioGranted = true
        ds.videoPerm = VideoPermissionState.FULL_ACCESS
        useCase.onAppResumed()

        assertTrue(useCase.state.value.hasAudioPermission)
        assertTrue(useCase.state.value.hasVideoPermission)
        assertEquals(VideoPermissionState.FULL_ACCESS, useCase.state.value.videoPermissionState)
        assertEquals(1, useCase.state.value.tracks.size)
        assertEquals(1, useCase.state.value.videos.size)

        useCase.close()
        assertTrue(ds.observerClosed.get())
        scope.cancel()
    }

    @Test
    fun android14PartialVideoAccess_surfacesPartialBannerAndRescansWhenUserSelectsMore() = runBlocking {
        val ds = FakeMediaLibraryDataSource(
            audioGranted = false,
            videoPerm = VideoPermissionState.DENIED,
            videoItems = listOf(sampleVideo(1L, "Selected Clip 1")),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val useCase = LibrarySyncUseCase(
            ds,
            scope,
            observerDebounceMs = 20L,
            searchDebounceMs = 0L,
            filterDispatcher = Dispatchers.Unconfined,
        )

        // Android 14 partial access granted
        ds.videoPerm = VideoPermissionState.PARTIAL_ACCESS
        useCase.refreshVideoPermissionAndScan()

        assertEquals(VideoPermissionState.PARTIAL_ACCESS, useCase.state.value.videoPermissionState)
        assertTrue(useCase.state.value.hasVideoPermission)
        assertEquals(1, useCase.state.value.videos.size)

        // User taps "Select more" and selects a second clip, then Activity resumes
        ds.videoItems = listOf(sampleVideo(1L, "Selected Clip 1"), sampleVideo(2L, "Selected Clip 2"))
        useCase.onAppResumed()
        assertEquals(2, useCase.state.value.videos.size)

        // User revokes video permission in Settings, then resumes
        ds.videoPerm = VideoPermissionState.DENIED
        useCase.onAppResumed()
        assertEquals(VideoPermissionState.DENIED, useCase.state.value.videoPermissionState)
        assertFalse(useCase.state.value.hasVideoPermission)
        assertTrue(useCase.state.value.videos.isEmpty())

        useCase.close()
        scope.cancel()
    }

    @Test
    fun contentObservers_debounceRapidUpdatesAndUnregisterOnClose() = runBlocking {
        val ds = FakeMediaLibraryDataSource(
            audioGranted = true,
            videoPerm = VideoPermissionState.FULL_ACCESS,
            audioTracks = listOf(sampleTrack(1L, "Initial")),
            videoItems = listOf(sampleVideo(1L, "Initial Video")),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val useCase = LibrarySyncUseCase(ds, scope, observerDebounceMs = 80L)
        val deadlineInit = System.currentTimeMillis() + 2000L
        while ((!useCase.state.value.hasScannedOnce || !useCase.state.value.hasScannedVideosOnce) &&
            System.currentTimeMillis() < deadlineInit
        ) {
            delay(10L)
        }
        val initialAudioScans = ds.audioScanCalls.get()
        val initialVideoScans = ds.videoScanCalls.get()
        assertEquals(1, initialAudioScans)
        assertEquals(1, initialVideoScans)

        // Burst of 4 rapid MediaStore notifications should collapse into 1 debounced rescan each
        ds.audioTracks = listOf(sampleTrack(1L, "Initial"), sampleTrack(2L, "New Track"))
        ds.videoItems = listOf(sampleVideo(1L, "Initial Video"), sampleVideo(2L, "New Video"))
        repeat(4) {
            ds.emitAudioMediaChange()
            ds.emitVideoMediaChange()
            delay(10L)
        }
        val deadlineRescan = System.currentTimeMillis() + 2000L
        while ((useCase.state.value.tracks.size < 2 || useCase.state.value.videos.size < 2) &&
            System.currentTimeMillis() < deadlineRescan
        ) {
            delay(15L)
        }
        delay(120L)

        assertEquals(initialAudioScans + 1, ds.audioScanCalls.get())
        assertEquals(initialVideoScans + 1, ds.videoScanCalls.get())
        assertEquals(2, useCase.state.value.tracks.size)
        assertEquals(2, useCase.state.value.videos.size)

        useCase.close()
        assertTrue(ds.observerClosed.get())
        scope.cancel()
    }

    @Test
    fun preferencesStore_persistsAndRestoresSortCategoryAndVideoTabsAndUnifiedSearch() = runBlocking {
        val store = FakeLibraryPreferencesStore(
            LibraryPreferences(
                audioSortOrder = LibrarySortOrder.DURATION_DESC,
                videoSortOrder = LibrarySortOrder.FOLDER_ASC,
                audioCategory = AudioLibraryCategory.ALL_AUDIO,
                musicTab = MusicLibraryTab.FOLDERS,
                videoTab = VideoLibraryTab.FOLDERS,
            ),
        )
        val ds = FakeMediaLibraryDataSource(
            audioGranted = true,
            videoPerm = VideoPermissionState.FULL_ACCESS,
            audioTracks = listOf(
                sampleTrack(1L, "أحمد").copy(durationMs = 100_000L),
                sampleTrack(2L, "كِتَاب").copy(durationMs = 300_000L),
            ),
            videoItems = listOf(
                sampleVideo(10L, "مدرسة").copy(folderName = "Zulu"),
                sampleVideo(11L, "أحمد فيديو").copy(folderName = "Alpha"),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val useCase = LibrarySyncUseCase(
            ds,
            scope,
            observerDebounceMs = 20L,
            preferencesStore = store,
            searchDebounceMs = 0L,
            filterDispatcher = Dispatchers.Unconfined,
        )

        // Restored preferences applied immediately
        assertEquals(LibrarySortOrder.DURATION_DESC, useCase.state.value.audioSortOrder)
        assertEquals(LibrarySortOrder.FOLDER_ASC, useCase.state.value.videoSortOrder)
        assertEquals(MusicLibraryTab.FOLDERS, useCase.state.value.selectedTab)
        assertEquals(VideoLibraryTab.FOLDERS, useCase.state.value.selectedVideoTab)
        assertEquals(listOf(2L, 1L), useCase.state.value.filteredTracks.map { it.id })
        assertEquals(listOf(11L, 10L), useCase.state.value.filteredVideos.map { it.id })

        // Unified search filters both audio and video with Arabic normalization
        useCase.updateSearchQuery("احمد")
        assertEquals(1, useCase.state.value.filteredTracks.size)
        assertEquals(1, useCase.state.value.filteredVideos.size)
        assertEquals(2, useCase.state.value.unifiedMatchCount)

        // Updating sort/tab persists back to preferencesStore
        useCase.selectVideoSortOrder(LibrarySortOrder.TITLE_DESC)
        useCase.selectAudioCategory(AudioLibraryCategory.MUSIC)
        useCase.selectVideoTab(VideoLibraryTab.VIDEOS)
        assertEquals(LibrarySortOrder.TITLE_DESC, store.snapshot().videoSortOrder)
        assertEquals(AudioLibraryCategory.MUSIC, store.snapshot().audioCategory)
        assertEquals(VideoLibraryTab.VIDEOS, store.snapshot().videoTab)

        // Clear search & filters restores full lists
        useCase.clearSearchAndFilters()
        assertEquals("", useCase.state.value.searchQuery)
        assertEquals(AudioLibraryCategory.ALL_AUDIO, useCase.state.value.selectedCategory)
        assertEquals(2, useCase.state.value.filteredTracks.size)
        assertEquals(2, useCase.state.value.filteredVideos.size)

        useCase.close()
        scope.cancel()
    }

    @Test
    fun scanErrors_surfaceHonestlyAndClearOnRetry() = runBlocking {
        val ds = FakeMediaLibraryDataSource(
            audioGranted = true,
            videoPerm = VideoPermissionState.FULL_ACCESS,
            audioTracks = listOf(sampleTrack(1L, "Recovered Track")),
            videoItems = listOf(sampleVideo(10L, "Recovered Video")),
            throwOnAudioScan = SecurityException("Audio MediaStore denied"),
            throwOnVideoScan = IllegalStateException("Video cursor unavailable"),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val useCase = LibrarySyncUseCase(
            ds,
            scope,
            observerDebounceMs = 20L,
            searchDebounceMs = 0L,
            filterDispatcher = Dispatchers.Unconfined,
        )

        assertNotNull(useCase.state.value.audioScanError)
        assertTrue(useCase.state.value.audioScanError!!.contains("Audio MediaStore denied"))
        assertNotNull(useCase.state.value.videoScanError)
        assertTrue(useCase.state.value.videoScanError!!.contains("Video cursor unavailable"))
        assertFalse(useCase.state.value.isScanning)
        assertFalse(useCase.state.value.isVideoScanning)

        // Retry after transient error resolves
        ds.throwOnAudioScan = null
        ds.throwOnVideoScan = null
        useCase.scanDeviceLibrary()
        useCase.scanDeviceVideos()

        assertNull(useCase.state.value.audioScanError)
        assertNull(useCase.state.value.videoScanError)
        assertEquals(1, useCase.state.value.filteredTracks.size)
        assertEquals(1, useCase.state.value.filteredVideos.size)

        useCase.close()
        scope.cancel()
    }
}
