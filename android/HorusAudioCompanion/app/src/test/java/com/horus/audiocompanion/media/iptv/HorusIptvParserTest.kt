package com.horus.audiocompanion.media.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HorusIptvParserTest {

    @Test
    fun parseM3uFixture_parsesThreeChannelsOfflineWithGroupsAndFiltering() {
        val fixture = """
            #EXTM3U
            #EXTINF:-1 tvg-id="news1" tvg-logo="https://example.com/1.png" group-title="News",Al Jazeera Test
            https://stream.example.com/live/news1.m3u8
            #EXTINF:-1 tvg-id="sports1" group-title="Sports",Sports HD Test
            https://stream.example.com/live/sports1.m3u8
            #EXTINF:-1 tvg-id="doc1" group-title="Documentary",Science Doc Test
            http://stream.example.com/live/doc1.ts
        """.trimIndent()

        val channels = HorusIptvParser.parseM3uSync(fixture)
        assertEquals(3, channels.size)
        assertEquals("Al Jazeera Test", channels[0].name)
        assertEquals("News", channels[0].groupTitle)
        assertEquals("https://stream.example.com/live/news1.m3u8", channels[0].streamUrl)
        assertEquals("Sports", channels[1].groupTitle)
        assertEquals("Documentary", channels[2].groupTitle)

        val sportsOnly = HorusIptvParser.filterChannels(channels, category = "Sports", query = "", favoritesOnly = false)
        assertEquals(1, sportsOnly.size)
        assertEquals("Sports HD Test", sportsOnly.first().name)

        val searchDoc = HorusIptvParser.filterChannels(channels, category = null, query = "science", favoritesOnly = false)
        assertEquals(1, searchDoc.size)
        assertEquals("Science Doc Test", searchDoc.first().name)

        // Xtream empty credentials return null (no default pirate playlist)
        assertNull(HorusXtreamConfig().toM3uUrl())
    }
}
