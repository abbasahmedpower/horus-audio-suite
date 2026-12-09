package com.horus.audiocompanion.viewmodel

import com.horus.audiocompanion.data.AudioLibraryCategory
import com.horus.audiocompanion.data.LibraryPreferences
import com.horus.audiocompanion.data.LibraryPreferencesStore
import com.horus.audiocompanion.data.LibrarySortOrder
import com.horus.audiocompanion.data.LocalAudioLibraryFilter
import com.horus.audiocompanion.data.LocalAudioTrack
import com.horus.audiocompanion.data.LocalVideoItem
import com.horus.audiocompanion.data.MediaLibraryDataSource
import com.horus.audiocompanion.data.MusicLibraryTab
import com.horus.audiocompanion.data.VideoLibraryTab
import com.horus.audiocompanion.data.VideoPermissionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.Closeable

data class LibraryUiState(
    val tracks: List<LocalAudioTrack> = emptyList(),
    val filteredTracks: List<LocalAudioTrack> = emptyList(),
    val selectedCategory: AudioLibraryCategory = AudioLibraryCategory.ALL_AUDIO,
    val selectedTab: MusicLibraryTab = MusicLibraryTab.TRACKS,
    val audioSortOrder: LibrarySortOrder = LibrarySortOrder.TITLE_ASC,
    val videos: List<LocalVideoItem> = emptyList(),
    val filteredVideos: List<LocalVideoItem> = emptyList(),
    val selectedVideoTab: VideoLibraryTab = VideoLibraryTab.VIDEOS,
    val videoSortOrder: LibrarySortOrder = LibrarySortOrder.TITLE_ASC,
    val searchQuery: String = "",
    val hasAudioPermission: Boolean = false,
    val hasVideoPermission: Boolean = false,
    val videoPermissionState: VideoPermissionState = VideoPermissionState.DENIED,
    val isScanning: Boolean = false,
    val hasScannedOnce: Boolean = false,
    val audioScanError: String? = null,
    val isVideoScanning: Boolean = false,
    val hasScannedVideosOnce: Boolean = false,
    val videoScanError: String? = null,
) {
    val unifiedMatchCount: Int get() = filteredTracks.size + filteredVideos.size
}

/**
 * Clean-room UseCase managing MediaStore permissions (full, Android 14+ partial, denied),
 * ON_RESUME re-checks, debounced ContentObserver live refreshes, unified Arabic/English
 * Audio + Video search, sorting, folder grouping, error states, and DataStore preferences.
 */
class LibrarySyncUseCase(
    private val dataSource: MediaLibraryDataSource,
    private val scope: CoroutineScope,
    private val observerDebounceMs: Long = 350L,
    private val preferencesStore: LibraryPreferencesStore? = null,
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
        if (preferencesStore != null) {
            scope.launch {
                val saved = runCatching { preferencesStore.libraryPreferences.first() }
                    .getOrDefault(LibraryPreferences())
                applyPreferences(saved)
            }
        }
        if (_state.value.hasAudioPermission) {
            scanDeviceLibrary()
        }
        if (_state.value.hasVideoPermission) {
            scanDeviceVideos()
        }
    }

    private fun applyPreferences(prefs: LibraryPreferences) {
        _state.update { cur ->
            val unified = LocalAudioLibraryFilter.searchUnified(
                tracks = cur.tracks,
                videos = cur.videos,
                query = cur.searchQuery,
                category = prefs.audioCategory,
                audioSortOrder = prefs.audioSortOrder,
                videoSortOrder = prefs.videoSortOrder,
            )
            cur.copy(
                selectedCategory = prefs.audioCategory,
                selectedTab = prefs.musicTab,
                audioSortOrder = prefs.audioSortOrder,
                selectedVideoTab = prefs.videoTab,
                videoSortOrder = prefs.videoSortOrder,
                filteredTracks = unified.tracks,
                filteredVideos = unified.videos,
            )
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
                audioScanError = if (granted) cur.audioScanError else null,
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
                videoScanError = if (granted) cur.videoScanError else null,
                videos = if (granted) cur.videos else emptyList(),
                filteredVideos = if (granted) cur.filteredVideos else emptyList(),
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
                audioScanError = if (nowAudio) cur.audioScanError else null,
                videoScanError = if (nowVideo) cur.videoScanError else null,
                tracks = if (nowAudio) cur.tracks else emptyList(),
                filteredTracks = if (nowAudio) cur.filteredTracks else emptyList(),
                videos = if (nowVideo) cur.videos else emptyList(),
                filteredVideos = if (nowVideo) cur.filteredVideos else emptyList(),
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
                        audioScanError = null,
                    )
                }
                return@launch
            }
            _state.update { cur ->
                cur.copy(hasAudioPermission = true, isScanning = true, audioScanError = null)
            }
            try {
                val found = dataSource.scanDeviceLibrary()
                _state.update { cur ->
                    cur.copy(
                        tracks = found,
                        filteredTracks = LocalAudioLibraryFilter.filterTracks(
                            tracks = found,
                            query = cur.searchQuery,
                            category = cur.selectedCategory,
                            sortOrder = cur.audioSortOrder,
                        ),
                        isScanning = false,
                        hasScannedOnce = true,
                        audioScanError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _state.update { cur ->
                    cur.copy(
                        isScanning = false,
                        hasScannedOnce = true,
                        audioScanError = t.message?.takeIf { it.isNotBlank() } ?: "Audio scan failed (${t::class.simpleName})",
                    )
                }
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
                        filteredVideos = emptyList(),
                        isVideoScanning = false,
                        videoScanError = null,
                    )
                }
                return@launch
            }
            _state.update { cur ->
                cur.copy(
                    hasVideoPermission = true,
                    videoPermissionState = permState,
                    isVideoScanning = true,
                    videoScanError = null,
                )
            }
            try {
                val foundVideos = dataSource.scanDeviceVideos()
                _state.update { cur ->
                    cur.copy(
                        videos = foundVideos,
                        filteredVideos = LocalAudioLibraryFilter.filterVideos(
                            videos = foundVideos,
                            query = cur.searchQuery,
                            sortOrder = cur.videoSortOrder,
                        ),
                        isVideoScanning = false,
                        hasScannedVideosOnce = true,
                        videoScanError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _state.update { cur ->
                    cur.copy(
                        isVideoScanning = false,
                        hasScannedVideosOnce = true,
                        videoScanError = t.message?.takeIf { it.isNotBlank() } ?: "Video scan failed (${t::class.simpleName})",
                    )
                }
            }
        }
    }

    fun selectAudioCategory(category: AudioLibraryCategory) {
        _state.update { current ->
            current.copy(
                selectedCategory = category,
                filteredTracks = LocalAudioLibraryFilter.filterTracks(
                    tracks = current.tracks,
                    query = current.searchQuery,
                    category = category,
                    sortOrder = current.audioSortOrder,
                ),
            )
        }
        preferencesStore?.let { store ->
            scope.launch { runCatching { store.setAudioCategory(category) } }
        }
    }

    fun selectLibraryTab(tab: MusicLibraryTab) {
        _state.update { current -> current.copy(selectedTab = tab) }
        preferencesStore?.let { store ->
            scope.launch { runCatching { store.setMusicTab(tab) } }
        }
    }

    fun selectVideoTab(tab: VideoLibraryTab) {
        _state.update { current -> current.copy(selectedVideoTab = tab) }
        preferencesStore?.let { store ->
            scope.launch { runCatching { store.setVideoTab(tab) } }
        }
    }

    fun selectAudioSortOrder(sortOrder: LibrarySortOrder) {
        _state.update { current ->
            current.copy(
                audioSortOrder = sortOrder,
                filteredTracks = LocalAudioLibraryFilter.filterTracks(
                    tracks = current.tracks,
                    query = current.searchQuery,
                    category = current.selectedCategory,
                    sortOrder = sortOrder,
                ),
            )
        }
        preferencesStore?.let { store ->
            scope.launch { runCatching { store.setAudioSortOrder(sortOrder) } }
        }
    }

    fun selectVideoSortOrder(sortOrder: LibrarySortOrder) {
        _state.update { current ->
            current.copy(
                videoSortOrder = sortOrder,
                filteredVideos = LocalAudioLibraryFilter.filterVideos(
                    videos = current.videos,
                    query = current.searchQuery,
                    sortOrder = sortOrder,
                ),
            )
        }
        preferencesStore?.let { store ->
            scope.launch { runCatching { store.setVideoSortOrder(sortOrder) } }
        }
    }

    fun updateSearchQuery(query: String) {
        _state.update { current ->
            val unified = LocalAudioLibraryFilter.searchUnified(
                tracks = current.tracks,
                videos = current.videos,
                query = query,
                category = current.selectedCategory,
                audioSortOrder = current.audioSortOrder,
                videoSortOrder = current.videoSortOrder,
            )
            current.copy(
                searchQuery = query,
                filteredTracks = unified.tracks,
                filteredVideos = unified.videos,
            )
        }
    }

    fun clearSearchAndFilters() {
        _state.update { current ->
            val unified = LocalAudioLibraryFilter.searchUnified(
                tracks = current.tracks,
                videos = current.videos,
                query = "",
                category = AudioLibraryCategory.ALL_AUDIO,
                audioSortOrder = current.audioSortOrder,
                videoSortOrder = current.videoSortOrder,
            )
            current.copy(
                searchQuery = "",
                selectedCategory = AudioLibraryCategory.ALL_AUDIO,
                filteredTracks = unified.tracks,
                filteredVideos = unified.videos,
            )
        }
        preferencesStore?.let { store ->
            scope.launch { runCatching { store.setAudioCategory(AudioLibraryCategory.ALL_AUDIO) } }
        }
    }

    override fun close() {
        audioDebounceJob?.cancel()
        videoDebounceJob?.cancel()
        runCatching { observerHandle.close() }
    }
}
