package com.horus.audiocompanion.media.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HorusVideoControllerTest {
    @Test
    fun srtParser_parsesMultiLineCuesAndFindsActiveSubtitle() {
        val srt = """
            1
            00:00:01,000 --> 00:00:03,500
            Welcome to HORUS
            Audio Suite

            2
            00:00:04,000 --> 00:00:06,000
            Second line
        """.trimIndent()

        val cues = SrtVttSubtitleParser.parse(srt)
        assertEquals(2, cues.size)
        assertEquals("Welcome to HORUS\nAudio Suite", SrtVttSubtitleParser.findActiveCue(cues, 2000L))
        assertNull(SrtVttSubtitleParser.findActiveCue(cues, 3700L))
        assertEquals("Second line", SrtVttSubtitleParser.findActiveCue(cues, 5000L))
    }

    @Test
    fun srtParser_rejectsOversizedAndMalformedInputsSafely() {
        val oversized = "a".repeat(SrtVttSubtitleParser.MAX_SUBTITLE_BYTES + 10)
        assertEquals(0, SrtVttSubtitleParser.parse(oversized).size)

        val negativeOrInvalid = """
            1
            00:00:08,000 --> 00:00:02,000
            Reversed timestamps should be skipped
        """.trimIndent()
        assertEquals(0, SrtVttSubtitleParser.parse(negativeOrInvalid).size)
    }

    @Test
    fun mxGestureMath_clampsSeekBrightnessAndVolume() {
        assertEquals(45_000L, MxGestureMath.computeSeekPositionMs(0L, 500f, 1000f, 120_000L))
        assertEquals(0L, MxGestureMath.computeSeekPositionMs(10_000L, -500f, 1000f, 120_000L))
        assertEquals(1.0f, MxGestureMath.computeBrightnessNormalized(0.8f, -500f, 1000f), 1e-5f)
        assertEquals(0.05f, MxGestureMath.computeBrightnessNormalized(0.2f, 500f, 1000f), 1e-5f)
        assertEquals(80, MxGestureMath.computeVolumePercent(50, -300f, 1000f))
        assertEquals(0, MxGestureMath.computeVolumePercent(20, 500f, 1000f))
    }
}
