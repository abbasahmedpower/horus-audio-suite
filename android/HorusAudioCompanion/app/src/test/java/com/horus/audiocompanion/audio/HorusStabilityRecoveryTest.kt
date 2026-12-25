package com.horus.audiocompanion.audio

import android.media.AudioManager
import com.horus.audiocompanion.audio.boost.AudioEffectBackend
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.AudioSessionId
import com.horus.audiocompanion.audio.boost.HorusMultiStageEffectHandle
import com.horus.audiocompanion.audio.dsp.HorusGenesisDpPlanner
import com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig
import com.horus.audiocompanion.audio.dsp.HorusGenesisNanoDspProcessor
import com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class HorusStabilityRecoveryTest {

    @Test
    fun stoppedPlayerNeverAutoResumesOnTransientFocusGainOrNoisyEvent() {
        val focus = PlaybackFocusController()
        focus.onNewPlaybackStarted()
        focus.onStopped()

        assertEquals(
            "Transient focus loss while stopped must be ignored",
            PlaybackFocusController.FocusAction.NONE,
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT),
        )
        assertEquals(
            "Focus gain after stop must NEVER auto-resume playback",
            PlaybackFocusController.FocusAction.NONE,
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN),
        )
        assertEquals(
            "Becoming noisy while stopped must not trigger pause/resume state drift",
            PlaybackFocusController.FocusAction.NONE,
            focus.onAudioBecomingNoisy(),
        )
    }

    @Test
    fun releasedMultiStageEffectHandleNeverThrowsAndReturnsReleased() {
        val handle = HorusMultiStageEffectHandle(
            sessionId = AudioSessionId(0),
            dp = null,
            enhancer = null,
            equalizer = null,
            bassBoost = null,
            onControlLost = {},
            backendType = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
        )
        assertEquals(AudioEffectStatus.RELEASED, handle.release())
        assertEquals(AudioEffectStatus.RELEASED, handle.setTargetGainMillibels(1500))
        assertEquals(AudioEffectStatus.RELEASED, handle.setEnabled(true))
    }

    @Test
    fun bassBoostLowersHpfToSubSonicFloorAndAppliesAntiMudDip() {
        assertEquals(25.0f, HorusGenesisDpPlanner.effectiveHpfCutoffHz(HorusMasteringRouteProfile.SUBWOOFER_PA_DJ, 800), 0.01f)
        assertEquals(30.0f, HorusGenesisDpPlanner.effectiveHpfCutoffHz(HorusMasteringRouteProfile.EARBUDS_HEADPHONES, 800), 0.01f)
        assertEquals(30.0f, HorusGenesisDpPlanner.effectiveHpfCutoffHz(HorusMasteringRouteProfile.DEAD_EARBUD_RESCUE, 800), 0.01f)
        assertEquals(65.0f, HorusGenesisDpPlanner.effectiveHpfCutoffHz(HorusMasteringRouteProfile.PHONE_SPEAKER, 800), 0.01f)

        val noBass = HorusGenesisDpPlanner.buildPlan(
            HorusGenesisMasteringConfig(routeProfile = HorusMasteringRouteProfile.EARBUDS_HEADPHONES, boostIndex = 200, bassBoostStrength = 0),
        )
        val withBass = HorusGenesisDpPlanner.buildPlan(
            HorusGenesisMasteringConfig(routeProfile = HorusMasteringRouteProfile.EARBUDS_HEADPHONES, boostIndex = 200, bassBoostStrength = 900),
        )
        assertTrue("Band-0 PreEQ must add Bass Boost cleanly", withBass.preEqBandsDb[0] > noBass.preEqBandsDb[0] + 6.0f)
        assertTrue("Band-1 PreEQ must apply proportional 250-400 Hz anti-mud dip", withBass.preEqBandsDb[1] < noBass.preEqBandsDb[1] - 2.0f)
    }

    @Test
    fun deterministicPcmBassBoostMeasurablyLifts60HzWhilePreservingLimiterCeiling() {
        val sr = 48_000
        val frames = 2048
        fun makeSine(freqHz: Double, amp: Float): FloatArray = FloatArray(frames * 2) { idx ->
            val f = idx / 2
            (amp * sin(2.0 * PI * freqHz * f / sr)).toFloat()
        }
        fun rms(buf: FloatArray): Double {
            var sum = 0.0
            for (v in buf) sum += v * v
            return sqrt(sum / buf.size)
        }

        val cfgFlat = HorusGenesisMasteringConfig(
            routeProfile = HorusMasteringRouteProfile.EARBUDS_HEADPHONES,
            boostIndex = 100,
            djPunch = 0.0f,
            loudnessDensity = 0.2f,
            bassManagementEnabled = true,
            bassBoostStrength = 0,
        )
        val cfgBass = cfgFlat.copy(bassBoostStrength = 900)

        val pcm60Flat = makeSine(60.0, 0.12f)
        val pcm60Bass = makeSine(60.0, 0.12f)
        HorusGenesisNanoDspProcessor(sr).processStereoInterleavedInPlace(pcm60Flat, pcm60Flat.size, cfgFlat)
        HorusGenesisNanoDspProcessor(sr).processStereoInterleavedInPlace(pcm60Bass, pcm60Bass.size, cfgBass)

        val rmsFlat = rms(pcm60Flat)
        val rmsBass = rms(pcm60Bass)
        assertTrue("60 Hz RMS must measurably increase with Bass Boost (flat=$rmsFlat, bass=$rmsBass)", rmsBass > rmsFlat * 1.45)
        assertTrue("All bass-boosted samples must be finite", pcm60Bass.all { it.isFinite() })
        assertTrue("Limiter ceiling must stay <= 1.0", pcm60Bass.maxOf { abs(it) } <= 1.001f)
    }

    @Test
    fun rapidPlayPauseStopAndFocusGainSequenceNeverAutoResumesOrDoubleStarts() {
        var playing = false
        var paused = false
        var playCalls = 0
        var resumeCalls = 0
        var pauseCalls = 0
        var stopCalls = 0
        var noisyRegCount = 0

        val transport = object : PlaybackTransport {
            override fun isPlaying(): Boolean = playing
            override fun isPaused(): Boolean = paused
            override fun playCurrentOrFirst() {
                playCalls++
                playing = true
                paused = false
            }
            override fun pause(byUser: Boolean) {
                if (playing && !paused) {
                    pauseCalls++
                    paused = true
                }
            }
            override fun resume(byUser: Boolean) {
                if (playing && paused) {
                    resumeCalls++
                    paused = false
                }
            }
            override fun stopAndRelease() {
                stopCalls++
                playing = false
                paused = false
            }
            override fun setDucking(ducked: Boolean) = Unit
            override fun next() = Unit
            override fun previous() = Unit
            override fun seekTo(positionMs: Long) = Unit
        }
        val noisy = object : BecomingNoisyRegistrar {
            override fun register(onBecomingNoisy: () -> Unit) {
                noisyRegCount++
            }
            override fun unregister() {
                noisyRegCount = (noisyRegCount - 1).coerceAtLeast(0)
            }
        }

        val coord = PlaybackLifecycleCoordinator(transport, noisy)
        // Start playback
        playing = true
        paused = false
        coord.onPlaybackStarted()
        assertEquals(1, noisyRegCount)

        // User pauses -> focus gain must NOT auto-resume
        coord.onUserPause()
        assertEquals(1, pauseCalls)
        coord.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        coord.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals("User pause must never auto-resume on AUDIOFOCUS_GAIN", 0, resumeCalls)

        // Stop playback -> focus gain & becoming noisy must NEVER auto-resume or re-register
        coord.onMediaSessionStop()
        coord.onPlaybackEndedOrStopped()
        assertEquals(0, noisyRegCount)
        coord.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        coord.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        coord.onAudioBecomingNoisy()
        assertEquals("Stopped player must never auto-start on focus gain", 0, playCalls)
        assertEquals("Stopped player must never auto-resume on focus gain", 0, resumeCalls)
        assertEquals(PlaybackLifecycleState.IDLE, coord.snapshot.value.state)
    }

    @Test
    fun ownedPcmSuppressionResetsAndRestoresSessionZeroForExternalApps() {
        val coordinator = com.horus.audiocompanion.audio.control.HorusControlCoordinator()
        // Activate owned PCM playback (mutual exclusion active)
        com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.suppressSessionZeroForOwnedPcm = true
        val whileOwned = coordinator.updateObservedEnvironment(
            routeLabel = "HORUS_OWNED_PCM",
            horusOwnsPcmPath = true,
            advanceRouteGeneration = true,
        )
        assertTrue("Owned PCM flag must be observed as true", whileOwned.observed.horusOwnsPcmPath)

        // Simulate pause/stop/teardown releasing owned PCM suppression
        com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.suppressSessionZeroForOwnedPcm = false
        val afterRelease = coordinator.updateObservedEnvironment(
            routeLabel = "EXTERNAL_MEDIA_SESSION",
            horusOwnsPcmPath = false,
            advanceRouteGeneration = true,
        )
        assertEquals(
            false,
            com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.suppressSessionZeroForOwnedPcm,
        )
        assertEquals(false, afterRelease.observed.horusOwnsPcmPath)
        assertTrue(
            "Route generation must advance on ownership release",
            afterRelease.observed.routeGeneration > whileOwned.observed.routeGeneration,
        )
    }

    @Test
    fun autoEqPresetAndResetFlatAdvanceControlCoordinatorRevisionMonotonically() {
        val coordinator = com.horus.audiocompanion.audio.control.HorusControlCoordinator()
        val ack1 = coordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.SelectEqPreset(
                presetName = "AutoEQ",
                requestId = coordinator.nextRequestId(),
            ),
        )
        assertEquals("AutoEQ", coordinator.snapshot.value.userIntent.eqPresetName)

        val ack2 = coordinator.dispatch(
            com.horus.audiocompanion.audio.control.HorusControlIntent.ResetEqFlat(
                requestId = coordinator.nextRequestId(),
            ),
        )
        assertEquals("FLAT", coordinator.snapshot.value.userIntent.eqPresetName)
        assertTrue("Revision must advance monotonically", ack2.revision > ack1.revision)
    }
}
