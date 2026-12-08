package com.horus.audiocompanion.viewmodel

import com.horus.audiocompanion.data.LocalAudioTrack
import com.horus.audiocompanion.data.LocalVideoItem
import com.horus.audiocompanion.data.MediaLibraryDataSource
import com.horus.audiocompanion.data.VideoPermissionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            return if (audioGranted) audioTracks else emptyList()
        }

        override suspend fun scanDeviceVideos(): List<LocalVideoItem> {
            videoScanCalls.incrementAndGet()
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
        val useCase = LibrarySyncUseCase(ds, scope, observerDebounceMs = 20L)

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
        val useCase = LibrarySyncUseCase(ds, scope, observerDebounceMs = 20L)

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
}
