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
        assertEquals(100, MxGestureMath.computeVolumePercent(50, -300f, 1000f))
        assertEquals(79, MxGestureMath.computeVolumePercent(50, -100f, 1000f))
        assertEquals(0, MxGestureMath.computeVolumePercent(20, 500f, 1000f))
    }

    @Test
    fun assParser_parsesArabicAndDelayCorrectly() {
        val ass = """
            [Events]
            Dialogue: 0,0:00:02.00,0:00:05.00,Default,,0,0,0,,{\pos(100,200)}مرحبا بكم في حورس
        """.trimIndent()
        val cues = SrtVttSubtitleParser.parse(ass)
        assertEquals(1, cues.size)
        assertEquals("مرحبا بكم في حورس", cues[0].text)
        assertEquals("مرحبا بكم في حورس", SrtVttSubtitleParser.findActiveCue(cues, 3000L, delayMs = 0L))
        // With +1500ms delay, 3000ms maps to 1500ms (before 2000ms cue start)
        assertNull(SrtVttSubtitleParser.findActiveCue(cues, 3000L, delayMs = 1500L))
        assertEquals("مرحبا بكم في حورس", SrtVttSubtitleParser.findActiveCue(cues, 4000L, delayMs = 1500L))
    }

    @Test
    fun aspectCycleSubtitleOffsetClampAndSeekHudFormat() {
        assertEquals(VideoAspectMode.FILL, VideoAspectMode.FIT.next())
        assertEquals(VideoAspectMode.ZOOM, VideoAspectMode.FILL.next())
        assertEquals(VideoAspectMode.RATIO_16_9, VideoAspectMode.ZOOM.next())
        assertEquals(VideoAspectMode.FIT, VideoAspectMode.RATIO_16_9.next())

        assertEquals(-10_000L, MxGestureMath.clampSubtitleOffsetMs(-25_000L))
        assertEquals(10_000L, MxGestureMath.clampSubtitleOffsetMs(25_000L))
        assertEquals("01:25", MxGestureMath.formatDurationMs(85_000L))
        assertEquals("+15s  →  01:25", MxGestureMath.formatSeekHud(70_000L, 85_000L))
    }

    @Test
    fun subtitleDecodeBytes_handlesUtf8BomAndWindows1256Arabic() {
        val sample = "1\n00:00:01,000 --> 00:00:03,000\nمرحبا حورس\n"
        val bomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + sample.toByteArray(Charsets.UTF_8)
        val decodedBom = SrtVttSubtitleParser.decodeBytes(bomBytes)
        assertEquals(1, SrtVttSubtitleParser.parse(decodedBom).size)
        assertEquals("مرحبا حورس", SrtVttSubtitleParser.parse(decodedBom)[0].text)

        val win1256 = java.nio.charset.Charset.forName("windows-1256")
        val ansiBytes = sample.toByteArray(win1256)
        val decodedAnsi = SrtVttSubtitleParser.decodeBytes(ansiBytes)
        assertEquals(1, SrtVttSubtitleParser.parse(decodedAnsi).size)
        assertEquals("مرحبا حورس", SrtVttSubtitleParser.parse(decodedAnsi)[0].text)
    }
}
