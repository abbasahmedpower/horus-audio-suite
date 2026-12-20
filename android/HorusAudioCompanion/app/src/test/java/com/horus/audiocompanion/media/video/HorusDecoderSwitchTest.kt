package com.horus.audiocompanion.media.video

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusDecoderSwitchTest {
    private data class FakeCodec(val name: String, val isSoftware: Boolean, val isHardware: Boolean)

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
            FakeCodec("c2.android.avc.decoder", isSoftware = true, isHardware = false),
            FakeCodec("c2.mtk.avc.decoder", isSoftware = false, isHardware = true),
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
    fun `verified codec policy never labels software as hardware and falls back only when needed`() {
        val codecs = listOf(
            FakeCodec("c2.android.avc.decoder", isSoftware = true, isHardware = false),
            FakeCodec("c2.mtk.avc.decoder", isSoftware = false, isHardware = true),
        )
        val sw = HorusDecoderSwitch.orderByVerifiedPreference(codecs, VideoDecoderPreference.SW, { it.isSoftware }, { it.isHardware })
        assertEquals("c2.android.avc.decoder", sw.first().name)
        val hw = HorusDecoderSwitch.orderByVerifiedPreference(codecs, VideoDecoderPreference.HW, { it.isSoftware }, { it.isHardware })
        assertEquals("c2.mtk.avc.decoder", hw.first().name)
        assertEquals("SW", HorusDecoderSwitch.classifyCodecName("c2.android.avc.decoder"))
        assertEquals("HW/UNKNOWN", HorusDecoderSwitch.classifyCodecName("c2.mtk.avc.decoder"))

        val softwareOnly = listOf(FakeCodec("c2.android.avc.decoder", true, false))
        val hwFallback = HorusDecoderSwitch.orderByVerifiedPreference(softwareOnly, VideoDecoderPreference.HW_PLUS, { it.isSoftware }, { it.isHardware })
        assertEquals(softwareOnly, hwFallback)
    }

    @Test
    fun `switch guard serializes transitions and rollback preserves prior mode`() {
        val guard = DecoderSwitchGuard()
        assertTrue(guard.tryStart())
        assertFalse(guard.tryStart())
        guard.finish()
        assertTrue(guard.tryStart())
        guard.finish()
        assertEquals(VideoDecoderPreference.HW, HorusDecoderSwitch.rollbackPreference(VideoDecoderPreference.HW, VideoDecoderPreference.SW))
        assertEquals(VideoDecoderPreference.HW, HorusDecoderSwitch.rollbackPreference(VideoDecoderPreference.SW, VideoDecoderPreference.SW))
    }

    @Test
    fun `surface rebind and no-frame watchdog policy behave safely`() {
        val p1 = Any()
        val p2 = Any()
        assertEquals(1, HorusSurfaceRebindPolicy.nextSurfaceGeneration(0))
        assertEquals(2, HorusSurfaceRebindPolicy.nextSurfaceGeneration(1))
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

    @Test
    fun `live boost sync updates HorusMedia3AudioProcessor up to 120 dB without bypass`() {
        val processor = com.horus.audiocompanion.audio.HorusMedia3AudioProcessor()
        val initial = VideoStudioDspState(dspEnabled = false, boostDb = 0f)
        val synced64 = HorusSurfaceRebindPolicy.syncBoostToProcessor(processor, initial, boostEnabled = true, boostDb = 64f)
        assertTrue(synced64.dspEnabled)
        assertEquals(64f, synced64.boostDb, 1e-3f)
        assertFalse(processor.fullDryBypass)

        val synced120 = HorusSurfaceRebindPolicy.syncBoostToProcessor(processor, synced64, boostEnabled = true, boostDb = 120f)
        assertEquals(120f, synced120.boostDb, 1e-3f)
        assertFalse(processor.fullDryBypass)

        val disabled = HorusSurfaceRebindPolicy.syncBoostToProcessor(processor, synced120.copy(dspEnabled = false), boostEnabled = false, boostDb = 24f)
        assertFalse(disabled.dspEnabled)
        assertTrue(processor.fullDryBypass)

        val eqOnly = HorusSurfaceRebindPolicy.syncBoostToProcessor(
            processor,
            VideoStudioDspState(dspEnabled = true, boostDb = 0f, eqBandsDb = floatArrayOf(6f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
            boostEnabled = false,
            boostDb = 0f,
        )
        assertTrue(eqOnly.dspEnabled)
        assertFalse(processor.eqBypass)
        assertFalse(processor.fullDryBypass)
    }

    @Test
    fun `decoder switch snapshot preserves repeat mode and queue navigator handles all loop modes`() {
        val snap = DecoderSwitchSnapshot(mediaItemIndex = 2, positionMs = 45_000L, playWhenReady = true, speed = 1.25f, repeatMode = Player.REPEAT_MODE_ALL)
        assertEquals(Player.REPEAT_MODE_ALL, snap.repeatMode)

        assertEquals(1, com.horus.audiocompanion.audio.HorusQueueNavigator.onTrackEnded(0, 3, com.horus.audiocompanion.audio.RepeatMode.OFF))
        assertEquals(null, com.horus.audiocompanion.audio.HorusQueueNavigator.onTrackEnded(2, 3, com.horus.audiocompanion.audio.RepeatMode.OFF))
        assertEquals(0, com.horus.audiocompanion.audio.HorusQueueNavigator.onTrackEnded(2, 3, com.horus.audiocompanion.audio.RepeatMode.REPEAT_ALL))
        assertEquals(1, com.horus.audiocompanion.audio.HorusQueueNavigator.onTrackEnded(1, 3, com.horus.audiocompanion.audio.RepeatMode.REPEAT_ONE))
    }
}
