package com.horus.audiocompanion.audio

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackLifecycleCoordinatorTest {

    private class FakeTransport : PlaybackTransport {
        var playing = false
        var paused = false
        var ducked = false
        var resourcesReleased = true
        var pauseCalls = 0
        var resumeCalls = 0
        var stopAndReleaseCalls = 0
        var playCurrentOrFirstCalls = 0
        var nextCalls = 0
        var prevCalls = 0
        var lastSeekMs = -1L

        fun simulateStartPlaying() {
            playing = true
            paused = false
            resourcesReleased = false
        }

        override fun isPlaying(): Boolean = playing
        override fun isPaused(): Boolean = paused

        override fun playCurrentOrFirst() {
            playCurrentOrFirstCalls++
            simulateStartPlaying()
        }

        override fun pause(byUser: Boolean) {
            pauseCalls++
            paused = true
        }

        override fun resume(byUser: Boolean) {
            resumeCalls++
            paused = false
        }

        override fun stopAndRelease() {
            stopAndReleaseCalls++
            playing = false
            paused = false
            ducked = false
            resourcesReleased = true
        }

        override fun setDucking(ducked: Boolean) {
            this.ducked = ducked
        }

        override fun next() {
            nextCalls++
        }

        override fun previous() {
            prevCalls++
        }

        override fun seekTo(positionMs: Long) {
            lastSeekMs = positionMs
        }
    }

    private class FakeNoisyRegistrar : BecomingNoisyRegistrar {
        var registered = false
        var registerCount = 0
        var unregisterCount = 0
        private var callback: (() -> Unit)? = null

        override fun register(onBecomingNoisy: () -> Unit) {
            registered = true
            registerCount++
            callback = onBecomingNoisy
        }

        override fun unregister() {
            registered = false
            unregisterCount++
            callback = null
        }

        fun simulateBluetoothDisconnectBecomingNoisy() {
            callback?.invoke()
        }
    }

    @Test
    fun audioFocusLossTransient_pausesPlayback_andAudioFocusGain_resumesPlayback() {
        val transport = FakeTransport()
        val noisy = FakeNoisyRegistrar()
        val coordinator = PlaybackLifecycleCoordinator(transport, noisy)

        transport.simulateStartPlaying()
        coordinator.onPlaybackStarted()
        assertTrue(noisy.registered)
        assertEquals(PlaybackLifecycleState.PLAYING, coordinator.snapshot.value.state)

        // Requirement 2: AUDIOFOCUS_LOSS_TRANSIENT -> playback pauses (without releasing resources)
        coordinator.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(transport.playing)
        assertTrue(transport.paused)
        assertFalse(transport.resourcesReleased)
        assertEquals(1, transport.pauseCalls)
        assertEquals(0, transport.stopAndReleaseCalls)
        assertEquals(PlaybackLifecycleState.PAUSED_TRANSIENT_FOCUS, coordinator.snapshot.value.state)

        // Requirement 1: AUDIOFOCUS_GAIN -> playback resumes
        coordinator.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(transport.playing)
        assertFalse(transport.paused)
        assertEquals(1, transport.resumeCalls)
        assertEquals(PlaybackLifecycleState.PLAYING, coordinator.snapshot.value.state)
    }

    @Test
    fun audioFocusLoss_stopsPlaybackAndReleasesResources() {
        val transport = FakeTransport()
        val noisy = FakeNoisyRegistrar()
        val coordinator = PlaybackLifecycleCoordinator(transport, noisy)

        transport.simulateStartPlaying()
        coordinator.onPlaybackStarted()
        assertTrue(noisy.registered)
        assertFalse(transport.resourcesReleased)

        // Requirement 3: AUDIOFOCUS_LOSS -> playback stops, releases resources, unregisters noisy receiver
        coordinator.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(transport.playing)
        assertFalse(transport.paused)
        assertTrue(transport.resourcesReleased)
        assertEquals(1, transport.stopAndReleaseCalls)
        assertFalse(noisy.registered)
        assertEquals(1, noisy.unregisterCount)
        assertEquals(PlaybackLifecycleState.STOPPED_FOCUS_LOSS, coordinator.snapshot.value.state)
        assertTrue(coordinator.snapshot.value.resourcesReleased)
    }

    @Test
    fun actionAudioBecomingNoisy_pausesOnBtDisconnectAndDoesNotAutoResumeOnFocusGain() {
        val transport = FakeTransport()
        val noisy = FakeNoisyRegistrar()
        val coordinator = PlaybackLifecycleCoordinator(transport, noisy)

        transport.simulateStartPlaying()
        coordinator.onPlaybackStarted()
        assertTrue(noisy.registered)

        // Requirement 4: ACTION_AUDIO_BECOMING_NOISY (Bluetooth disconnect simulation) -> pauses playback
        noisy.simulateBluetoothDisconnectBecomingNoisy()
        assertTrue(transport.playing)
        assertTrue(transport.paused)
        assertEquals(1, transport.pauseCalls)
        assertEquals(PlaybackLifecycleState.PAUSED_BECOMING_NOISY, coordinator.snapshot.value.state)

        // Safety invariant: subsequent AUDIOFOCUS_GAIN MUST NOT auto-resume over phone speaker
        coordinator.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(transport.paused)
        assertEquals(0, transport.resumeCalls)

        // Explicit user resume via MediaSession resumes playback
        coordinator.onMediaSessionPlay()
        assertFalse(transport.paused)
        assertEquals(1, transport.resumeCalls)
        assertEquals(PlaybackLifecycleState.PLAYING, coordinator.snapshot.value.state)
    }

    @Test
    fun duckingUserPauseAndMediaSessionControls_behaveDeterministically() {
        val transport = FakeTransport()
        val noisy = FakeNoisyRegistrar()
        val coordinator = PlaybackLifecycleCoordinator(transport, noisy)

        // MediaSession Play when idle triggers playCurrentOrFirst
        coordinator.onMediaSessionPlay()
        assertEquals(1, transport.playCurrentOrFirstCalls)
        coordinator.onPlaybackStarted()

        // Transient ducking -> ducks, then AUDIOFOCUS_GAIN -> unducks
        coordinator.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertTrue(transport.ducked)
        assertTrue(coordinator.snapshot.value.isDucked)
        coordinator.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(transport.ducked)
        assertFalse(coordinator.snapshot.value.isDucked)

        // User pause must NOT be overridden by AUDIOFOCUS_GAIN
        coordinator.onMediaSessionPause()
        assertTrue(transport.paused)
        assertEquals(PlaybackLifecycleState.PAUSED_BY_USER, coordinator.snapshot.value.state)
        coordinator.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        coordinator.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(transport.paused)
        assertEquals(0, transport.resumeCalls)

        // Transport controls
        coordinator.onMediaSessionNext()
        coordinator.onMediaSessionPrevious()
        coordinator.onMediaSessionSeekTo(42_000L)
        assertEquals(1, transport.nextCalls)
        assertEquals(1, transport.prevCalls)
        assertEquals(42_000L, transport.lastSeekMs)

        // Stop releases resources and unregisters becoming-noisy receiver
        coordinator.onMediaSessionStop()
        assertTrue(transport.resourcesReleased)
        assertFalse(noisy.registered)
        assertEquals(PlaybackLifecycleState.IDLE, coordinator.snapshot.value.state)
    }
}
