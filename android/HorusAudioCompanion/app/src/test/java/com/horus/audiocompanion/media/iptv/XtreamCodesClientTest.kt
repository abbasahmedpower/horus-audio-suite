package com.horus.audiocompanion.media.iptv

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class XtreamCodesClientTest {

    private class LocalMockXtreamServer(
        private val handler: (pathAndQuery: String, userAgent: String) -> String,
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val port: Int get() = socket.localPort

        private val acceptThread = thread(isDaemon = true, name = "MockXtreamHttp") {
            while (running.get()) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                try {
                    client.use { conn ->
                        val reader = BufferedReader(InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))
                        val requestLine = reader.readLine() ?: return@use
                        val pathAndQuery = requestLine.split(" ").getOrNull(1).orEmpty()
                        var ua = ""
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("User-Agent:", ignoreCase = true)) {
                                ua = line.substringAfter(':').trim()
                            }
                        }
                        val bodyBytes = handler(pathAndQuery, ua).toByteArray(StandardCharsets.UTF_8)
                        val header = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: application/json; charset=utf-8\r\n")
                            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        val out = conn.getOutputStream()
                        out.write(header.toByteArray(StandardCharsets.US_ASCII))
                        out.write(bodyBytes)
                        out.flush()
                    }
                } catch (_: Throwable) {
                    // Closed during teardown
                }
            }
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            runCatching { acceptThread.join(500) }
        }
    }

    @Test
    fun xtreamApiMockServer_parsesAllSevenActions_cachesEpgWithTtl_andSupportsPagingFavoritesRecents() = runBlocking {
        val epgCalls = AtomicInteger(0)
        val lastUserAgent = AtomicReference("")
        val nowMs = AtomicLong(1_000_000L)

        val b64Title = Base64.getEncoder().encodeToString("نشرة الأخبار المسائية".toByteArray(StandardCharsets.UTF_8))
        val b64Desc = Base64.getEncoder().encodeToString("تغطية شاملة للأخبار".toByteArray(StandardCharsets.UTF_8))

        val server = LocalMockXtreamServer { pathAndQuery, ua ->
            lastUserAgent.set(ua)
            val rawQuery = URI("http://127.0.0.1$pathAndQuery").rawQuery.orEmpty()
            val params = rawQuery.split("&").associate { pair ->
                val idx = pair.indexOf('=')
                if (idx >= 0) pair.substring(0, idx) to pair.substring(idx + 1) else pair to ""
            }
            when (params["action"]) {
                XtreamCodesClient.ACTION_LIVE_CATEGORIES ->
                    """[{"category_id":"10","category_name":"News"},{"category_id":"20","category_name":"Sports"}]"""
                XtreamCodesClient.ACTION_VOD_CATEGORIES ->
                    """[{"category_id":"30","category_name":"Sci-Fi"}]"""
                XtreamCodesClient.ACTION_SERIES_CATEGORIES ->
                    """[{"category_id":"40","category_name":"Drama"}]"""
                XtreamCodesClient.ACTION_LIVE_STREAMS ->
                    """[
                        {"stream_id":101,"name":"Al Arabiya HD","category_id":"10","stream_icon":"https://img.example.com/101.png","epg_channel_id":"ar1"},
                        {"stream_id":102,"name":"BeIN Sports Test","category_id":"20","stream_icon":"javascript:alert(1)","epg_channel_id":"sp1"},
                        {"stream_id":103,"name":"Cairo Live","category_id":"10","stream_icon":"https://img.example.com/103.png","epg_channel_id":"eg1"}
                    ]"""
                XtreamCodesClient.ACTION_VOD_STREAMS ->
                    """[{"stream_id":501,"name":"Dune Documentary","category_id":"30","container_extension":"mkv","stream_icon":"https://img.example.com/501.jpg"}]"""
                XtreamCodesClient.ACTION_SERIES ->
                    """[{"series_id":801,"name":"Horus Chronicles","category_id":"40","cover":"https://img.example.com/801.jpg"}]"""
                XtreamCodesClient.ACTION_SHORT_EPG -> {
                    val callNum = epgCalls.incrementAndGet()
                    """{"epg_listings":[{"title":"$b64Title","description":"$b64Desc ($callNum)","start_timestamp":"1700000000","stop_timestamp":"1700003600"}]}"""
                }
                else -> """{"user_info":{"auth":1}}"""
            }
        }

        server.use { srv ->
            val baseUrl = "http://127.0.0.1:${srv.port}"
            val config = HorusXtreamConfig(baseUrl, "alice_user", "s3cr3t_pass!")
            val customUa = "HORUS-Test-Player/9.0"
            val client = XtreamCodesClient(epgTtlMs = 60_000L, clockMs = { nowMs.get() })

            // 1) All 3 category actions over real HTTP player_api.php
            val liveCats = client.getLiveCategories(config, customUa)
            val vodCats = client.getVodCategories(config, customUa)
            val seriesCats = client.getSeriesCategories(config, customUa)
            assertEquals(2, liveCats.size)
            assertEquals("News", liveCats[0].categoryName)
            assertEquals(1, vodCats.size)
            assertEquals("Sci-Fi", vodCats[0].categoryName)
            assertEquals(1, seriesCats.size)
            assertEquals("Drama", seriesCats[0].categoryName)
            assertEquals(customUa, lastUserAgent.get())

            // 2) All 3 stream/series actions + unsafe icon rejection (javascript:)
            val liveStreams = client.getLiveStreams(config, null, customUa)
            val vodStreams = client.getVodStreams(config, null, customUa)
            val series = client.getSeries(config, null, customUa)
            assertEquals(3, liveStreams.size)
            assertEquals("$baseUrl/live/alice_user/s3cr3t_pass%21/101.m3u8", liveStreams[0].streamUrl)
            assertEquals("$baseUrl/live/alice_user/s3cr3t_pass%21/101.ts", liveStreams[0].backupStreamUrl)
            assertNull("javascript: logo URL must be stripped", liveStreams[1].logoUrl)
            assertEquals(1, vodStreams.size)
            assertTrue(vodStreams[0].streamUrl.endsWith("/501.mkv"))
            assertEquals(1, series.size)
            assertEquals(XtreamMediaType.SERIES, series[0].mediaType)

            // 3) get_short_epg with Base64 decoding + TTL cache
            val epg1 = client.getShortEpg(config, "101", limit = 2, userAgent = customUa)
            assertEquals(1, epg1.size)
            assertEquals("نشرة الأخبار المسائية", epg1[0].title)
            assertEquals(1, epgCalls.get())

            // Within TTL -> served from cache (no second HTTP call)
            nowMs.addAndGet(30_000L)
            val epgCached = client.getShortEpg(config, "101", limit = 2, userAgent = customUa)
            assertEquals(1, epgCalls.get())
            assertEquals(epg1, epgCached)

            // After TTL -> refreshes from server
            nowMs.addAndGet(65_000L)
            val epgRefreshed = client.getShortEpg(config, "101", limit = 2, userAgent = customUa)
            assertEquals(2, epgCalls.get())
            assertTrue(epgRefreshed[0].description.contains("(2)"))

            // 4) Catalog paging, favorites & recents per type (LIVE / VOD / SERIES)
            val store = InMemoryIptvCatalogStore()
            store.saveCategories(liveCats + vodCats + seriesCats)
            store.saveStreams(liveStreams + vodStreams + series)

            val page0 = store.getStreamsPaged(XtreamMediaType.LIVE, categoryId = null, page = 0, pageSize = 2)
            val page1 = store.getStreamsPaged(XtreamMediaType.LIVE, categoryId = null, page = 1, pageSize = 2)
            assertEquals(2, page0.size)
            assertEquals(1, page1.size)

            store.setFavorite("xtream_live_101", true)
            store.setFavorite("xtream_vod_501", true)
            store.markWatched("xtream_live_103", 5_000L)
            store.markWatched("xtream_live_101", 9_000L)
            store.markWatched("xtream_series_801", 7_000L)

            assertEquals(listOf("xtream_live_101"), store.getFavoritesPaged(XtreamMediaType.LIVE, 0, 10).map { it.id })
            assertEquals(listOf("xtream_vod_501"), store.getFavoritesPaged(XtreamMediaType.VOD, 0, 10).map { it.id })
            assertTrue(store.getFavoritesPaged(XtreamMediaType.SERIES, 0, 10).isEmpty())

            assertEquals(
                listOf("xtream_live_101", "xtream_live_103"),
                store.getRecentsPaged(XtreamMediaType.LIVE, 0, 10).map { it.id },
            )
            assertEquals(
                listOf("xtream_series_801"),
                store.getRecentsPaged(XtreamMediaType.SERIES, 0, 10).map { it.id },
            )
        }
    }

    @Test
    fun streamFailoverAndCredentialRedaction_enforceSecurityAndBackupFallback() {
        val creds = StoredIptvCredentials(
            xtreamServerUrl = "https://tv.example.com",
            xtreamUsername = "secret_alice",
            xtreamPassword = "ultra_secret_password_999",
        )
        val summary = creds.redactedSummary()
        assertFalse("Summary must never leak username", summary.contains("secret_alice"))
        assertFalse("Summary must never leak password", summary.contains("ultra_secret_password_999"))
        assertTrue(summary.contains("[ENCRYPTED]"))

        // Failover coordinator rejects unsafe backup URLs and switches cleanly to safe backup after primary retries
        val coordinator = StreamFailoverCoordinator(
            primaryUrl = "https://primary.example.com/live/1.m3u8",
            backupUrls = listOf(
                "javascript:alert(1)",
                "file:///etc/passwd",
                "data:text/html,boom",
                "https://backup.example.com/live/1.ts",
            ),
            baseDelayMs = 1_000L,
            maxDelayMs = 4_000L,
            maxAttemptsPerUrl = 2,
        )
        assertEquals(2, coordinator.candidates.size)

        val r1 = coordinator.onStreamError("IO_NETWORK_CONNECTION_FAILED")
        assertTrue(r1 is FailoverAction.RetryCurrent && r1.delayMs == 1_000L)
        val r2 = coordinator.onStreamError("IO_NETWORK_CONNECTION_FAILED")
        assertTrue(r2 is FailoverAction.RetryCurrent && r2.delayMs == 2_000L)
        val sw = coordinator.onStreamError("IO_NETWORK_CONNECTION_FAILED")
        assertTrue(sw is FailoverAction.SwitchToBackup && sw.backupUrl == "https://backup.example.com/live/1.ts")
        assertTrue(coordinator.onStreamError("HTTP_404") is FailoverAction.RetryCurrent)
        assertTrue(coordinator.onStreamError("HTTP_404") is FailoverAction.RetryCurrent)
        assertTrue(coordinator.onStreamError("HTTP_404") is FailoverAction.Exhausted)
    }
}
