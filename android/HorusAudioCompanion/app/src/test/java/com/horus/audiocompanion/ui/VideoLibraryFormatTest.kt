package com.horus.audiocompanion.ui

import com.horus.audiocompanion.ui.components.VideoRowMetadataHelper
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoLibraryFormatTest {
    @Test
    fun `duration badge and format tag detection work cleanly`() {
        assertEquals("00:27", VideoRowMetadataHelper.formatDurationBadge(27_000L))
        assertEquals("04:02", VideoRowMetadataHelper.formatDurationBadge(242_000L))
        assertEquals("00:00", VideoRowMetadataHelper.formatDurationBadge(-500L))

        assertEquals("MKV", VideoRowMetadataHelper.detectFormatTag("Anime_Ep01.mkv"))
        assertEquals("HLS", VideoRowMetadataHelper.detectFormatTag("Channel.m3u8"))
        assertEquals("MP4", VideoRowMetadataHelper.detectFormatTag("Clip.mp4"))
    }
}
