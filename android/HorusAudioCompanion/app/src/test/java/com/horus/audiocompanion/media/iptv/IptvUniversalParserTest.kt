package com.horus.audiocompanion.media.iptv

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class IptvUniversalParserTest {
    @Test
    fun `decodePlaylistBytes handles UTF8 BOM Windows1256 Arabic and rejects binary`() {
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "#EXTM3U\n#EXTINF:-1,قناة العرب\nhttps://example.invalid:25463/live.ts".toByteArray(StandardCharsets.UTF_8)
        val decodedBom = HorusIptvParser.decodePlaylistBytes(utf8Bom)
        assertTrue(decodedBom.contains("قناة العرب"))

        val win1256 = "#EXTM3U\n#EXTINF:-1,قناة الرياضة\nhttp://example.invalid:8080/sport.m3u8"
            .toByteArray(Charset.forName("windows-1256"))
        val decodedArabic = HorusIptvParser.decodePlaylistBytes(win1256)
        assertTrue(decodedArabic.contains("قناة الرياضة"))

        val elfBinary = byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x02, 0x01)
        assertThrows(IllegalArgumentException::class.java) {
            HorusIptvParser.decodePlaylistBytes(elfBinary)
        }
        val nulBinary = "#EXTM3U\u0000binary".toByteArray(StandardCharsets.UTF_8)
        assertThrows(IllegalArgumentException::class.java) {
            HorusIptvParser.decodePlaylistBytes(nulBinary)
        }
    }

    @Test
    fun `parses M3U_PLUS with EPG urls EXTGRP EXTVLCOPT headers and inert KODIPROP`() {
        val playlist = """
            #EXTM3U url-tvg="https://example.invalid:25463/epg.xml,http://example.invalid:8080/epg2.xml"
            #EXTINF:-1 tvg-id="ch1" tvg-name="News HD" tvg-logo="https://example.invalid/logo.png" group-title="OldGroup",News Live
            #EXTGRP:Breaking News
            #EXTVLCOPT:http-user-agent=HorusAgent/2.0
            #EXTVLCOPT:http-referrer=https://example.invalid/portal
            #KODIPROP:inputstream.adaptive.license_type=clearkey
            https://example.invalid:25463/live/stream.m3u8?token=a+b%20c
            #EXTINF:-1,Second Channel
            http://example.invalid:8080/live/2.ts
        """.trimIndent()

        val result = HorusIptvParser.parseUniversalSync(playlist)
        assertEquals(PlaylistFormat.M3U_PLUS, result.format)
        assertEquals(2, result.epgUrls.size)
        assertEquals(2, result.channels.size)

        val ch1 = result.channels[0]
        assertEquals("Breaking News", ch1.groupTitle)
        assertEquals("HorusAgent/2.0", ch1.httpUserAgent)
        assertEquals("https://example.invalid/portal", ch1.httpReferrer)
        assertEquals("https://example.invalid:25463/live/stream.m3u8?token=a+b%20c", ch1.streamUrl)

        val ch2 = result.channels[1]
        assertNull(ch2.httpUserAgent)
        assertNull(ch2.httpReferrer)
        assertEquals("http://example.invalid:8080/live/2.ts", ch2.streamUrl)
    }

    @Test
    fun `parses Enigma2 bouquet and sh as text without executing shell commands`() {
        val enigmaText = """
            #!/bin/sh
            #NAME Arabic Sports
            #SERVICE 4097:0:1:0:0:0:0:0:0:0:https%3a//example.invalid%3a25463/live/a+b.ts
            #DESCRIPTION Sports 1 HD
            #SERVICE 4097:0:1:0:0:0:0:0:0:0:http%3A//example.invalid%3A8080/live/2.ts:Inline Name
        """.trimIndent()

        val res = HorusIptvParser.parseUniversalSync(enigmaText)
        assertEquals(PlaylistFormat.ENIGMA2, res.format)
        assertEquals(2, res.channels.size)
        assertEquals("Sports 1 HD", res.channels[0].name)
        assertEquals("https://example.invalid:25463/live/a+b.ts", res.channels[0].streamUrl)
        assertEquals("Arabic Sports", res.channels[0].groupTitle)
        assertEquals("Inline Name", res.channels[1].name)
        assertEquals("http://example.invalid:8080/live/2.ts", res.channels[1].streamUrl)

        assertThrows(IllegalArgumentException::class.java) {
            HorusIptvParser.parseUniversalSync("#!/bin/sh\necho hello\nrm -rf /tmp/x")
        }
    }

    @Test
    fun `parses MediaStar receiver lists and scales to 10000 channels cleanly`() = runBlocking {
        val msText = """
            I: http://example.invalid:8080/ms1.ts|MediaStar One
            I: https://example.invalid:25463/ms2.ts MediaStar Two
        """.trimIndent()
        val msRes = HorusIptvParser.parseUniversalSync(msText)
        assertEquals(PlaylistFormat.MEDIASTAR, msRes.format)
        assertEquals(2, msRes.channels.size)
        assertEquals("MediaStar One", msRes.channels[0].name)
        assertEquals("MediaStar Two", msRes.channels[1].name)

        val sb = StringBuilder("#EXTM3U\n")
        for (i in 1..10_000) {
            sb.append("#EXTINF:-1,Ch $i\nhttps://example.invalid:25463/live/$i.ts\n")
        }
        val bigRes = HorusIptvParser.parseUniversalCancellable(sb.toString())
        assertEquals(10_000, bigRes.channels.size)
    }
}
