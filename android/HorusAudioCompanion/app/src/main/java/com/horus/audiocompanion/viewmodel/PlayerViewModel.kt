package com.horus.audiocompanion.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import com.horus.audiocompanion.audio.AcousticLocatorEngine
import com.horus.audiocompanion.audio.AcousticLocatorUiState
import com.horus.audiocompanion.audio.HorusMusicPlayer
import com.horus.audiocompanion.audio.LocatorChannel
import com.horus.audiocompanion.audio.MusicPlayerUiState
import com.horus.audiocompanion.audio.SoundProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val musicPlayer: HorusMusicPlayer,
    private val locator: AcousticLocatorEngine,
) : ViewModel() {
    val playerState: StateFlow<MusicPlayerUiState> = musicPlayer.state
    val locatorState: StateFlow<AcousticLocatorUiState> = locator.state

    fun importMusicUris(uris: List<Uri>) = musicPlayer.addTracksFromUris(uris)
    fun playTrack(index: Int) = musicPlayer.playIndex(index)
    fun togglePlayPause() = musicPlayer.togglePlayPause()
    fun seekTo(ms: Long) = musicPlayer.seekTo(ms)
    fun nextTrack() = musicPlayer.nextTrack()
    fun previousTrack() = musicPlayer.previousTrack()
    fun toggleRepeat() = musicPlayer.toggleRepeat()
    fun toggleShuffle() = musicPlayer.toggleShuffle()

    fun selectSoundProfile(profile: SoundProfile) = musicPlayer.selectProfile(profile)
    fun toggleAbOriginal(useOriginal: Boolean) = musicPlayer.toggleAbOriginal(useOriginal)
    fun updateCustomBand(index: Int, gainDb: Float) = musicPlayer.updateCustomBand(index, gainDb)

    fun selectLocatorChannel(channel: LocatorChannel) = locator.selectChannel(channel)
    fun refreshLocatorRoute() = locator.refreshRoute()
    fun startLocator(userConsented: Boolean) = locator.start(userConsented)
    fun stopLocator() = locator.stop()

    override fun onCleared() {
        musicPlayer.stop()
        locator.stop("Stopped on ViewModel clear")
        super.onCleared()
    }
}
