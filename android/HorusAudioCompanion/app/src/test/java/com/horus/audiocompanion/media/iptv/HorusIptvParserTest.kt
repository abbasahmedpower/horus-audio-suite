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

    @Test
    fun arabicNormalizationDeduplicationUnsafeUrlRejectionAndXmltvEpg() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="eg1" group-title="أخبار عربية",أَخْبَارُ الإِسْكَنْدَرِيَّةِ
            https://live.example.com/alex.m3u8
            #EXTINF:-1 tvg-id="dup" group-title="أخبار عربية",Duplicate
            https://live.example.com/alex.m3u8
            #EXTINF:-1 tvg-id="bad" group-title="Bad",Unsafe File
            file:///etc/passwd
        """.trimIndent()

        val channels = HorusIptvParser.parseM3uSync(m3u)
        assertEquals(1, channels.size)

        val arabicHit = HorusIptvParser.filterChannels(channels, null, "اخبار الاسكندريه", false)
        assertEquals(1, arabicHit.size)
        assertEquals("eg1", arabicHit.first().tvgId)

        val epgXml = """
            <tv>
              <programme start="20261208180000 +0200" stop="20261208190000 +0200" channel="eg1">
                <title>نشرة المساء &amp; الرياضة</title>
              </programme>
              <programme start="20261208190000 +0200" stop="20261208200000 +0200" channel="eg1">
                <title>برنامج خاص</title>
              </programme>
            </tv>
        """.trimIndent()
        val programs = HorusIptvParser.parseXmltvEpg(epgXml)
        val nowSec = HorusIptvParser.parseXmltvTimestampUtc("20261208183000 +0200")!!
        val nowNext = HorusIptvParser.findCurrentAndNextProgram(programs, "eg1", nowSec)
        assertEquals("نشرة المساء & الرياضة", nowNext.current?.title)
        assertEquals("برنامج خاص", nowNext.next?.title)

        val backoff = StreamReconnectBackoff(baseDelayMs = 1_000L, maxDelayMs = 5_000L, maxAttempts = 3)
        assertEquals(1_000L, backoff.onDisconnect())
        assertEquals(2_000L, backoff.onDisconnect())
        assertEquals(4_000L, backoff.onDisconnect())
        assertNull(backoff.onDisconnect())
        assertEquals(IptvStreamConnectionState.FAILED, backoff.state)
    }

    @Test
    fun urlValidation_rejectsJavascriptFileDataFtpAndControlChars() {
        val unsafeUrls = listOf(
            "javascript:alert(1)",
            "JAVASCRIPT:void(0)",
            "file:///etc/passwd",
            "FILE:///sdcard/secret.txt",
            "data:text/html,<script>alert(1)</script>",
            "DATA:application/octet-stream;base64,AAAA",
            "ftp://files.example.com/live.ts",
            "content://media/external/video/1",
            "https://example.com/live\r\nInjected: header",
            "http://",
            "https://..",
            "",
        )
        unsafeUrls.forEach { bad ->
            org.junit.Assert.assertFalse("Expected unsafe URL rejected: $bad", HorusIptvParser.isSafeStreamUrl(bad))
        }
        org.junit.Assert.assertTrue(HorusIptvParser.isSafeStreamUrl("https://stream.example.com/live/1.m3u8"))
        org.junit.Assert.assertTrue(HorusIptvParser.isSafeStreamUrl("http://iptv.local:8080/live/ch1.ts"))
    }

    @Test
    fun m3uFuzzInputs_neverCrashAndRejectUnsafeOrMalformedEntries() {
        val oversizedUrl = "https://example.com/" + "a".repeat(3000) + ".m3u8"
        val fuzzCases = listOf(
            // 1. Truncated #EXTINF with unclosed quote and missing stream URL
            "#EXTM3U\n#EXTINF:-1 tvg-id=\"unclosed group-title=\"News",
            // 2. Binary / control character garbage
            "#EXTM3U\n\u0000\u0007\u001B#EXTINF:-1,Bad\nhttps://example.com/ok\u0000.m3u8",
            // 3. Oversized URL (> 2048 bytes)
            "#EXTM3U\n#EXTINF:-1,Huge\n$oversizedUrl",
            // 4. Dangerous schemes (javascript:, file:, data:) mixed with 1 valid stream
            """
                #EXTM3U
                #EXTINF:-1 tvg-logo="javascript:alert(1)",JS Attack
                javascript:alert(1)
                #EXTINF:-1,Local File Attack
                file:///etc/passwd
                #EXTINF:-1,Data URI Attack
                data:text/plain;base64,SGVsbG8=
                #EXTINF:-1 tvg-logo="data:image/png;base64,AAAA",Valid Stream
                https://valid.example.com/live/ok.m3u8
            """.trimIndent(),
            // 5. Multiple orphan #EXTINF lines, empty attributes, BOM + CRLF
            "\uFEFF#EXTM3U\r\n#EXTINF:-1 group-title=\"\",Orphan 1\r\n#EXTINF:-1,Orphan 2\r\n\r\n",
            // 6. Malformed quotes & missing commas
            "#EXTM3U\n#EXTINF:-1 tvg-id=\"\"\"\"\"\"\" broken\nhttps://valid2.example.com/ch.ts",
            // 7. Whitespace / empty input
            "   \n\t\r\n   ",
        )

        val parsedCounts = fuzzCases.map { raw -> HorusIptvParser.parseM3uSync(raw).size }
        assertEquals(listOf(0, 0, 0, 1, 0, 1, 0), parsedCounts)

        // Ensure valid stream in case #4 stripped the unsafe data: logo URL
        val case4 = HorusIptvParser.parseM3uSync(fuzzCases[3])
        assertEquals(1, case4.size)
        assertEquals("https://valid.example.com/live/ok.m3u8", case4[0].streamUrl)
        assertNull(case4[0].tvgLogo)
    }
}
