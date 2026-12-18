package com.horus.audiocompanion.media.iptv

import com.horus.audiocompanion.engine.HorusLog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XtreamCustomPortTest {
    @Test
    fun originNormalizer_handlesAllRequiredHostAndPortCases() {
        // Case A: https + host + dedicated port
        assertEquals(
            "https://example.invalid:25463",
            XtreamOriginNormalizer.normalize("https://example.invalid", "25463").getOrThrow(),
        )
        // Case B: host already includes port, dedicated port empty
        assertEquals(
            "https://example.invalid:25463",
            XtreamOriginNormalizer.normalize("https://example.invalid:25463", "").getOrThrow(),
        )
        // Case C: host and field agree
        assertEquals(
            "https://example.invalid:25463",
            XtreamOriginNormalizer.normalize("https://example.invalid:25463", "25463").getOrThrow(),
        )
        // Case D: conflicting ports must be rejected
        assertTrue(XtreamOriginNormalizer.normalize("https://example.invalid:25463", "8080").isFailure)
        // Case E: missing scheme defaults to https
        assertEquals(
            "https://example.invalid:25463",
            XtreamOriginNormalizer.normalize("example.invalid", "25463").getOrThrow(),
        )
        // HTTP custom port
        assertEquals(
            "http://example.invalid:8080",
            XtreamOriginNormalizer.normalize("http://example.invalid", "8080").getOrThrow(),
        )
        // Case F: IPv6 authority + base path preservation
        assertEquals(
            "https://[2001:db8::1]:25463/panel",
            XtreamOriginNormalizer.normalize("https://[2001:db8::1]/panel", "25463").getOrThrow(),
        )
        // Reject invalid ports, CR/LF, embedded userinfo, bad schemes
        assertTrue(XtreamOriginNormalizer.normalize("https://example.invalid", "0").isFailure)
        assertTrue(XtreamOriginNormalizer.normalize("https://example.invalid", "65536").isFailure)
        assertTrue(XtreamOriginNormalizer.normalize("https://user:pass@example.invalid", "25463").isFailure)
        assertTrue(XtreamOriginNormalizer.normalize("ftp://example.invalid", "25463").isFailure)
        assertTrue(XtreamOriginNormalizer.normalize("https://example.invalid\r\nEvil: 1", "").isFailure)
    }

    @Test
    fun xtreamUrlBuilders_preserveCustomPortAcrossApiLiveMovieSeriesAndRedactSecrets() {
        val cfg = HorusXtreamConfig(
            serverUrl = "https://example.invalid",
            username = "test_user",
            password = "test_secret_password",
            port = "25463",
        )
        val apiUrl = XtreamCodesClient.buildPlayerApiUrl(cfg, XtreamCodesClient.ACTION_LIVE_STREAMS)!!
        assertTrue(apiUrl.startsWith("https://example.invalid:25463/player_api.php?"))

        val client = XtreamCodesClient()
        val live = client.parseLiveStreamsJson(
            """[{"stream_id": 101, "name": "Live 1", "category_id": "1"}]""",
            cfg,
        )
        assertEquals(1, live.size)
        assertTrue(live[0].streamUrl.startsWith("https://example.invalid:25463/live/"))
        assertTrue(live[0].backupStreamUrl!!.startsWith("https://example.invalid:25463/live/"))

        val vod = client.parseVodStreamsJson(
            """[{"stream_id": 202, "name": "Movie 1", "container_extension": "mkv", "category_id": "2"}]""",
            cfg,
        )
        assertEquals(1, vod.size)
        assertTrue(vod[0].streamUrl.startsWith("https://example.invalid:25463/movie/"))

        val series = client.parseSeriesJson(
            """[{"series_id": 303, "name": "Series 1", "category_id": "3"}]""",
            cfg,
        )
        assertEquals(1, series.size)
        assertTrue(series[0].streamUrl.startsWith("https://example.invalid:25463/player_api.php?"))

        // Secret redaction & redirect downgrade check
        val redacted = HorusLog.redactSecrets("Failed fetching $apiUrl")
        assertFalse(redacted.contains("test_secret_password"))
        assertNull(IptvNetworkHelper.resolveSafeRedirect("https://example.invalid:25463/api", "http://untrusted.invalid/next"))
    }

    @Test
    fun perChannelHeaders_rejectCrLfAndBuildAllowlistedHeaders() {
        val headers = IptvPlaybackPolicy.buildChannelRequestHeaders(
            userAgent = "HorusPlayer/10.2.1",
            referer = "https://example.invalid:25463/ref",
        )
        assertEquals("HorusPlayer/10.2.1", headers["User-Agent"])
        assertEquals("https://example.invalid:25463/ref", headers["Referer"])
        assertNull(IptvPlaybackPolicy.sanitizeHeaderValue("Bad\r\nInjected: 1"))
    }

    @Test
    fun roomProfileStore_persistsNormalizedCustomPortOrigin() = runBlocking {
        val store = InMemoryIptvProfileStore()
        val origin = XtreamOriginNormalizer.normalize("example.invalid", "25463").getOrThrow()
        store.upsertProfile(
            IptvPlaylistProfileEntity(
                id = "xtream_custom_port",
                displayName = "example.invalid:25463",
                sourceType = IptvProfileSourceType.XTREAM.name,
                sourceUriOrUrl = origin,
                credentialRef = "xtream_custom_port",
                importedAtMs = 1L,
                lastRefreshedAtMs = 1L,
                lastSyncSuccessAtMs = 1L,
                channelCount = 1,
                categoryCount = 1,
            ),
        )
        val saved = store.getAllProfiles().single()
        assertEquals("https://example.invalid:25463", saved.sourceUriOrUrl)
    }
}
