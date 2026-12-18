package com.horus.audiocompanion.media.iptv

import com.horus.audiocompanion.engine.HorusLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64

enum class XtreamMediaType {
    LIVE,
    VOD,
    SERIES,
}

data class XtreamCategory(
    val mediaType: XtreamMediaType,
    val categoryId: String,
    val categoryName: String,
)

data class XtreamStreamItem(
    val id: String,
    val streamId: String,
    val mediaType: XtreamMediaType,
    val categoryId: String,
    val title: String,
    val streamUrl: String,
    val backupStreamUrl: String? = null,
    val logoUrl: String? = null,
    val tvgId: String? = null,
    val containerExtension: String? = null,
    val isFavorite: Boolean = false,
    val lastWatchedEpochMs: Long = 0L,
)

data class XtreamShortEpgEntry(
    val streamId: String,
    val title: String,
    val description: String,
    val startEpochSec: Long,
    val stopEpochSec: Long,
)

/**
 * Pure-Kotlin RFC-8259 JSON parser (zero Android org.json stub issues on JVM unit tests).
 */
internal object HorusMiniJson {
    fun parse(input: String): Any? {
        val parser = Parser(input)
        val result = parser.parseValue()
        parser.skipWhitespace()
        return result
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) return null
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> if (src.startsWith("true", pos)) { pos += 4; true } else null
                'f' -> if (src.startsWith("false", pos)) { pos += 5; false } else null
                'n' -> if (src.startsWith("null", pos)) { pos += 4; null } else null
                '-', in '0'..'9' -> parseNumber()
                else -> null
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = linkedMapOf<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (pos < src.length) {
                skipWhitespace()
                if (pos >= src.length || src[pos] != '"') break
                val key = parseString()
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') break
                pos++
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                } else if (pos < src.length && src[pos] == '}') {
                    pos++
                    break
                } else {
                    break
                }
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = mutableListOf<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (pos < src.length) {
                list.add(parseValue())
                skipWhitespace()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                } else if (pos < src.length && src[pos] == ']') {
                    pos++
                    break
                } else {
                    break
                }
            }
            return list
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                if (c == '"') break
                if (c == '\\' && pos < src.length) {
                    when (val esc = src[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> if (pos + 4 <= src.length) {
                            val hex = src.substring(pos, pos + 4)
                            pos += 4
                            hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && (src[pos].isDigit() || src[pos] in ".eE+-")) pos++
            val token = src.substring(start, pos)
            return token.toLongOrNull() ?: token.toDoubleOrNull() ?: 0L
        }
    }
}

/**
 * Clean-room Xtream Codes API client supporting all 7 required actions:
 * `get_live_categories`, `get_vod_categories`, `get_series_categories`,
 * `get_live_streams`, `get_vod_streams`, `get_series`, `get_short_epg`.
 *
 * Security invariants:
 * - Strictly validates server and stream URLs via [HorusIptvParser.isSafeStreamUrl] (rejects javascript:/file:/data:).
 * - Never logs username, password, or tokenized request URLs.
 */
class XtreamCodesClient(
    private val epgTtlMs: Long = 5L * 60L * 1000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val httpFetcher: suspend (url: String, userAgent: String) -> String = ::defaultHttpGet,
) {
    companion object {
        const val ACTION_LIVE_CATEGORIES = "get_live_categories"
        const val ACTION_VOD_CATEGORIES = "get_vod_categories"
        const val ACTION_SERIES_CATEGORIES = "get_series_categories"
        const val ACTION_LIVE_STREAMS = "get_live_streams"
        const val ACTION_VOD_STREAMS = "get_vod_streams"
        const val ACTION_SERIES = "get_series"
        const val ACTION_SHORT_EPG = "get_short_epg"

        private const val MAX_API_RESPONSE_BYTES = 16 * 1024 * 1024

        fun buildPlayerApiUrl(
            config: HorusXtreamConfig,
            action: String? = null,
            extraParams: Map<String, String> = emptyMap(),
        ): String? {
            val base = config.normalizedOrigin().getOrNull()?.trimEnd('/') ?: return null
            val user = config.username.trim()
            val pass = config.password
            if (base.isEmpty() || user.isEmpty() || pass.isEmpty()) return null
            if (!HorusIptvParser.isSafeStreamUrl(base)) return null
            val encUser = URLEncoder.encode(user, StandardCharsets.UTF_8.name())
            val encPass = URLEncoder.encode(pass, StandardCharsets.UTF_8.name())
            val sb = StringBuilder("$base/player_api.php?username=$encUser&password=$encPass")
            if (!action.isNullOrBlank()) {
                sb.append("&action=").append(URLEncoder.encode(action, StandardCharsets.UTF_8.name()))
            }
            extraParams.forEach { (k, v) ->
                sb.append('&')
                    .append(URLEncoder.encode(k, StandardCharsets.UTF_8.name()))
                    .append('=')
                    .append(URLEncoder.encode(v, StandardCharsets.UTF_8.name()))
            }
            return sb.toString()
        }

        private suspend fun defaultHttpGet(url: String, userAgent: String): String = withContext(Dispatchers.IO) {
            var currentUrl = url.trim()
            require(HorusIptvParser.isSafeStreamUrl(currentUrl)) { "Unsafe URL scheme rejected" }
            var hops = 0
            while (true) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", userAgent)
                }
                try {
                    val code = conn.responseCode
                    if (code in setOf(301, 302, 303, 307, 308)) {
                        if (hops >= 3) throw IllegalStateException("Too many Xtream API redirects")
                        val nextUrl = IptvNetworkHelper.resolveSafeRedirect(currentUrl, conn.getHeaderField("Location"))
                            ?: throw IllegalStateException("Unsafe or downgraded Xtream API redirect rejected")
                        currentUrl = nextUrl
                        hops++
                        continue
                    }
                    if (code !in 200..299) {
                        throw IllegalStateException("Xtream API returned HTTP $code")
                    }
                    return@withContext conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                        val chars = CharArray(8192)
                        val out = StringBuilder()
                        var total = 0
                        while (true) {
                            val n = reader.read(chars)
                            if (n < 0) break
                            total += n
                            if (total > MAX_API_RESPONSE_BYTES) {
                                throw IllegalStateException("Xtream API response exceeded 16 MB safety cap")
                            }
                            out.append(chars, 0, n)
                        }
                        out.toString()
                    }
                } catch (io: IOException) {
                    throw IOException(HorusLog.redactSecrets(io.message ?: io.javaClass.simpleName))
                } finally {
                    conn.disconnect()
                }
            }
            @Suppress("UNREACHABLE_CODE")
            ""
        }
    }

    private data class CachedEpg(val fetchedAtMs: Long, val entries: List<XtreamShortEpgEntry>)
    private val epgCache = linkedMapOf<String, CachedEpg>()

    suspend fun getLiveCategories(
        config: HorusXtreamConfig,
        userAgent: String = StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT,
    ): List<XtreamCategory> = fetchCategories(config, ACTION_LIVE_CATEGORIES, XtreamMediaType.LIVE, userAgent)

    suspend fun getVodCategories(
        config: HorusXtreamConfig,
        userAgent: String = StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT,
    ): List<XtreamCategory> = fetchCategories(config, ACTION_VOD_CATEGORIES, XtreamMediaType.VOD, userAgent)

    suspend fun getSeriesCategories(
        config: HorusXtreamConfig,
        userAgent: String = StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT,
    ): List<XtreamCategory> = fetchCategories(config, ACTION_SERIES_CATEGORIES, XtreamMediaType.SERIES, userAgent)

    private suspend fun fetchCategories(
        config: HorusXtreamConfig,
        action: String,
        type: XtreamMediaType,
        userAgent: String,
    ): List<XtreamCategory> {
        val url = buildPlayerApiUrl(config, action) ?: throw IllegalArgumentException("Invalid Xtream configuration")
        val raw = httpFetcher(url, userAgent)
        return parseCategoriesJson(raw, type)
    }

    suspend fun getLiveStreams(
        config: HorusXtreamConfig,
        categoryId: String? = null,
        userAgent: String = StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT,
    ): List<XtreamStreamItem> {
        val params = if (!categoryId.isNullOrBlank()) mapOf("category_id" to categoryId) else emptyMap()
        val url = buildPlayerApiUrl(config, ACTION_LIVE_STREAMS, params)
            ?: throw IllegalArgumentException("Invalid Xtream configuration")
        return parseLiveStreamsJson(httpFetcher(url, userAgent), config)
    }

    suspend fun getVodStreams(
        config: HorusXtreamConfig,
        categoryId: String? = null,
        userAgent: String = StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT,
    ): List<XtreamStreamItem> {
        val params = if (!categoryId.isNullOrBlank()) mapOf("category_id" to categoryId) else emptyMap()
        val url = buildPlayerApiUrl(config, ACTION_VOD_STREAMS, params)
            ?: throw IllegalArgumentException("Invalid Xtream configuration")
        return parseVodStreamsJson(httpFetcher(url, userAgent), config)
    }

    suspend fun getSeries(
        config: HorusXtreamConfig,
        categoryId: String? = null,
        userAgent: String = StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT,
    ): List<XtreamStreamItem> {
        val params = if (!categoryId.isNullOrBlank()) mapOf("category_id" to categoryId) else emptyMap()
        val url = buildPlayerApiUrl(config, ACTION_SERIES, params)
            ?: throw IllegalArgumentException("Invalid Xtream configuration")
        return parseSeriesJson(httpFetcher(url, userAgent), config)
    }

    /**
     * Fetches `get_short_epg` for a stream with an in-memory TTL cache (`epgTtlMs`).
     */
    suspend fun getShortEpg(
        config: HorusXtreamConfig,
        streamId: String,
        limit: Int = 4,
        userAgent: String = StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT,
    ): List<XtreamShortEpgEntry> {
        val cleanId = streamId.trim()
        if (cleanId.isEmpty()) return emptyList()
        val now = clockMs()
        synchronized(epgCache) {
            val cached = epgCache[cleanId]
            if (cached != null && (now - cached.fetchedAtMs) < epgTtlMs) {
                return cached.entries
            }
        }
        val url = buildPlayerApiUrl(
            config = config,
            action = ACTION_SHORT_EPG,
            extraParams = mapOf("stream_id" to cleanId, "limit" to limit.coerceIn(1, 20).toString()),
        ) ?: throw IllegalArgumentException("Invalid Xtream configuration")
        val entries = parseShortEpgJson(httpFetcher(url, userAgent), cleanId)
        synchronized(epgCache) {
            epgCache[cleanId] = CachedEpg(fetchedAtMs = clockMs(), entries = entries)
        }
        return entries
    }

    fun clearEpgCache() {
        synchronized(epgCache) { epgCache.clear() }
    }

    fun parseCategoriesJson(raw: String, mediaType: XtreamMediaType): List<XtreamCategory> {
        val arr = HorusMiniJson.parse(raw) as? List<*> ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val id = obj["category_id"]?.toString()?.trim().orEmpty()
            val name = obj["category_name"]?.toString()?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
            XtreamCategory(mediaType = mediaType, categoryId = id, categoryName = name)
        }
    }

    fun parseLiveStreamsJson(raw: String, config: HorusXtreamConfig): List<XtreamStreamItem> {
        val base = config.normalizedOrigin().getOrNull()?.trimEnd('/') ?: return emptyList()
        if (!HorusIptvParser.isSafeStreamUrl(base)) return emptyList()
        val arr = HorusMiniJson.parse(raw) as? List<*> ?: return emptyList()
        val user = URLEncoder.encode(config.username.trim(), StandardCharsets.UTF_8.name())
        val pass = URLEncoder.encode(config.password, StandardCharsets.UTF_8.name())
        return arr.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val sid = obj["stream_id"]?.toString()?.trim().orEmpty()
            val name = obj["name"]?.toString()?.trim().orEmpty()
            if (sid.isEmpty() || name.isEmpty()) return@mapNotNull null
            val primaryUrl = "$base/live/$user/$pass/$sid.m3u8"
            val backupUrl = "$base/live/$user/$pass/$sid.ts"
            if (!HorusIptvParser.isSafeStreamUrl(primaryUrl)) return@mapNotNull null
            val logo = obj["stream_icon"]?.toString()?.trim()?.takeIf { HorusIptvParser.isSafeStreamUrl(it) }
            val catId = obj["category_id"]?.toString()?.trim().orEmpty().ifEmpty { "0" }
            val epgId = obj["epg_channel_id"]?.toString()?.trim()?.ifEmpty { null }
            XtreamStreamItem(
                id = "xtream_live_$sid",
                streamId = sid,
                mediaType = XtreamMediaType.LIVE,
                categoryId = catId,
                title = name,
                streamUrl = primaryUrl,
                backupStreamUrl = backupUrl,
                logoUrl = logo,
                tvgId = epgId,
            )
        }
    }

    fun parseVodStreamsJson(raw: String, config: HorusXtreamConfig): List<XtreamStreamItem> {
        val base = config.normalizedOrigin().getOrNull()?.trimEnd('/') ?: return emptyList()
        if (!HorusIptvParser.isSafeStreamUrl(base)) return emptyList()
        val arr = HorusMiniJson.parse(raw) as? List<*> ?: return emptyList()
        val user = URLEncoder.encode(config.username.trim(), StandardCharsets.UTF_8.name())
        val pass = URLEncoder.encode(config.password, StandardCharsets.UTF_8.name())
        return arr.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val sid = obj["stream_id"]?.toString()?.trim().orEmpty()
            val name = obj["name"]?.toString()?.trim().orEmpty()
            if (sid.isEmpty() || name.isEmpty()) return@mapNotNull null
            val ext = obj["container_extension"]?.toString()?.trim()
                ?.filter { it.isLetterOrDigit() }
                ?.ifEmpty { "mp4" } ?: "mp4"
            val streamUrl = "$base/movie/$user/$pass/$sid.$ext"
            if (!HorusIptvParser.isSafeStreamUrl(streamUrl)) return@mapNotNull null
            val logo = obj["stream_icon"]?.toString()?.trim()?.takeIf { HorusIptvParser.isSafeStreamUrl(it) }
            val catId = obj["category_id"]?.toString()?.trim().orEmpty().ifEmpty { "0" }
            XtreamStreamItem(
                id = "xtream_vod_$sid",
                streamId = sid,
                mediaType = XtreamMediaType.VOD,
                categoryId = catId,
                title = name,
                streamUrl = streamUrl,
                logoUrl = logo,
                containerExtension = ext,
            )
        }
    }

    fun parseSeriesJson(raw: String, config: HorusXtreamConfig): List<XtreamStreamItem> {
        val base = config.normalizedOrigin().getOrNull()?.trimEnd('/') ?: return emptyList()
        if (!HorusIptvParser.isSafeStreamUrl(base)) return emptyList()
        val arr = HorusMiniJson.parse(raw) as? List<*> ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val sid = obj["series_id"]?.toString()?.trim().orEmpty()
            val name = obj["name"]?.toString()?.trim().orEmpty()
            if (sid.isEmpty() || name.isEmpty()) return@mapNotNull null
            val infoUrl = buildPlayerApiUrl(config, "get_series_info", mapOf("series_id" to sid)) ?: return@mapNotNull null
            val logo = obj["cover"]?.toString()?.trim()?.takeIf { HorusIptvParser.isSafeStreamUrl(it) }
            val catId = obj["category_id"]?.toString()?.trim().orEmpty().ifEmpty { "0" }
            XtreamStreamItem(
                id = "xtream_series_$sid",
                streamId = sid,
                mediaType = XtreamMediaType.SERIES,
                categoryId = catId,
                title = name,
                streamUrl = infoUrl,
                logoUrl = logo,
            )
        }
    }

    fun parseShortEpgJson(raw: String, streamId: String): List<XtreamShortEpgEntry> {
        val root = HorusMiniJson.parse(raw) as? Map<*, *> ?: return emptyList()
        val listings = root["epg_listings"] as? List<*> ?: return emptyList()
        return listings.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val rawTitle = obj["title"]?.toString()?.trim().orEmpty()
            val rawDesc = obj["description"]?.toString()?.trim().orEmpty()
            val title = decodeMaybeBase64(rawTitle)
            if (title.isEmpty()) return@mapNotNull null
            val desc = decodeMaybeBase64(rawDesc)
            val startSec = obj["start_timestamp"]?.toString()?.toLongOrNull() ?: 0L
            val stopSec = obj["stop_timestamp"]?.toString()?.toLongOrNull() ?: 0L
            XtreamShortEpgEntry(
                streamId = streamId,
                title = title,
                description = desc,
                startEpochSec = startSec,
                stopEpochSec = stopSec,
            )
        }
    }

    private fun decodeMaybeBase64(raw: String): String {
        if (raw.isEmpty()) return ""
        val decoded = runCatching {
            val bytes = Base64.getDecoder().decode(raw)
            val text = String(bytes, StandardCharsets.UTF_8).trim()
            // Only accept decoded text if it is valid printable UTF-8 (no replacement char)
            if (text.isNotEmpty() && !text.contains('\uFFFD') && text.none { it.code < 0x20 && it != '\n' && it != '\r' && it != '\t' }) {
                text
            } else {
                raw
            }
        }.getOrDefault(raw)
        return decoded
    }
}
