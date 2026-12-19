package com.horus.audiocompanion.media.video

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPlayerModeAndHudTest {
    @Test
    fun `hud auto-hides only when visible playing and no dialog buffering seek or lock`() {
        assertTrue(
            VideoHudVisibilityStateMachine.shouldAutoHide(
                controlsVisible = true,
                isPlaying = true,
                isBuffering = false,
                isSeeking = false,
                anyDialogOrSheetOpen = false,
                controlsLocked = false,
            ),
        )
        assertFalse(VideoHudVisibilityStateMachine.shouldAutoHide(true, isPlaying = false, false, false, false, false))
        assertFalse(VideoHudVisibilityStateMachine.shouldAutoHide(true, true, isBuffering = true, false, false, false))
        assertFalse(VideoHudVisibilityStateMachine.shouldAutoHide(true, true, false, isSeeking = true, false, false))
        assertFalse(VideoHudVisibilityStateMachine.shouldAutoHide(true, true, false, false, anyDialogOrSheetOpen = true, false))
        assertFalse(VideoHudVisibilityStateMachine.shouldAutoHide(true, true, false, false, false, controlsLocked = true))
        assertTrue(VideoHudVisibilityStateMachine.onSingleTap(false))
        assertFalse(VideoHudVisibilityStateMachine.onSingleTap(true))
    }

    @Test
    fun `external player intent builder enforces safe URI and read grant`() {
        val spec = HorusExternalPlayerLauncher.buildSafeLaunchSpec(
            "https://example.invalid:25463/live/stream.m3u8",
            mimeType = "application/x-mpegURL",
        )
        assertEquals(Intent.ACTION_VIEW, spec.action)
        assertEquals("application/x-mpegURL", spec.mimeType)
        assertTrue((spec.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

        assertThrows(IllegalArgumentException::class.java) {
            HorusExternalPlayerLauncher.buildSafeLaunchSpec("javascript:alert(1)")
        }
    }

    @Test
    fun `player mode enum covers internal external and ask`() {
        assertEquals(listOf(HorusVideoPlayerMode.INTERNAL, HorusVideoPlayerMode.EXTERNAL, HorusVideoPlayerMode.ASK), HorusVideoPlayerMode.entries)
    }

    @Test
    fun `top bar responsiveness and 35-percent gesture math behave smoothly`() {
        assertFalse(MxGestureMath.shouldShowTopBarMeta(360))
        assertTrue(MxGestureMath.shouldShowTopBarMeta(720))

        // Full 0..100% sweep in ~35% of 1000px height (350px)
        val bUp = MxGestureMath.computeBrightnessNormalized(0.2f, dragDeltaYPx = -280f, viewportHeightPx = 1000f)
        assertEquals(1.0f, bUp, 1e-3f)
        val bDown = MxGestureMath.computeBrightnessNormalized(0.5f, dragDeltaYPx = 350f, viewportHeightPx = 1000f)
        assertEquals(0.05f, bDown, 1e-3f)

        val vNorm = MxGestureMath.computeVolumeNormalized(0.5f, dragDeltaYPx = -175f, viewportHeightPx = 1000f)
        assertEquals(1.0f, vNorm, 1e-3f)
        assertEquals(100, MxGestureMath.computeVolumePercent(50, dragDeltaYPx = -175f, viewportHeightPx = 1000f))
    }

    @Test
    fun `video output settings defaults and hdmi audio modes are consistent`() {
        val defaults = VideoOutputSettings()
        assertEquals(VideoDecoderPreference.HW, defaults.defaultDecoderMode)
        assertTrue(defaults.seamlessAutoFallback)
        assertTrue(defaults.hdmiExternalDisplayEnabled)
        assertEquals(HdmiAudioOutputMode.PROCESSED_PCM, defaults.hdmiAudioMode)
        assertEquals(listOf(HdmiAudioOutputMode.PROCESSED_PCM, HdmiAudioOutputMode.HDMI_PASSTHROUGH), HdmiAudioOutputMode.entries)
    }

    @Test
    fun `video repeat mode cycles off to all to one and maps to media3 repeat modes`() {
        assertEquals(androidx.media3.common.Player.REPEAT_MODE_OFF, VideoRepeatMode.OFF.exoRepeatMode)
        assertEquals(androidx.media3.common.Player.REPEAT_MODE_ALL, VideoRepeatMode.ALL.exoRepeatMode)
        assertEquals(androidx.media3.common.Player.REPEAT_MODE_ONE, VideoRepeatMode.ONE.exoRepeatMode)

        assertEquals(VideoRepeatMode.ALL, VideoRepeatMode.OFF.next())
        assertEquals(VideoRepeatMode.ONE, VideoRepeatMode.ALL.next())
        assertEquals(VideoRepeatMode.OFF, VideoRepeatMode.ONE.next())
    }
}
