package com.horus.audiocompanion.media.video

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3HlsAndDashSupportTest {
    @Test
    fun `hls and dash MediaSource Factory classes resolve on classpath`() {
        val hlsClass = Class.forName("androidx.media3.exoplayer.hls.HlsMediaSource\$Factory")
        val dashClass = Class.forName("androidx.media3.exoplayer.dash.DashMediaSource\$Factory")
        assertNotNull(hlsClass)
        assertNotNull(dashClass)
        assertTrue(hlsClass.name.endsWith("HlsMediaSource\$Factory"))
        assertTrue(dashClass.name.endsWith("DashMediaSource\$Factory"))
    }
}
