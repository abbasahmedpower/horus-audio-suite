package com.horus.audiocompanion.media.video

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusDecoderSwitchTest {
    private data class FakeCodec(val name: String, val isSoftware: Boolean)

    @Test
    fun `capture handles null player cleanly without throwing`() {
        val snap = HorusDecoderSwitch.capture(null)
        assertEquals(0, snap.mediaItemIndex)
        assertEquals(0L, snap.positionMs)
        assertTrue(snap.playWhenReady)
        assertEquals(1.0f, snap.speed, 1e-6f)
    }

    @Test
    fun `fallback chain and decoder failure codes are consistent`() {
        assertEquals(VideoDecoderPreference.HW, HorusDecoderSwitch.fallbackFor(VideoDecoderPreference.SW))
        assertEquals(VideoDecoderPreference.HW, HorusDecoderSwitch.fallbackFor(VideoDecoderPreference.HW_PLUS))
        assertEquals(VideoDecoderPreference.SW, HorusDecoderSwitch.fallbackFor(VideoDecoderPreference.HW))

        assertTrue(HorusDecoderSwitch.isDecoderFailure(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertTrue(HorusDecoderSwitch.isDecoderFailure(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertFalse(HorusDecoderSwitch.isDecoderFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertTrue(HorusDecoderSwitch.fallbackNotice(VideoDecoderPreference.SW, VideoDecoderPreference.HW).contains("HW"))
    }

    @Test
    fun `orderByPreference sorts HW HW+ and SW honestly without returning empty`() {
        val codecs = listOf(
            FakeCodec("c2.android.avc.decoder", isSoftware = true),
            FakeCodec("c2.mtk.avc.decoder", isSoftware = false),
        )
        val hw = HorusDecoderSwitch.orderByPreference(codecs, VideoDecoderPreference.HW, "video/avc") { it.isSoftware }
        assertFalse(hw.first().isSoftware)

        val sw = HorusDecoderSwitch.orderByPreference(codecs, VideoDecoderPreference.SW, "video/avc") { it.isSoftware }
        assertTrue(sw.first().isSoftware)

        val hwPlusVideo = HorusDecoderSwitch.orderByPreference(codecs, VideoDecoderPreference.HW_PLUS, "video/avc") { it.isSoftware }
        assertFalse(hwPlusVideo.first().isSoftware)

        val hwPlusAudio = HorusDecoderSwitch.orderByPreference(codecs, VideoDecoderPreference.HW_PLUS, "audio/mp4a-latm") { it.isSoftware }
        assertEquals(codecs, hwPlusAudio)
    }

    @Test
    fun `surface rebind and no-frame watchdog policy behave safely`() {
        val p1 = Any()
        val p2 = Any()
        assertFalse(HorusSurfaceRebindPolicy.shouldRebindPlayer(p1, p1))
        assertTrue(HorusSurfaceRebindPolicy.shouldRebindPlayer(p1, p2))
        assertTrue(HorusSurfaceRebindPolicy.shouldRebindPlayer(null, p2))

        assertTrue(
            HorusSurfaceRebindPolicy.shouldTriggerNoFrameFallback(
                hasVideoTrack = true, isPlaying = true, playWhenReady = true,
                playbackState = Player.STATE_READY, hasRenderedFrame = false, fallbackAlreadyTried = false,
            ),
        )
        assertFalse(
            HorusSurfaceRebindPolicy.shouldTriggerNoFrameFallback(
                hasVideoTrack = false, isPlaying = true, playWhenReady = true,
                playbackState = Player.STATE_READY, hasRenderedFrame = false, fallbackAlreadyTried = false,
            ),
        )
        assertFalse(
            HorusSurfaceRebindPolicy.shouldTriggerNoFrameFallback(
                hasVideoTrack = true, isPlaying = true, playWhenReady = true,
                playbackState = Player.STATE_READY, hasRenderedFrame = true, fallbackAlreadyTried = false,
            ),
        )
    }
}
