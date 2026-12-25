package com.horus.audiocompanion.audio

import android.media.AudioManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure deterministic audio-focus & becoming-noisy state machine:
 * - AUDIOFOCUS_LOSS_TRANSIENT -> pauses playback (keeps resources ready to resume)
 * - AUDIOFOCUS_GAIN -> resumes if paused by transient focus loss (never if user paused or BT disconnected)
 * - AUDIOFOCUS_LOSS -> stops playback and releases resources
 * - AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> ducks output trim; AUDIOFOCUS_GAIN restores full gain
 * - ACTION_AUDIO_BECOMING_NOISY -> immediately pauses playback (e.g., Bluetooth headset disconnect)
 */
class PlaybackFocusController {
    var isStopped: Boolean = true
        private set
    var manuallyPaused: Boolean = false
        private set
    var pausedByFocusLoss: Boolean = false
        private set
    var pausedByBecomingNoisy: Boolean = false
        private set
    var ducked: Boolean = false
        private set

    fun onUserPause() {
        manuallyPaused = true
        pausedByFocusLoss = false
        pausedByBecomingNoisy = false
    }

    fun onUserResume() {
        isStopped = false
        manuallyPaused = false
        pausedByFocusLoss = false
        pausedByBecomingNoisy = false
    }

    fun onNewPlaybackStarted() {
        isStopped = false
        manuallyPaused = false
        pausedByFocusLoss = false
        pausedByBecomingNoisy = false
        ducked = false
    }

    fun onStopped() {
        isStopped = true
        manuallyPaused = false
        pausedByFocusLoss = false
        pausedByBecomingNoisy = false
        ducked = false
    }

    fun onAudioBecomingNoisy(): FocusAction {
        if (isStopped) return FocusAction.NONE
        pausedByFocusLoss = false
        pausedByBecomingNoisy = true
        return FocusAction.PAUSE
    }

    fun onAudioFocusChange(change: Int): FocusAction = when (change) {
        AudioManager.AUDIOFOCUS_LOSS -> {
            isStopped = true
            pausedByFocusLoss = false
            pausedByBecomingNoisy = false
            ducked = false
            FocusAction.STOP
        }
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
            if (!isStopped && !manuallyPaused && !pausedByBecomingNoisy) {
                pausedByFocusLoss = true
                FocusAction.PAUSE
            } else {
                FocusAction.NONE
            }
        }
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
            if (isStopped) FocusAction.NONE else {
                ducked = true
                FocusAction.DUCK
            }
        }
        AudioManager.AUDIOFOCUS_GAIN -> {
            val wasDucked = ducked
            ducked = false
            if (isStopped) {
                pausedByFocusLoss = false
                FocusAction.NONE
            } else if (!manuallyPaused && !pausedByBecomingNoisy && pausedByFocusLoss) {
                pausedByFocusLoss = false
                FocusAction.RESUME
            } else if (wasDucked) {
                FocusAction.UNDUCK
            } else {
                FocusAction.NONE
            }
        }
        else -> FocusAction.NONE
    }

    enum class FocusAction { NONE, PAUSE, RESUME, STOP, DUCK, UNDUCK }
}

interface PlaybackTransport {
    fun isPlaying(): Boolean
    fun isPaused(): Boolean
    fun playCurrentOrFirst()
    fun pause(byUser: Boolean)
    fun resume(byUser: Boolean)
    fun stopAndRelease()
    fun setDucking(ducked: Boolean)
    fun next()
    fun previous()
    fun seekTo(positionMs: Long)
}

interface BecomingNoisyRegistrar {
    fun register(onBecomingNoisy: () -> Unit)
    fun unregister()
}

enum class PlaybackLifecycleState {
    IDLE,
    PLAYING,
    PAUSED_BY_USER,
    PAUSED_TRANSIENT_FOCUS,
    PAUSED_BECOMING_NOISY,
    STOPPED_FOCUS_LOSS,
}

data class PlaybackLifecycleSnapshot(
    val state: PlaybackLifecycleState = PlaybackLifecycleState.IDLE,
    val isDucked: Boolean = false,
    val becomingNoisyRegistered: Boolean = false,
    val resourcesReleased: Boolean = true,
)

/**
 * Coordinates AudioFocus, ACTION_AUDIO_BECOMING_NOISY (Bluetooth/headphone disconnect),
 * and MediaSession transport callbacks deterministically without Android framework coupling.
 */
class PlaybackLifecycleCoordinator(
    private val transport: PlaybackTransport,
    private val noisyRegistrar: BecomingNoisyRegistrar? = null,
    private val focusController: PlaybackFocusController = PlaybackFocusController(),
) {
    private val _snapshot = MutableStateFlow(PlaybackLifecycleSnapshot())
    val snapshot: StateFlow<PlaybackLifecycleSnapshot> = _snapshot.asStateFlow()

    @Volatile private var noisyRegistered = false

    fun onPlaybackStarted() {
        focusController.onNewPlaybackStarted()
        ensureNoisyRegistered()
        _snapshot.value = PlaybackLifecycleSnapshot(
            state = PlaybackLifecycleState.PLAYING,
            isDucked = false,
            becomingNoisyRegistered = noisyRegistered,
            resourcesReleased = false,
        )
    }

    fun onPlaybackEndedOrStopped() {
        focusController.onStopped()
        ensureNoisyUnregistered()
        _snapshot.value = PlaybackLifecycleSnapshot(
            state = PlaybackLifecycleState.IDLE,
            isDucked = false,
            becomingNoisyRegistered = false,
            resourcesReleased = true,
        )
    }

    fun onUserPause() {
        if (!transport.isPlaying()) return
        focusController.onUserPause()
        transport.pause(byUser = true)
        _snapshot.value = _snapshot.value.copy(state = PlaybackLifecycleState.PAUSED_BY_USER)
    }

    fun onUserResume() {
        if (!transport.isPlaying()) return
        focusController.onUserResume()
        ensureNoisyRegistered()
        transport.resume(byUser = true)
        _snapshot.value = _snapshot.value.copy(
            state = PlaybackLifecycleState.PLAYING,
            becomingNoisyRegistered = noisyRegistered,
            resourcesReleased = false,
        )
    }

    fun onAudioFocusChange(change: Int) {
        when (focusController.onAudioFocusChange(change)) {
            PlaybackFocusController.FocusAction.PAUSE -> {
                if (transport.isPlaying() && !transport.isPaused()) {
                    transport.pause(byUser = false)
                    _snapshot.value = _snapshot.value.copy(state = PlaybackLifecycleState.PAUSED_TRANSIENT_FOCUS)
                }
            }
            PlaybackFocusController.FocusAction.RESUME -> {
                transport.setDucking(false)
                if (transport.isPlaying() && transport.isPaused()) {
                    transport.resume(byUser = false)
                    _snapshot.value = _snapshot.value.copy(
                        state = PlaybackLifecycleState.PLAYING,
                        isDucked = false,
                    )
                }
            }
            PlaybackFocusController.FocusAction.STOP -> {
                transport.setDucking(false)
                ensureNoisyUnregistered()
                transport.stopAndRelease()
                _snapshot.value = PlaybackLifecycleSnapshot(
                    state = PlaybackLifecycleState.STOPPED_FOCUS_LOSS,
                    isDucked = false,
                    becomingNoisyRegistered = false,
                    resourcesReleased = true,
                )
            }
            PlaybackFocusController.FocusAction.DUCK -> {
                transport.setDucking(true)
                _snapshot.value = _snapshot.value.copy(isDucked = true)
            }
            PlaybackFocusController.FocusAction.UNDUCK -> {
                transport.setDucking(false)
                _snapshot.value = _snapshot.value.copy(isDucked = false)
            }
            PlaybackFocusController.FocusAction.NONE -> Unit
        }
    }

    fun onAudioBecomingNoisy() {
        if (!transport.isPlaying() || transport.isPaused()) return
        focusController.onAudioBecomingNoisy()
        transport.pause(byUser = false)
        _snapshot.value = _snapshot.value.copy(state = PlaybackLifecycleState.PAUSED_BECOMING_NOISY)
    }

    // MediaSession / hardware headset control callbacks
    fun onMediaSessionPlay() {
        if (transport.isPlaying() && transport.isPaused()) {
            onUserResume()
        } else if (!transport.isPlaying()) {
            transport.playCurrentOrFirst()
        }
    }

    fun onMediaSessionPause() = onUserPause()

    fun onMediaSessionStop() {
        focusController.onStopped()
        ensureNoisyUnregistered()
        transport.stopAndRelease()
        _snapshot.value = PlaybackLifecycleSnapshot(
            state = PlaybackLifecycleState.IDLE,
            isDucked = false,
            becomingNoisyRegistered = false,
            resourcesReleased = true,
        )
    }

    fun onMediaSessionNext() = transport.next()

    fun onMediaSessionPrevious() = transport.previous()

    fun onMediaSessionSeekTo(positionMs: Long) = transport.seekTo(positionMs)

    private fun ensureNoisyRegistered() {
        val reg = noisyRegistrar ?: return
        if (!noisyRegistered) {
            reg.register { onAudioBecomingNoisy() }
            noisyRegistered = true
        }
    }

    private fun ensureNoisyUnregistered() {
        val reg = noisyRegistrar ?: return
        if (noisyRegistered) {
            runCatching { reg.unregister() }
            noisyRegistered = false
        }
    }
}
