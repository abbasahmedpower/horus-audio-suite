package com.horus.audiocompanion

import android.media.AudioManager
import com.horus.audiocompanion.audio.AcousticLocatorGenerator
import com.horus.audiocompanion.audio.HorusDspMath
import com.horus.audiocompanion.audio.LocatorChannel
import com.horus.audiocompanion.audio.PlaybackFocusController
import com.horus.audiocompanion.audio.SoftwarePcmProcessor
import com.horus.audiocompanion.audio.SoundProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AcousticLocatorAndPlayerDspTest {

    @Test
    fun acousticLocatorEnforcesAmplitudeCeilingAndChannelIsolation() {
        val leftBuf = FloatArray(2048)
        AcousticLocatorGenerator.fillStereoChirpBlock(
            buffer = leftBuf,
            sampleRate = 48000,
            startFrameIndex = 0L,
            channel = LocatorChannel.LEFT,
            amplitude = 5.0f, // Request unsafe amplitude -> must clamp to HARD_CEILING_AMPLITUDE
        )
        var maxL = 0f
        var maxR = 0f
        for (f in 0 until 1024) {
            maxL = maxOf(maxL, abs(leftBuf[f * 2]))
            maxR = maxOf(maxR, abs(leftBuf[f * 2 + 1]))
        }
        assertTrue(maxL > 0.1f)
        assertTrue(maxL <= AcousticLocatorGenerator.HARD_CEILING_AMPLITUDE + 1e-4f)
        assertEquals(0f, maxR, 1e-6f)

        val rightBuf = FloatArray(2048)
        AcousticLocatorGenerator.fillStereoChirpBlock(rightBuf, 48000, 0L, LocatorChannel.RIGHT)
        for (f in 0 until 1024) {
            assertEquals(0f, rightBuf[f * 2], 1e-6f)
        }
    }

    @Test
    fun soundProfilesAndClickFreeAbSwitchingPreserveFiniteOutput() {
        val proc = SoftwarePcmProcessor(sampleRate = 48000, limiterCeilingDb = -1.0f)
        val input = FloatArray(1024) { idx ->
            (0.4 * sin(2.0 * PI * 440.0 * (idx / 2) / 48000.0)).toFloat()
        }

        // Original bypass must preserve samples identically when wetMix reaches 0
        val bypassBuf = input.copyOf()
        repeat(3) { proc.processStereoInterleaved(bypassBuf, bypass = true) }
        val finalBypass = input.copyOf()
        val snapBypass = proc.processStereoInterleaved(finalBypass, bypass = true)
        assertFalse(snapBypass.clippingDetected)
        for (i in finalBypass.indices) {
            assertEquals(input[i], finalBypass[i], 1e-5f)
        }

        // Switch to Balanced -> smooth wet/dry transition without NaN or clipping
        val balanced = SoundProfile.BALANCED.preset!!
        proc.updateFilters(balanced.bandsDb, preampDb = -2.0f, digitalGainDb = 0f)
        val activeBuf = input.copyOf()
        val snapActive = proc.processStereoInterleaved(activeBuf, bypass = false)
        assertFalse(snapActive.clippingDetected)
        assertTrue(activeBuf.all { it.isFinite() })
    }

    @Test
    fun manualPauseIsNeverOverriddenByAudioFocusGain() {
        val fc = PlaybackFocusController()
        fc.onNewPlaybackStarted()
        fc.onUserPause()
        // Transient loss while manually paused -> should NOT mark pausedByFocusLoss
        assertEquals(
            PlaybackFocusController.FocusAction.NONE,
            fc.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT),
        )
        // Regaining focus must NOT auto-resume user-paused playback
        assertEquals(
            PlaybackFocusController.FocusAction.NONE,
            fc.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN),
        )

        // Contrast: when playing, transient loss pauses and focus gain resumes
        fc.onUserResume()
        assertEquals(
            PlaybackFocusController.FocusAction.PAUSE,
            fc.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT),
        )
        assertEquals(
            PlaybackFocusController.FocusAction.RESUME,
            fc.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN),
        )
    }

    @Test
    fun bassAndVocalProfilesProduceDistinctMeasurableResponses() {
        val bassBands = SoundProfile.BASS.preset!!.bandsDb
        val vocalBands = SoundProfile.VOCAL.preset!!.bandsDb
        assertTrue(bassBands[1] > vocalBands[1]) // 62 Hz Bass > Vocal
        assertTrue(vocalBands[5] > bassBands[5]) // 1000 Hz Vocal > Bass
        val (_, safePreamp) = HorusDspMath.computeEqSafePreampDb(bassBands, headroomDb = 1.0f)
        assertTrue(safePreamp < 0f)
    }
}
