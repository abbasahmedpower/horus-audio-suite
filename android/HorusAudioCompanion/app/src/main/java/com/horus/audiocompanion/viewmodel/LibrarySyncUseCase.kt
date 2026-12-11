package com.horus.audiocompanion.viewmodel

import com.horus.audiocompanion.data.AudioLibraryCategory
import com.horus.audiocompanion.data.HorusTextNormalizer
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
import com.horus.audiocompanion.engine.HorusLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable

/**
 * Guarantees 4 distinct, unambiguous audio empty/error states (Task 4).
 */
enum class LibraryAudioEmptyState {
    NO_PERMISSION,
    SCAN_FAILED,
    LIBRARY_EMPTY,
    NO_SEARCH_RESULTS,
}

/**
 * Self-explaining MediaStore & Search Diagnostics telemetry surfaced in Debug + Lab tab
 * and mirrored to [HorusLog] (Task 1).
 */
data class LibraryDiagnosticsSnapshot(
    val audioPermissionLabel: String = "DENIED",
    val videoPermissionState: VideoPermissionState = VideoPermissionState.DENIED,
    val mediaStoreAudioRows: Int = 0,
    val mediaStoreVideoRows: Int = 0,
    val lastAudioScanEpochMs: Long? = null,
    val lastAudioScanDurationMs: Long = 0L,
    val lastAudioScanError: String? = null,
    val lastVideoScanEpochMs: Long? = null,
    val lastVideoScanDurationMs: Long = 0L,
    val lastVideoScanError: String? = null,
    val audioObserverEventCount: Int = 0,
    val videoObserverEventCount: Int = 0,
    val lastObserverEventEpochMs: Long? = null,
    val currentQuery: String = "",
    val normalizedQuery: String = "",
    val filteredAudioCount: Int = 0,
    val filteredVideoCount: Int = 0,
    val lastFilterDurationMs: Long = 0L,
)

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
    val isFiltering: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val hasVideoPermission: Boolean = false,
    val videoPermissionState: VideoPermissionState = VideoPermissionState.DENIED,
    val isScanning: Boolean = false,
    val hasScannedOnce: Boolean = false,
    val audioScanError: String? = null,
    val isVideoScanning: Boolean = false,
    val hasScannedVideosOnce: Boolean = false,
    val videoScanError: String? = null,
    val diagnostics: LibraryDiagnosticsSnapshot = LibraryDiagnosticsSnapshot(),
) {
    val unifiedMatchCount: Int get() = filteredTracks.size + filteredVideos.size

    /**
     * Resolves the exact empty/error state for Audio Library — guaranteed to distinguish
     * NO_PERMISSION vs SCAN_FAILED vs LIBRARY_EMPTY vs NO_SEARCH_RESULTS.
     */
    fun resolveAudioEmptyState(): LibraryAudioEmptyState? = when {
        !hasAudioPermission -> LibraryAudioEmptyState.NO_PERMISSION
        audioScanError != null -> LibraryAudioEmptyState.SCAN_FAILED
        isScanning || isFiltering -> null
        hasScannedOnce && tracks.isEmpty() -> LibraryAudioEmptyState.LIBRARY_EMPTY
        tracks.isNotEmpty() && filteredTracks.isEmpty() -> LibraryAudioEmptyState.NO_SEARCH_RESULTS
        else -> null
    }
}

/**
 * Clean-room UseCase managing MediaStore permissions (full, Android 14+ partial, denied),
 * ON_RESUME re-checks, debounced ContentObserver live refreshes, off-main-thread debounced
 * unified Arabic/English search (`Dispatchers.Default`, 200 ms), diagnostics, and DataStore prefs.
 */
class LibrarySyncUseCase(
    private val dataSource: MediaLibraryDataSource,
    private val scope: CoroutineScope,
    private val observerDebounceMs: Long = 350L,
    private val preferencesStore: LibraryPreferencesStore? = null,
    private val searchDebounceMs: Long = 200L,
    private val filterDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : Closeable {

    private val initialAudioGranted = dataSource.hasReadAudioPermission()
    private val initialVideoPerm = dataSource.getVideoPermissionState()
    private val _state = MutableStateFlow(
        LibraryUiState(
            hasAudioPermission = initialAudioGranted,
            hasVideoPermission = initialVideoPerm != VideoPermissionState.DENIED,
            videoPermissionState = initialVideoPerm,
            diagnostics = LibraryDiagnosticsSnapshot(
                audioPermissionLabel = if (initialAudioGranted) "GRANTED" else "DENIED",
                videoPermissionState = initialVideoPerm,
            ),
        ),
    )
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    private var audioDebounceJob: Job? = null
    private var videoDebounceJob: Job? = null
    private var filterJob: Job? = null
    private val observerHandle: Closeable

    init {
        HorusLog.log(
            "HorusLibrary",
            "Init: audioPerm=${if (initialAudioGranted) "GRANTED" else "DENIED"} videoPerm=${initialVideoPerm.name}",
        )
        observerHandle = dataSource.observeMediaChanges(
            onAudioChanged = { onAudioContentObserverChanged() },
            onVideoChanged = { onVideoContentObserverChanged() },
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
            cur.copy(
                selectedCategory = prefs.audioCategory,
                selectedTab = prefs.musicTab,
                audioSortOrder = prefs.audioSortOrder,
                selectedVideoTab = prefs.videoTab,
                videoSortOrder = prefs.videoSortOrder,
            )
        }
        scheduleFilterRecompute(debounceMs = 0L)
    }

    private fun onAudioContentObserverChanged() {
        val now = System.currentTimeMillis()
        _state.update { cur ->
            cur.copy(
                diagnostics = cur.diagnostics.copy(
                    audioObserverEventCount = cur.diagnostics.audioObserverEventCount + 1,
                    lastObserverEventEpochMs = now,
                ),
            )
        }
        HorusLog.log("HorusLibrary", "ContentObserver audio change #${_state.value.diagnostics.audioObserverEventCount}")
        audioDebounceJob?.cancel()
        audioDebounceJob = scope.launch {
            if (observerDebounceMs > 0L) delay(observerDebounceMs)
            if (dataSource.hasReadAudioPermission()) {
                scanDeviceLibrary()
            }
        }
    }

    private fun onVideoContentObserverChanged() {
        val now = System.currentTimeMillis()
        _state.update { cur ->
            cur.copy(
                diagnostics = cur.diagnostics.copy(
                    videoObserverEventCount = cur.diagnostics.videoObserverEventCount + 1,
                    lastObserverEventEpochMs = now,
                ),
            )
        }
        HorusLog.log("HorusLibrary", "ContentObserver video change #${_state.value.diagnostics.videoObserverEventCount}")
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
        HorusLog.log("HorusLibrary", "Audio permission refreshed: ${if (granted) "GRANTED" else "DENIED"}")
        _state.update { cur ->
            cur.copy(
                hasAudioPermission = granted,
                audioScanError = if (granted) cur.audioScanError else null,
                tracks = if (granted) cur.tracks else emptyList(),
                filteredTracks = if (granted) cur.filteredTracks else emptyList(),
                diagnostics = cur.diagnostics.copy(
                    audioPermissionLabel = if (granted) "GRANTED" else "DENIED",
                    mediaStoreAudioRows = if (granted) cur.diagnostics.mediaStoreAudioRows else 0,
                    filteredAudioCount = if (granted) cur.diagnostics.filteredAudioCount else 0,
                ),
            )
        }
        if (granted) {
            scanDeviceLibrary()
        }
    }

    fun refreshVideoPermissionAndScan() {
        val permState = dataSource.getVideoPermissionState()
        val granted = permState != VideoPermissionState.DENIED
        HorusLog.log("HorusLibrary", "Video permission refreshed: ${permState.name}")
        _state.update { cur ->
            cur.copy(
                hasVideoPermission = granted,
                videoPermissionState = permState,
                videoScanError = if (granted) cur.videoScanError else null,
                videos = if (granted) cur.videos else emptyList(),
                filteredVideos = if (granted) cur.filteredVideos else emptyList(),
                diagnostics = cur.diagnostics.copy(
                    videoPermissionState = permState,
                    mediaStoreVideoRows = if (granted) cur.diagnostics.mediaStoreVideoRows else 0,
                    filteredVideoCount = if (granted) cur.diagnostics.filteredVideoCount else 0,
                ),
            )
        }
        if (granted) {
            scanDeviceVideos()
        }
    }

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
                diagnostics = cur.diagnostics.copy(
                    audioPermissionLabel = if (nowAudio) "GRANTED" else "DENIED",
                    videoPermissionState = nowVideoState,
                ),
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
                        diagnostics = cur.diagnostics.copy(
                            audioPermissionLabel = "DENIED",
                            mediaStoreAudioRows = 0,
                            filteredAudioCount = 0,
                        ),
                    )
                }
                return@launch
            }
            val startMs = System.currentTimeMillis()
            _state.update { cur ->
                cur.copy(hasAudioPermission = true, isScanning = true, audioScanError = null)
            }
            try {
                val found = dataSource.scanDeviceLibrary()
                val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val snap = _state.value
                val effectiveSort = effectiveAudioSortOrder(snap.selectedTab, snap.audioSortOrder)
                val filtered = withContext(filterDispatcher) {
                    LocalAudioLibraryFilter.filterTracks(
                        tracks = found,
                        query = snap.searchQuery,
                        category = snap.selectedCategory,
                        sortOrder = effectiveSort,
                    )
                }
                val doneAt = System.currentTimeMillis()
                HorusLog.log(
                    "HorusLibrary",
                    "Audio scan OK: rows=${found.size}, filtered=${filtered.size}, duration=${durationMs}ms, query='${snap.searchQuery}'",
                )
                _state.update { cur ->
                    cur.copy(
                        tracks = found,
                        filteredTracks = filtered,
                        isScanning = false,
                        hasScannedOnce = true,
                        audioScanError = null,
                        diagnostics = cur.diagnostics.copy(
                            audioPermissionLabel = "GRANTED",
                            mediaStoreAudioRows = found.size,
                            lastAudioScanEpochMs = doneAt,
                            lastAudioScanDurationMs = durationMs,
                            lastAudioScanError = null,
                            filteredAudioCount = filtered.size,
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val errMsg = t.message?.takeIf { it.isNotBlank() } ?: "Audio scan failed (${t::class.simpleName})"
                HorusLog.log("HorusLibrary", "Audio scan FAILED (${durationMs}ms): $errMsg")
                _state.update { cur ->
                    cur.copy(
                        isScanning = false,
                        hasScannedOnce = true,
                        audioScanError = errMsg,
                        diagnostics = cur.diagnostics.copy(
                            lastAudioScanEpochMs = System.currentTimeMillis(),
                            lastAudioScanDurationMs = durationMs,
                            lastAudioScanError = errMsg,
                        ),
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
                        diagnostics = cur.diagnostics.copy(
                            videoPermissionState = permState,
                            mediaStoreVideoRows = 0,
                            filteredVideoCount = 0,
                        ),
                    )
                }
                return@launch
            }
            val startMs = System.currentTimeMillis()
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
                val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val snap = _state.value
                val filtered = withContext(filterDispatcher) {
                    LocalAudioLibraryFilter.filterVideos(
                        videos = foundVideos,
                        query = snap.searchQuery,
                        sortOrder = snap.videoSortOrder,
                    )
                }
                val doneAt = System.currentTimeMillis()
                HorusLog.log(
                    "HorusLibrary",
                    "Video scan OK (${permState.name}): rows=${foundVideos.size}, filtered=${filtered.size}, duration=${durationMs}ms",
                )
                _state.update { cur ->
                    cur.copy(
                        videos = foundVideos,
                        filteredVideos = filtered,
                        isVideoScanning = false,
                        hasScannedVideosOnce = true,
                        videoScanError = null,
                        diagnostics = cur.diagnostics.copy(
                            videoPermissionState = permState,
                            mediaStoreVideoRows = foundVideos.size,
                            lastVideoScanEpochMs = doneAt,
                            lastVideoScanDurationMs = durationMs,
                            lastVideoScanError = null,
                            filteredVideoCount = filtered.size,
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val errMsg = t.message?.takeIf { it.isNotBlank() } ?: "Video scan failed (${t::class.simpleName})"
                HorusLog.log("HorusLibrary", "Video scan FAILED (${durationMs}ms): $errMsg")
                _state.update { cur ->
                    cur.copy(
                        isVideoScanning = false,
                        hasScannedVideosOnce = true,
                        videoScanError = errMsg,
                        diagnostics = cur.diagnostics.copy(
                            lastVideoScanEpochMs = System.currentTimeMillis(),
                            lastVideoScanDurationMs = durationMs,
                            lastVideoScanError = errMsg,
                        ),
                    )
                }
            }
        }
    }

    fun selectAudioCategory(category: AudioLibraryCategory) {
        _state.update { current -> current.copy(selectedCategory = category) }
        scheduleFilterRecompute(debounceMs = 0L)
        preferencesStore?.let { store ->
            scope.launch { runCatching { store.setAudioCategory(category) } }
        }
    }

    fun selectLibraryTab(tab: MusicLibraryTab) {
        _state.update { current -> current.copy(selectedTab = tab) }
        scheduleFilterRecompute(debounceMs = 0L)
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
        _state.update { current -> current.copy(audioSortOrder = sortOrder) }
        scheduleFilterRecompute(debounceMs = 0L)
        preferencesStore?.let { store ->
            scope.launch { runCatching { store.setAudioSortOrder(sortOrder) } }
        }
    }

    fun selectVideoSortOrder(sortOrder: LibrarySortOrder) {
        _state.update { current -> current.copy(videoSortOrder = sortOrder) }
        scheduleFilterRecompute(debounceMs = 0L)
        preferencesStore?.let { store ->
            scope.launch { runCatching { store.setVideoSortOrder(sortOrder) } }
        }
    }

    /**
     * Task 3 fix: NEVER filters synchronously inside `_state.update { }`.
     * Updates only `searchQuery` immediately so typing stays 60fps smooth, cancels any
     * in-flight stale filter job, debounces ~200 ms, and executes cached filtering on
     * [filterDispatcher] (`Dispatchers.Default`).
     */
    fun updateSearchQuery(query: String) {
        val norm = HorusTextNormalizer.normalize(query)
        _state.update { current ->
            current.copy(
                searchQuery = query,
                isFiltering = searchDebounceMs > 0L,
                diagnostics = current.diagnostics.copy(
                    currentQuery = query,
                    normalizedQuery = norm,
                ),
            )
        }
        scheduleFilterRecompute(debounceMs = searchDebounceMs)
    }

    fun clearSearchAndFilters() {
        _state.update { current ->
            current.copy(
                searchQuery = "",
                selectedCategory = AudioLibraryCategory.ALL_AUDIO,
                diagnostics = current.diagnostics.copy(
                    currentQuery = "",
                    normalizedQuery = "",
                ),
            )
        }
        scheduleFilterRecompute(debounceMs = 0L)
        preferencesStore?.let { store ->
            scope.launch { runCatching { store.setAudioCategory(AudioLibraryCategory.ALL_AUDIO) } }
        }
    }

    private fun scheduleFilterRecompute(debounceMs: Long) {
        filterJob?.cancel()
        filterJob = scope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            val snapshot = _state.value
            val startNs = System.nanoTime()
            val effectiveAudioSort = effectiveAudioSortOrder(snapshot.selectedTab, snapshot.audioSortOrder)
            val unified = withContext(filterDispatcher) {
                LocalAudioLibraryFilter.searchUnified(
                    tracks = snapshot.tracks,
                    videos = snapshot.videos,
                    query = snapshot.searchQuery,
                    category = snapshot.selectedCategory,
                    audioSortOrder = effectiveAudioSort,
                    videoSortOrder = snapshot.videoSortOrder,
                )
            }
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            val normQuery = HorusTextNormalizer.normalize(snapshot.searchQuery)
            HorusLog.log(
                "HorusLibrary",
                "Filter done (${elapsedMs}ms): query='${snapshot.searchQuery}' norm='$normQuery' audio=${unified.tracks.size}/${snapshot.tracks.size} video=${unified.videos.size}/${snapshot.videos.size}",
            )
            _state.update { cur ->
                if (cur.searchQuery != snapshot.searchQuery ||
                    cur.selectedCategory != snapshot.selectedCategory ||
                    cur.selectedTab != snapshot.selectedTab ||
                    cur.audioSortOrder != snapshot.audioSortOrder ||
                    cur.videoSortOrder != snapshot.videoSortOrder
                ) {
                    cur
                } else {
                    cur.copy(
                        filteredTracks = unified.tracks,
                        filteredVideos = unified.videos,
                        isFiltering = false,
                        diagnostics = cur.diagnostics.copy(
                            currentQuery = snapshot.searchQuery,
                            normalizedQuery = normQuery,
                            filteredAudioCount = unified.tracks.size,
                            filteredVideoCount = unified.videos.size,
                            lastFilterDurationMs = elapsedMs,
                        ),
                    )
                }
            }
        }
    }

    private fun effectiveAudioSortOrder(
        tab: MusicLibraryTab,
        userSort: LibrarySortOrder,
    ): LibrarySortOrder = if (tab == MusicLibraryTab.RECENTLY_ADDED) {
        LibrarySortOrder.RECENTLY_ADDED
    } else {
        userSort
    }

    override fun close() {
        filterJob?.cancel()
        audioDebounceJob?.cancel()
        videoDebounceJob?.cancel()
        runCatching { observerHandle.close() }
    }
}
