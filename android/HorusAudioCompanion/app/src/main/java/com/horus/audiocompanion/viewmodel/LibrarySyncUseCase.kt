package com.horus.audiocompanion.viewmodel

import com.horus.audiocompanion.data.AudioLibraryCategory
import com.horus.audiocompanion.data.LocalAudioLibraryFilter
import com.horus.audiocompanion.data.LocalAudioTrack
import com.horus.audiocompanion.data.LocalVideoItem
import com.horus.audiocompanion.data.MediaLibraryDataSource
import com.horus.audiocompanion.data.MusicLibraryTab
import com.horus.audiocompanion.data.VideoPermissionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.Closeable

data class LibraryUiState(
    val tracks: List<LocalAudioTrack> = emptyList(),
    val filteredTracks: List<LocalAudioTrack> = emptyList(),
    val selectedCategory: AudioLibraryCategory = AudioLibraryCategory.ALL_AUDIO,
    val selectedTab: MusicLibraryTab = MusicLibraryTab.TRACKS,
    val videos: List<LocalVideoItem> = emptyList(),
    val searchQuery: String = "",
    val hasAudioPermission: Boolean = false,
    val hasVideoPermission: Boolean = false,
    val videoPermissionState: VideoPermissionState = VideoPermissionState.DENIED,
    val isScanning: Boolean = false,
    val hasScannedOnce: Boolean = false,
    val isVideoScanning: Boolean = false,
    val hasScannedVideosOnce: Boolean = false,
)

/**
 * Clean-room UseCase managing MediaStore permissions (full, Android 14+ partial, denied),
 * ON_RESUME re-checks, and debounced ContentObserver live refreshes.
 */
class LibrarySyncUseCase(
    private val dataSource: MediaLibraryDataSource,
    private val scope: CoroutineScope,
    private val observerDebounceMs: Long = 350L,
) : Closeable {

    private val initialVideoPerm = dataSource.getVideoPermissionState()
    private val _state = MutableStateFlow(
        LibraryUiState(
            hasAudioPermission = dataSource.hasReadAudioPermission(),
            hasVideoPermission = initialVideoPerm != VideoPermissionState.DENIED,
            videoPermissionState = initialVideoPerm,
        ),
    )
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    private var audioDebounceJob: Job? = null
    private var videoDebounceJob: Job? = null
    private val observerHandle: Closeable

    init {
        observerHandle = dataSource.observeMediaChanges(
            onAudioChanged = { scheduleDebouncedAudioScan() },
            onVideoChanged = { scheduleDebouncedVideoScan() },
        )
        if (_state.value.hasAudioPermission) {
            scanDeviceLibrary()
        }
        if (_state.value.hasVideoPermission) {
            scanDeviceVideos()
        }
    }

    private fun scheduleDebouncedAudioScan() {
        audioDebounceJob?.cancel()
        audioDebounceJob = scope.launch {
            if (observerDebounceMs > 0L) delay(observerDebounceMs)
            if (dataSource.hasReadAudioPermission()) {
                scanDeviceLibrary()
            }
        }
    }

    private fun scheduleDebouncedVideoScan() {
        videoDebounceJob?.cancel()
        videoDebounceJob = scope.launch {
            if (observerDebounceMs > 0L) delay(observerDebounceMs)
            if (dataSource.getVideoPermissionState() != VideoPermissionState.DENIED) {
                scanDeviceVideos()
            }
        }
    }

    fun refreshAudioPermissionAndScan() {
        val granted = dataSource.hasReadAudioPermission()
        _state.update { cur ->
            cur.copy(
                hasAudioPermission = granted,
                tracks = if (granted) cur.tracks else emptyList(),
                filteredTracks = if (granted) cur.filteredTracks else emptyList(),
            )
        }
        if (granted) {
            scanDeviceLibrary()
        }
    }

    fun refreshVideoPermissionAndScan() {
        val permState = dataSource.getVideoPermissionState()
        val granted = permState != VideoPermissionState.DENIED
        _state.update { cur ->
            cur.copy(
                hasVideoPermission = granted,
                videoPermissionState = permState,
                videos = if (granted) cur.videos else emptyList(),
            )
        }
        if (granted) {
            scanDeviceVideos()
        }
    }

    /**
     * Called from Activity ON_RESUME so permissions granted in Android Settings or Android 14
     * "Select more" dialogs take effect immediately without restarting the app.
     */
    fun onAppResumed() {
        val prev = _state.value
        val nowAudio = dataSource.hasReadAudioPermission()
        val nowVideoState = dataSource.getVideoPermissionState()
        val nowVideo = nowVideoState != VideoPermissionState.DENIED

        val audioNewlyGranted = !prev.hasAudioPermission && nowAudio
        val videoChangedOrExpanded = (prev.videoPermissionState != nowVideoState && nowVideo) ||
            (nowVideoState == VideoPermissionState.PARTIAL_ACCESS)

        _state.update { cur ->
            cur.copy(
                hasAudioPermission = nowAudio,
                hasVideoPermission = nowVideo,
                videoPermissionState = nowVideoState,
                tracks = if (nowAudio) cur.tracks else emptyList(),
                filteredTracks = if (nowAudio) cur.filteredTracks else emptyList(),
                videos = if (nowVideo) cur.videos else emptyList(),
            )
        }

        if (audioNewlyGranted || (nowAudio && !prev.hasScannedOnce)) {
            scanDeviceLibrary()
        }
        if (videoChangedOrExpanded || (nowVideo && !prev.hasScannedVideosOnce)) {
            scanDeviceVideos()
        }
    }

    fun scanDeviceLibrary() {
        scope.launch {
            val granted = dataSource.hasReadAudioPermission()
            if (!granted) {
                _state.update { cur ->
                    cur.copy(
                        hasAudioPermission = false,
                        tracks = emptyList(),
                        filteredTracks = emptyList(),
                        isScanning = false,
                    )
                }
                return@launch
            }
            _state.update { cur -> cur.copy(hasAudioPermission = true, isScanning = true) }
            val found = dataSource.scanDeviceLibrary()
            _state.update { cur ->
                cur.copy(
                    tracks = found,
                    filteredTracks = LocalAudioLibraryFilter.filterTracks(found, cur.searchQuery, cur.selectedCategory),
                    isScanning = false,
                    hasScannedOnce = true,
                )
            }
        }
    }

    fun scanDeviceVideos() {
        scope.launch {
            val permState = dataSource.getVideoPermissionState()
            val granted = permState != VideoPermissionState.DENIED
            if (!granted) {
                _state.update { cur ->
                    cur.copy(
                        hasVideoPermission = false,
                        videoPermissionState = permState,
                        videos = emptyList(),
                        isVideoScanning = false,
                    )
                }
                return@launch
            }
            _state.update { cur ->
                cur.copy(
                    hasVideoPermission = true,
                    videoPermissionState = permState,
                    isVideoScanning = true,
                )
            }
            val foundVideos = dataSource.scanDeviceVideos()
            _state.update { cur ->
                cur.copy(
                    videos = foundVideos,
                    isVideoScanning = false,
                    hasScannedVideosOnce = true,
                )
            }
        }
    }

    fun selectAudioCategory(category: AudioLibraryCategory) {
        _state.update { current ->
            current.copy(
                selectedCategory = category,
                filteredTracks = LocalAudioLibraryFilter.filterTracks(current.tracks, current.searchQuery, category),
            )
        }
    }

    fun selectLibraryTab(tab: MusicLibraryTab) {
        _state.update { current -> current.copy(selectedTab = tab) }
    }

    fun updateSearchQuery(query: String) {
        _state.update { current ->
            current.copy(
                searchQuery = query,
                filteredTracks = LocalAudioLibraryFilter.filterTracks(current.tracks, query, current.selectedCategory),
            )
        }
    }

    override fun close() {
        audioDebounceJob?.cancel()
        videoDebounceJob?.cancel()
        runCatching { observerHandle.close() }
    }
}
