package com.horus.audiocompanion.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horus.audiocompanion.audio.AcousticLocatorEngine
import com.horus.audiocompanion.audio.AcousticLocatorUiState
import com.horus.audiocompanion.audio.AudioSessionCoordinator
import com.horus.audiocompanion.audio.HorusAudioStreamType
import com.horus.audiocompanion.audio.HorusDspPreset
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor
import com.horus.audiocompanion.audio.HorusMusicPlayer
import com.horus.audiocompanion.audio.LocatorChannel
import com.horus.audiocompanion.audio.LocatorMode
import com.horus.audiocompanion.audio.MusicPlayerUiState
import com.horus.audiocompanion.audio.SoundProfile
import com.horus.audiocompanion.data.AudioLibraryCategory
import com.horus.audiocompanion.data.HorusPreferencesRepository
import com.horus.audiocompanion.data.LocalAudioLibraryFilter
import com.horus.audiocompanion.data.LocalAudioLibraryRepository
import com.horus.audiocompanion.data.LocalAudioTrack
import com.horus.audiocompanion.data.LocalVideoItem
import com.horus.audiocompanion.data.MusicLibraryTab
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LibraryUiState(
    val tracks: List<LocalAudioTrack> = emptyList(),
    val filteredTracks: List<LocalAudioTrack> = emptyList(),
    val selectedCategory: AudioLibraryCategory = AudioLibraryCategory.ALL_AUDIO,
    val selectedTab: MusicLibraryTab = MusicLibraryTab.TRACKS,
    val videos: List<LocalVideoItem> = emptyList(),
    val searchQuery: String = "",
    val hasAudioPermission: Boolean = false,
    val hasVideoPermission: Boolean = false,
    val isScanning: Boolean = false,
    val hasScannedOnce: Boolean = false,
)

@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val musicPlayer: HorusMusicPlayer,
    private val locator: AcousticLocatorEngine,
    private val prefs: HorusPreferencesRepository,
    private val libraryRepo: LocalAudioLibraryRepository,
    private val sessionCoordinator: AudioSessionCoordinator,
    val media3AudioProcessor: HorusMedia3AudioProcessor,
) : ViewModel() {
    val playerState: StateFlow<MusicPlayerUiState> = musicPlayer.state
    val locatorState: StateFlow<AcousticLocatorUiState> = locator.state
    private var sleepTimerJob: Job? = null

    private val _libraryState = MutableStateFlow(
        LibraryUiState(
            hasAudioPermission = libraryRepo.hasReadAudioPermission(),
            hasVideoPermission = libraryRepo.hasAnyVideoPermission(),
        ),
    )
    val libraryState: StateFlow<LibraryUiState> = _libraryState.asStateFlow()

    init {
        sessionCoordinator.registerStopHandler(HorusAudioStreamType.HORUS_MUSIC) { musicPlayer.stop() }
        sessionCoordinator.registerStopHandler(HorusAudioStreamType.FIND_MY_BUDS) { locator.requestStop("Yielded to new HORUS session") }
        viewModelScope.launch {
            val savedProfile = prefs.soundProfileName.first()?.let { name ->
                runCatching { SoundProfile.valueOf(name) }.getOrNull()
            } ?: SoundProfile.BALANCED
            val savedBands = prefs.customEqBands.first() ?: HorusDspPreset.OPEN_FIT_BALANCED.bandsDb
            musicPlayer.restorePreferences(savedProfile, savedBands)
        }
        if (libraryRepo.hasReadAudioPermission()) {
            scanDeviceLibrary()
        }
        if (libraryRepo.hasAnyVideoPermission()) {
            scanDeviceVideos()
        }
    }

    fun onVideoPlaybackStarted() {
        sessionCoordinator.acquireSession(HorusAudioStreamType.HORUS_VIDEO)
    }

    fun onVideoPlaybackClosed() {
        sessionCoordinator.releaseSession(HorusAudioStreamType.HORUS_VIDEO, 0L)
    }

    fun scanDeviceVideos() {
        viewModelScope.launch {
            val granted = libraryRepo.hasAnyVideoPermission()
            _libraryState.value = _libraryState.value.copy(hasVideoPermission = granted)
            if (!granted) return@launch
            val foundVideos = libraryRepo.scanDeviceVideos()
            _libraryState.value = _libraryState.value.copy(videos = foundVideos)
        }
    }

    fun refreshAudioPermissionAndScan() {
        val granted = libraryRepo.hasReadAudioPermission()
        _libraryState.value = _libraryState.value.copy(hasAudioPermission = granted)
        if (granted) {
            scanDeviceLibrary()
        }
    }

    fun scanDeviceLibrary() {
        viewModelScope.launch {
            val granted = libraryRepo.hasReadAudioPermission()
            _libraryState.value = _libraryState.value.copy(hasAudioPermission = granted, isScanning = true)
            if (!granted) {
                _libraryState.value = _libraryState.value.copy(isScanning = false)
                return@launch
            }
            val found = libraryRepo.scanDeviceLibrary()
            val cur = _libraryState.value
            _libraryState.value = cur.copy(
                tracks = found,
                filteredTracks = LocalAudioLibraryFilter.filterTracks(found, cur.searchQuery, cur.selectedCategory),
                isScanning = false,
                hasScannedOnce = true,
            )
        }
    }

    fun selectAudioCategory(category: AudioLibraryCategory) {
        val current = _libraryState.value
        _libraryState.value = current.copy(
            selectedCategory = category,
            filteredTracks = LocalAudioLibraryFilter.filterTracks(current.tracks, current.searchQuery, category),
        )
    }

    fun selectLibraryTab(tab: MusicLibraryTab) {
        _libraryState.value = _libraryState.value.copy(selectedTab = tab)
    }

    fun bindMusicAudioSessionListener(onBound: (Int) -> Unit) {
        musicPlayer.onAudioSessionIdBound = onBound
        val existing = musicPlayer.state.value.activeAudioSessionId
        if (existing > 0) onBound(existing)
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) = musicPlayer.moveQueueItem(fromIndex, toIndex)

    fun setPlaybackSpeed(speed: Float) = musicPlayer.setPlaybackSpeed(speed)

    fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        if (minutes <= 0) {
            musicPlayer.updateSleepTimerRemaining(0)
            return
        }
        val totalSec = minutes * 60
        musicPlayer.updateSleepTimerRemaining(totalSec)
        sleepTimerJob = viewModelScope.launch {
            for (rem in totalSec downTo 1) {
                musicPlayer.updateSleepTimerRemaining(rem)
                delay(1000L)
            }
            musicPlayer.updateSleepTimerRemaining(0)
            musicPlayer.pause()
        }
    }

    fun updateSearchQuery(query: String) {
        val current = _libraryState.value
        _libraryState.value = current.copy(
            searchQuery = query,
            filteredTracks = LocalAudioLibraryFilter.filterTracks(current.tracks, query, current.selectedCategory),
        )
    }

    fun playLibraryTrack(track: LocalAudioTrack) {
        sessionCoordinator.acquireSession(HorusAudioStreamType.HORUS_MUSIC)
        val visible = _libraryState.value.filteredTracks.ifEmpty { _libraryState.value.tracks }
        val items = visible.map { it.toMusicTrackItem() }
        val idx = visible.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        musicPlayer.setPlaylistAndPlay(items, idx)
    }

    fun importMusicUris(uris: List<Uri>) = musicPlayer.addTracksFromUris(uris)
    fun playTrack(index: Int) {
        sessionCoordinator.acquireSession(HorusAudioStreamType.HORUS_MUSIC)
        musicPlayer.playIndex(index)
    }
    fun togglePlayPause() = musicPlayer.togglePlayPause()
    fun seekTo(ms: Long) = musicPlayer.seekTo(ms)
    fun nextTrack() = musicPlayer.nextTrack()
    fun previousTrack() = musicPlayer.previousTrack()
    fun toggleRepeat() = musicPlayer.toggleRepeat()
    fun toggleShuffle() = musicPlayer.toggleShuffle()

    fun selectSoundProfile(profile: SoundProfile) {
        musicPlayer.selectProfile(profile)
        viewModelScope.launch { prefs.setSoundProfile(profile.name) }
    }

    fun toggleAbOriginal(useOriginal: Boolean) = musicPlayer.toggleAbOriginal(useOriginal)

    fun updateCustomBand(index: Int, gainDb: Float) {
        musicPlayer.updateCustomBand(index, gainDb)
        val snapshot = musicPlayer.state.value.customBandsDb.copyOf()
        viewModelScope.launch {
            prefs.setSoundProfile(SoundProfile.CUSTOM.name)
            prefs.setCustomEqBands(snapshot)
        }
    }

    fun resetEqToFlat() {
        musicPlayer.resetEqToFlat()
        val snapshot = musicPlayer.state.value.customBandsDb.copyOf()
        viewModelScope.launch {
            prefs.setSoundProfile(SoundProfile.CUSTOM.name)
            prefs.setCustomEqBands(snapshot)
        }
    }

    fun undoEqChange() {
        musicPlayer.undoEqChange()
        val s = musicPlayer.state.value
        viewModelScope.launch {
            prefs.setSoundProfile(s.activeProfile.name)
            prefs.setCustomEqBands(s.customBandsDb.copyOf())
        }
    }

    fun restoreLastSavedPreset() {
        viewModelScope.launch {
            val savedProfile = prefs.soundProfileName.first()?.let { name ->
                runCatching { SoundProfile.valueOf(name) }.getOrNull()
            } ?: SoundProfile.BALANCED
            val savedBands = prefs.customEqBands.first() ?: HorusDspPreset.OPEN_FIT_BALANCED.bandsDb
            musicPlayer.restorePreferences(savedProfile, savedBands)
        }
    }

    fun selectLocatorChannel(channel: LocatorChannel) = locator.selectChannel(channel)
    fun selectLocatorMode(mode: LocatorMode) = locator.selectMode(mode)
    fun refreshLocatorRoute() = locator.refreshRoute()
    fun startLocator(userConsented: Boolean) = locator.start(userConsented)
    fun stopLocator() = locator.stop()

    override fun onCleared() {
        musicPlayer.stop()
        locator.release()
        super.onCleared()
    }
}
