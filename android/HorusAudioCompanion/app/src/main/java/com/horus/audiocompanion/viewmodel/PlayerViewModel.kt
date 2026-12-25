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
import com.horus.audiocompanion.audio.HorusSessionBrain
import com.horus.audiocompanion.audio.LocatorChannel
import com.horus.audiocompanion.audio.LocatorMode
import com.horus.audiocompanion.audio.MusicPlayerUiState
import com.horus.audiocompanion.audio.SoundProfile
import com.horus.audiocompanion.data.AudioLibraryCategory
import com.horus.audiocompanion.data.HorusPreferencesRepository
import com.horus.audiocompanion.data.LibrarySortOrder
import com.horus.audiocompanion.data.LocalAudioLibraryRepository
import com.horus.audiocompanion.data.LocalAudioTrack
import com.horus.audiocompanion.data.MusicLibraryTab
import com.horus.audiocompanion.data.VideoLibraryTab
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val musicPlayer: HorusMusicPlayer,
    private val locator: AcousticLocatorEngine,
    private val prefs: HorusPreferencesRepository,
    private val libraryRepo: LocalAudioLibraryRepository,
    private val sessionCoordinator: AudioSessionCoordinator,
    private val sessionBrain: HorusSessionBrain,
    val media3AudioProcessor: HorusMedia3AudioProcessor,
) : ViewModel() {
    val playerState: StateFlow<MusicPlayerUiState> = musicPlayer.state
    val locatorState: StateFlow<AcousticLocatorUiState> = locator.state
    private var sleepTimerJob: Job? = null

    private val librarySync = LibrarySyncUseCase(
        dataSource = libraryRepo,
        scope = viewModelScope,
        preferencesStore = prefs,
    )
    val libraryState: StateFlow<LibraryUiState> = librarySync.state

    init {
        sessionCoordinator.registerStopHandler(HorusAudioStreamType.HORUS_MUSIC) { musicPlayer.stop() }
        sessionCoordinator.registerStopHandler(HorusAudioStreamType.FIND_MY_BUDS) { locator.requestStop("Yielded to new HORUS session") }
        // Gate 1 (AUD-02): Wire Genesis Nano DSP + Smart Bass Limiter + Haptic Bass Sync into owned PCM playback
        musicPlayer.genesisConfigProvider = { sessionBrain.state.value.genesisMasteringConfig }
        musicPlayer.onPcmBufferForHaptics = { pcm, len ->
            sessionBrain.hapticBassEngine.analyzeBuffer(pcm, len, System.currentTimeMillis())
        }
        // Gate 2: Direct owned-PCM lifecycle callback guarantees Session-0 DynamicsProcessing
        // is immediately restored on pause, stop, track completion, error, or AudioTrack teardown.
        musicPlayer.onOwnedPlaybackActiveChanged = { active ->
            sessionBrain.setHorusOwnPlaybackActive(active)
            if (!active) {
                sessionBrain.hapticBassEngine.stopAndCancel()
            }
        }
        viewModelScope.launch {
            val savedProfile = prefs.soundProfileName.first()?.let { name ->
                runCatching { SoundProfile.valueOf(name) }.getOrNull()
            } ?: SoundProfile.BALANCED
            val savedBands = prefs.customEqBands.first() ?: HorusDspPreset.OPEN_FIT_BALANCED.bandsDb
            val savedBass = prefs.bassStrength.first()
            musicPlayer.restorePreferences(savedProfile, savedBands)
            musicPlayer.setStudioToneControls(bassStrength = savedBass)
            syncMusicStudioToSessionBrain()
        }
    }

    fun onVideoPlaybackStarted() {
        sessionCoordinator.acquireSession(HorusAudioStreamType.HORUS_VIDEO)
    }

    fun onVideoPlaybackClosed() {
        sessionCoordinator.releaseSession(HorusAudioStreamType.HORUS_VIDEO, 0L)
    }

    fun onAppResumed() = librarySync.onAppResumed()

    fun scanDeviceVideos() = librarySync.scanDeviceVideos()

    fun refreshVideoPermissionAndScan() = librarySync.refreshVideoPermissionAndScan()

    fun refreshAudioPermissionAndScan() = librarySync.refreshAudioPermissionAndScan()

    fun scanDeviceLibrary() = librarySync.scanDeviceLibrary()

    fun selectAudioCategory(category: AudioLibraryCategory) = librarySync.selectAudioCategory(category)

    fun selectLibraryTab(tab: MusicLibraryTab) = librarySync.selectLibraryTab(tab)

    fun selectVideoTab(tab: VideoLibraryTab) = librarySync.selectVideoTab(tab)

    fun selectAudioSortOrder(sortOrder: LibrarySortOrder) = librarySync.selectAudioSortOrder(sortOrder)

    fun selectVideoSortOrder(sortOrder: LibrarySortOrder) = librarySync.selectVideoSortOrder(sortOrder)

    fun clearSearchAndFilters() = librarySync.clearSearchAndFilters()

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

    fun updateSearchQuery(query: String) = librarySync.updateSearchQuery(query)

    fun playLibraryTrack(track: LocalAudioTrack) {
        sessionCoordinator.acquireSession(HorusAudioStreamType.HORUS_MUSIC)
        val cur = libraryState.value
        val visible = cur.filteredTracks.ifEmpty { cur.tracks }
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
        sessionBrain.controlCoordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.SelectEqPreset(
                presetName = profile.name,
                requestId = sessionBrain.controlCoordinator.nextRequestId(),
            ),
        )
        musicPlayer.selectProfile(profile)
        syncMusicStudioToSessionBrain()
        viewModelScope.launch { prefs.setSoundProfile(profile.name) }
    }

    fun toggleAbOriginal(useOriginal: Boolean) {
        musicPlayer.toggleAbOriginal(useOriginal)
        syncMusicStudioToSessionBrain()
    }

    fun updateCustomBand(index: Int, gainDb: Float) {
        sessionBrain.controlCoordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.SetEqBand(
                bandIndex = index,
                gainDb = gainDb,
                requestId = sessionBrain.controlCoordinator.nextRequestId(),
            ),
        )
        musicPlayer.updateCustomBand(index, gainDb)
        syncMusicStudioToSessionBrain()
        val snapshot = musicPlayer.state.value.customBandsDb.copyOf()
        viewModelScope.launch {
            prefs.setSoundProfile(SoundProfile.CUSTOM.name)
            prefs.setCustomEqBands(snapshot)
        }
    }

    fun resetEqToFlat() {
        sessionBrain.controlCoordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.ResetEqFlat(
                requestId = sessionBrain.controlCoordinator.nextRequestId(),
            ),
        )
        musicPlayer.resetEqToFlat()
        syncMusicStudioToSessionBrain()
        val snapshot = musicPlayer.state.value.customBandsDb.copyOf()
        viewModelScope.launch {
            prefs.setSoundProfile(SoundProfile.CUSTOM.name)
            prefs.setCustomEqBands(snapshot)
        }
    }

    fun undoEqChange() {
        musicPlayer.undoEqChange()
        syncMusicStudioToSessionBrain()
        val s = musicPlayer.state.value
        viewModelScope.launch {
            prefs.setSoundProfile(s.activeProfile.name)
            prefs.setCustomEqBands(s.customBandsDb.copyOf())
        }
    }

    fun setBassStrength(strength: Int) {
        val safeStrength = strength.coerceIn(0, 1000)
        sessionBrain.controlCoordinator.dispatch(
            if (safeStrength == 0) {
                com.horus.audiocompanion.audio.control.HorusControlIntent.ResetBass(
                    requestId = sessionBrain.controlCoordinator.nextRequestId(),
                )
            } else {
                com.horus.audiocompanion.audio.control.HorusControlIntent.SetBassBoost(
                    strength = safeStrength,
                    requestId = sessionBrain.controlCoordinator.nextRequestId(),
                )
            },
        )
        musicPlayer.setStudioToneControls(bassStrength = safeStrength)
        syncMusicStudioToSessionBrain()
        viewModelScope.launch { prefs.setBassStrength(safeStrength) }
    }

    fun setPreampDb(preampDb: Float) {
        sessionBrain.controlCoordinator.dispatch(
            if (kotlin.math.abs(preampDb) < 0.05f) {
                com.horus.audiocompanion.audio.control.HorusControlIntent.ResetPreamp(
                    requestId = sessionBrain.controlCoordinator.nextRequestId(),
                )
            } else {
                com.horus.audiocompanion.audio.control.HorusControlIntent.SetPreamp(
                    preampDb = preampDb,
                    requestId = sessionBrain.controlCoordinator.nextRequestId(),
                )
            },
        )
        musicPlayer.setStudioToneControls(preampDb = preampDb)
        syncMusicStudioToSessionBrain()
    }

    fun setNightModeEnabled(enabled: Boolean) {
        musicPlayer.setStudioToneControls(nightModeEnabled = enabled)
        syncMusicStudioToSessionBrain()
    }

    fun setSystemMuted(muted: Boolean) {
        musicPlayer.setStudioToneControls(systemMuted = muted)
        syncMusicStudioToSessionBrain()
    }

    private fun syncMusicStudioToSessionBrain() {
        val s = musicPlayer.state.value
        val eqBypass = s.abCompareOriginal || s.activeProfile.isBypass || s.fullChainDryBypass
        val activeBands = when (s.activeProfile) {
            SoundProfile.CUSTOM -> s.customBandsDb
            else -> s.activeProfile.preset?.bandsDb ?: HorusDspPreset.OPEN_FIT_BALANCED.bandsDb
        }
        sessionBrain.updateStudioDsp(
            bandsDb = activeBands,
            preampDb = s.preampDb,
            bassStrength = s.bassStrength,
            nightModeEnabled = s.nightModeEnabled,
            muted = s.systemMuted,
            eqBypass = eqBypass,
        )
    }

    fun restoreLastSavedPreset() {
        viewModelScope.launch {
            val savedProfile = prefs.soundProfileName.first()?.let { name ->
                runCatching { SoundProfile.valueOf(name) }.getOrNull()
            } ?: SoundProfile.BALANCED
            val savedBands = prefs.customEqBands.first() ?: HorusDspPreset.OPEN_FIT_BALANCED.bandsDb
            val savedBass = prefs.bassStrength.first()
            musicPlayer.restorePreferences(savedProfile, savedBands)
            musicPlayer.setStudioToneControls(bassStrength = savedBass)
            syncMusicStudioToSessionBrain()
        }
    }

    fun selectLocatorChannel(channel: LocatorChannel) = locator.selectChannel(channel)
    fun selectLocatorMode(mode: LocatorMode) = locator.selectMode(mode)
    fun refreshLocatorRoute() = locator.refreshRoute()
    fun startLocator(userConsented: Boolean) = locator.start(userConsented)
    fun stopLocator() = locator.stop()

    override fun onCleared() {
        sleepTimerJob?.cancel()
        librarySync.close()
        // Keep Singleton HorusMusicPlayer & Locator alive across screen/ViewModel clears.
        super.onCleared()
    }
}
