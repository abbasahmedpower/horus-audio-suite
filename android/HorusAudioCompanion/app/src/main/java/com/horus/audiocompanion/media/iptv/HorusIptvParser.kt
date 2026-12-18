package com.horus.audiocompanion.media.iptv

import kotlinx.coroutines.ensureActive
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.TimeZone
import kotlin.coroutines.coroutineContext

enum class PlaylistFormat {
    M3U,
    M3U8,
    M3U_PLUS,
    ENIGMA2,
    MEDIASTAR,
    PLAIN_LIST,
}

data class PlaylistParseResult(
    val format: PlaylistFormat,
    val channels: List<HorusIptvChannel>,
    val epgUrls: List<String> = emptyList(),
)

data class HorusIptvChannel(
    val id: String,
    val name: String,
    val streamUrl: String,
    val groupTitle: String = "Uncategorized",
    val tvgLogo: String? = null,
    val tvgId: String? = null,
    val tvgName: String? = null,
    val isFavorite: Boolean = false,
    val httpUserAgent: String? = null,
    val httpReferrer: String? = null,
)

data class HorusEpgProgram(
    val channelTvgId: String,
    val title: String,
    val startEpochSec: Long,
    val stopEpochSec: Long,
)

data class HorusEpgNowNext(
    val current: HorusEpgProgram? = null,
    val next: HorusEpgProgram? = null,
)

enum class IptvStreamConnectionState {
    IDLE,
    CONNECTING,
    PLAYING,
    RECONNECTING,
    FAILED,
}

class StreamReconnectBackoff(
    private val baseDelayMs: Long = 1_000L,
    private val maxDelayMs: Long = 16_000L,
    val maxAttempts: Int = 5,
) {
    var attempts: Int = 0
        private set
    var state: IptvStreamConnectionState = IptvStreamConnectionState.IDLE
        private set

    fun markConnecting() {
        state = IptvStreamConnectionState.CONNECTING
    }

    fun markConnected() {
        attempts = 0
        state = IptvStreamConnectionState.PLAYING
    }

    fun onDisconnect(): Long? {
        if (attempts >= maxAttempts) {
            state = IptvStreamConnectionState.FAILED
            return null
        }
        attempts += 1
        val shift = (attempts - 1).coerceAtMost(10)
        val delay = (baseDelayMs * (1L shl shift)).coerceAtMost(maxDelayMs)
        state = IptvStreamConnectionState.RECONNECTING
        return delay
    }

    fun reset() {
        attempts = 0
        state = IptvStreamConnectionState.IDLE
    }
}

object XtreamOriginNormalizer {
    fun parsePort(portRaw: String?): Result<Int?> {
        val trimmed = portRaw?.trim().orEmpty()
        if (trimmed.isEmpty()) return Result.success(null)
        val parsed = trimmed.toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("Invalid port '$trimmed': must be 1..65535"))
        if (parsed !in 1..65535) {
            return Result.failure(IllegalArgumentException("Port $parsed out of range (1..65535)"))
        }
        return Result.success(parsed)
    }

    fun normalize(
        hostInput: String,
        portInput: String? = null,
        defaultScheme: String = "https",
    ): Result<String> {
        val raw = hostInput.trim()
        if (raw.isEmpty()) return Result.failure(IllegalArgumentException("Server host is required"))
        if (raw.any { it.code <= 0x20 || it.code == 0x7F }) {
            return Result.failure(IllegalArgumentException("Server host contains whitespace or control characters"))
        }
        val explicitPort = parsePort(portInput).getOrElse { return Result.failure(it) }
        val schemeLower = when {
            raw.startsWith("https://", ignoreCase = true) -> "https"
            raw.startsWith("http://", ignoreCase = true) -> "http"
            raw.contains("://") -> return Result.failure(IllegalArgumentException("Only http:// or https:// schemes are supported"))
            else -> if (defaultScheme.equals("http", ignoreCase = true)) "http" else "https"
        }
        val afterScheme = if (raw.contains("://")) raw.substringAfter("://") else raw
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.contains('@')) {
            return Result.failure(IllegalArgumentException("Embedded userinfo in host is not allowed"))
        }
        val pathIdx = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
        val suffix = if (pathIdx >= 0) afterScheme.substring(pathIdx).trimEnd('/') else ""

        val parsedHost: String
        val embeddedPort: Int?
        if (authority.startsWith("[")) {
            val closeIdx = authority.indexOf(']')
            if (closeIdx <= 1) return Result.failure(IllegalArgumentException("Malformed IPv6 authority"))
            parsedHost = authority.substring(0, closeIdx + 1)
            val rest = authority.substring(closeIdx + 1)
            embeddedPort = when {
                rest.isEmpty() -> null
                rest.startsWith(":") -> parsePort(rest.substring(1)).getOrElse { return Result.failure(it) }
                else -> return Result.failure(IllegalArgumentException("Malformed IPv6 port suffix"))
            }
        } else {
            val colonIdx = authority.indexOf(':')
            if (colonIdx >= 0) {
                if (authority.indexOf(':', colonIdx + 1) >= 0) {
                    return Result.failure(IllegalArgumentException("IPv6 addresses must be enclosed in brackets [...]"))
                }
                parsedHost = authority.substring(0, colonIdx)
                embeddedPort = parsePort(authority.substring(colonIdx + 1)).getOrElse { return Result.failure(it) }
            } else {
                parsedHost = authority
                embeddedPort = null
            }
        }
        if (parsedHost.isEmpty() || parsedHost == "." || parsedHost == "..") {
            return Result.failure(IllegalArgumentException("Invalid server hostname"))
        }
        val finalPort = when {
            embeddedPort != null && explicitPort != null && embeddedPort != explicitPort ->
                return Result.failure(IllegalArgumentException("Conflicting ports: host has :$embeddedPort but Port field has :$explicitPort"))
            embeddedPort != null -> embeddedPort
            else -> explicitPort
        }
        val portPart = finalPort?.let { ":$it" }.orEmpty()
        return Result.success("$schemeLower://$parsedHost$portPart$suffix")
    }
}

data class HorusXtreamConfig(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val port: String = "",
    val defaultScheme: String = "https",
) {
    fun normalizedOrigin(): Result<String> = XtreamOriginNormalizer.normalize(serverUrl, port, defaultScheme)

    fun toM3uUrl(): String? {
        val base = normalizedOrigin().getOrNull()?.trimEnd('/') ?: return null
        val user = username.trim()
        val pass = password.trim()
        if (base.isEmpty() || user.isEmpty() || pass.isEmpty()) return null
        if (!HorusIptvParser.isSafeStreamUrl(base)) return null
        val encUser = URLEncoder.encode(user, StandardCharsets.UTF_8.name())
        val encPass = URLEncoder.encode(pass, StandardCharsets.UTF_8.name())
        return "$base/get.php?username=$encUser&password=$encPass&type=m3u_plus&output=ts"
    }
}

/**
 * Clean-room HORUS M3U/M3U8 parser, lightweight XMLTV EPG parser,
 * and Unicode-safe Arabic/English search engine (mirrors Rust `horus_iptv.rs`).
 * Zero default/pirate channels.
 */
object HorusIptvParser {
    private val attrRegex = Regex("""([a-zA-Z0-9_-]+)="([^"]*)"""")
    private val xmlProgrammeRegex = Regex(
        """<programme\b([^>]*)>(.*?)</programme>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val xmlTitleRegex = Regex(
        """<title\b[^>]*>(.*?)</title>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    const val MAX_CHANNELS = 50_000
    const val MAX_PLAYLIST_BYTES = 16 * 1024 * 1024
    const val MAX_PLAYLIST_LINES = 200_000
    const val MAX_EPG_BYTES = 16 * 1024 * 1024
    const val MAX_EPG_PROGRAMS = 100_000

    fun isSafeStreamUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) return false
        if (trimmed.any { it.code <= 0x20 || it.code == 0x7F }) return false
        val rest = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring(7)
            else -> return false
        }
        val hostPort = rest.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        if (hostPort.startsWith("[")) {
            val closeIdx = hostPort.indexOf(']')
            if (closeIdx <= 1) return false
            val portSuffix = hostPort.substring(closeIdx + 1)
            if (portSuffix.isNotEmpty()) {
                if (!portSuffix.startsWith(":")) return false
                val p = portSuffix.substring(1).toIntOrNull() ?: return false
                if (p !in 1..65535) return false
            }
            return true
        }
        val colonIdx = hostPort.indexOf(':')
        val host = if (colonIdx >= 0) {
            val p = hostPort.substring(colonIdx + 1).toIntOrNull() ?: return false
            if (p !in 1..65535) return false
            hostPort.substring(0, colonIdx)
        } else {
            hostPort
        }
        return host.isNotEmpty() && host != "." && host != ".."
    }

    /**
     * Unicode-safe Arabic & English query normalization:
     * delegates to shared [com.horus.audiocompanion.data.HorusTextNormalizer].
     */
    fun normalizeSearchText(input: String): String =
        com.horus.audiocompanion.data.HorusTextNormalizer.normalize(input)

    private fun extractDisplayTitle(extinfLine: String): String? {
        var inQuotes = false
        var lastComma = -1
        for (i in extinfLine.indices) {
            when (extinfLine[i]) {
                '"' -> inQuotes = !inQuotes
                ',' -> if (!inQuotes) lastComma = i
            }
        }
        if (lastComma < 0 || lastComma + 1 >= extinfLine.length) return null
        return extinfLine.substring(lastComma + 1).trim().takeIf { it.isNotEmpty() }
    }

    fun parseM3uSync(rawText: String): List<HorusIptvChannel> {
        if (rawText.isBlank() || rawText.length > MAX_PLAYLIST_BYTES) return emptyList()
        return runCatching { parseUniversalSync(rawText).channels }.getOrDefault(emptyList())
    }

    suspend fun parseM3uCancellable(
        rawText: String,
        onProgress: (parsedCount: Int) -> Unit = {},
    ): List<HorusIptvChannel> {
        if (rawText.isBlank() || rawText.length > MAX_PLAYLIST_BYTES) {
            onProgress(0)
            return emptyList()
        }
        return runCatching { parseUniversalCancellable(rawText, onProgress).channels }
            .getOrElse {
                onProgress(0)
                emptyList()
            }
    }

    /**
     * Strict UTF-8 (with BOM strip) -> Windows-1256 Arabic fallback -> binary rejection.
     */
    fun decodePlaylistBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) throw IllegalArgumentException("Unsupported IPTV playlist format: empty file")
        if (bytes.size > MAX_PLAYLIST_BYTES) {
            throw IllegalArgumentException("Playlist exceeds maximum size of ${MAX_PLAYLIST_BYTES / (1024 * 1024)} MB")
        }
        // Reject common binary signatures (ELF, ZIP/APK, PNG, PE/MZ, PDF, GZIP)
        if (bytes.size >= 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            val isBinaryMagic = (b0 == 0x7F && b1 == 0x45 && b2 == 0x4C && b3 == 0x46) ||
                (b0 == 0x50 && b1 == 0x4B && b2 == 0x03 && b3 == 0x04) ||
                (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) ||
                (b0 == 0x4D && b1 == 0x5A) ||
                (b0 == 0x25 && b1 == 0x50 && b2 == 0x44 && b3 == 0x46) ||
                (b0 == 0x1F && b1 == 0x8B)
            if (isBinaryMagic) throw IllegalArgumentException("Unsupported IPTV playlist format: binary file")
        }
        var nulCount = 0
        val sampleLimit = minOf(bytes.size, 8192)
        for (i in 0 until sampleLimit) {
            if (bytes[i].toInt() == 0) nulCount++
        }
        if (nulCount > 0) throw IllegalArgumentException("Unsupported IPTV playlist format: binary content")

        val hasUtf8Bom = bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        val offset = if (hasUtf8Bom) 3 else 0
        val len = bytes.size - offset

        return try {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes, offset, len)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, offset, len, Charset.forName("windows-1256"))
        }
    }

    private fun decodePercentUrlPreservePlus(encoded: String): String {
        val sb = StringBuilder(encoded.length)
        var i = 0
        while (i < encoded.length) {
            val ch = encoded[i]
            if (ch == '%' && i + 2 < encoded.length) {
                val hi = Character.digit(encoded[i + 1], 16)
                val lo = Character.digit(encoded[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    sb.append(((hi shl 4) or lo).toChar())
                    i += 3
                    continue
                }
            }
            sb.append(ch)
            i++
        }
        return sb.toString()
    }

    private fun extractEpgUrls(headerLine: String): List<String> {
        val urls = LinkedHashSet<String>()
        attrRegex.findAll(headerLine).forEach { m ->
            val key = m.groupValues[1].lowercase()
            if (key == "url-tvg" || key == "x-tvg-url") {
                m.groupValues[2].split(',').forEach { raw ->
                    val u = raw.trim()
                    if (isSafeStreamUrl(u)) urls.add(u)
                }
            }
        }
        return urls.toList()
    }

    fun parseUniversalSync(rawText: String): PlaylistParseResult {
        if (rawText.isBlank() || rawText.length > MAX_PLAYLIST_BYTES) {
            throw IllegalArgumentException("Unsupported IPTV playlist format")
        }
        val content = rawText.removePrefix("\uFEFF")
        val lines = content.lineSequence().take(MAX_PLAYLIST_LINES).map { it.trim() }.toList()
        return parseUniversalLines(lines, ctx = null, onProgress = {})
    }

    suspend fun parseUniversalCancellable(
        rawText: String,
        onProgress: (parsedCount: Int) -> Unit = {},
    ): PlaylistParseResult {
        if (rawText.isBlank() || rawText.length > MAX_PLAYLIST_BYTES) {
            throw IllegalArgumentException("Unsupported IPTV playlist format")
        }
        val content = rawText.removePrefix("\uFEFF")
        val lines = content.split('\n').take(MAX_PLAYLIST_LINES).map { it.trim() }
        return parseUniversalLines(lines, ctx = coroutineContext, onProgress = onProgress)
    }

    private fun parseUniversalLines(
        lines: List<String>,
        ctx: kotlin.coroutines.CoroutineContext?,
        onProgress: (Int) -> Unit,
    ): PlaylistParseResult {
        val hasService = lines.any { it.startsWith("#SERVICE ", ignoreCase = true) }
        val hasExtM3u = lines.any {
            it.startsWith("#EXTM3U", ignoreCase = true) ||
                it.startsWith("#EXTINF:", ignoreCase = true) ||
                it.startsWith("#EXTVLCOPT:", ignoreCase = true) ||
                it.startsWith("#EXTGRP:", ignoreCase = true)
        }
        val hasMediaStar = !hasService && !hasExtM3u && lines.any { it.startsWith("I:", ignoreCase = true) }

        val result = ArrayList<HorusIptvChannel>()
        val seenUrls = HashSet<String>()
        val epgUrls = LinkedHashSet<String>()

        if (hasService) {
            var pendingUrl: String? = null
            var pendingName: String? = null
            var currentGroup = "Enigma2"
            for (i in lines.indices) {
                if (i % 128 == 0) ctx?.ensureActive()
                if (result.size >= MAX_CHANNELS) break
                val line = lines[i]
                if (line.isEmpty()) continue
                if (line.startsWith("#NAME ", ignoreCase = true)) {
                    currentGroup = line.substring(6).trim().takeIf { it.isNotEmpty() } ?: currentGroup
                } else if (line.startsWith("#SERVICE ", ignoreCase = true)) {
                    if (pendingUrl != null && seenUrls.add(pendingUrl)) {
                        val idx = result.size + 1
                        result += HorusIptvChannel("e2_$idx", pendingName ?: "Channel $idx", pendingUrl, currentGroup)
                    }
                    pendingUrl = null
                    pendingName = null
                    val payload = line.substring(9).trim()
                    val parts = payload.split(':')
                    if (parts.size >= 11) {
                        val rawUrl = decodePercentUrlPreservePlus(parts[10].trim())
                        if (isSafeStreamUrl(rawUrl)) {
                            pendingUrl = rawUrl
                            pendingName = parts.getOrNull(11)?.trim()?.takeIf { it.isNotEmpty() }
                        }
                    }
                } else if (line.startsWith("#DESCRIPTION ", ignoreCase = true)) {
                    val desc = line.substring(13).trim()
                    if (pendingUrl != null && desc.isNotEmpty()) {
                        if (seenUrls.add(pendingUrl)) {
                            val idx = result.size + 1
                            result += HorusIptvChannel("e2_$idx", desc, pendingUrl, currentGroup)
                        }
                        pendingUrl = null
                        pendingName = null
                    }
                }
            }
            if (pendingUrl != null && seenUrls.add(pendingUrl) && result.size < MAX_CHANNELS) {
                val idx = result.size + 1
                result += HorusIptvChannel("e2_$idx", pendingName ?: "Channel $idx", pendingUrl, currentGroup)
            }
            if (result.isEmpty()) throw IllegalArgumentException("Unsupported IPTV playlist format")
            onProgress(result.size)
            return PlaylistParseResult(PlaylistFormat.ENIGMA2, result, emptyList())
        }

        var isM3uPlus = false
        var isM3u8 = false
        var pendingName: String? = null
        var pendingTvgName: String? = null
        var pendingGroup = "Uncategorized"
        var pendingLogo: String? = null
        var pendingTvgId: String? = null
        var pendingUa: String? = null
        var pendingRef: String? = null

        for (i in lines.indices) {
            if (i % 128 == 0) ctx?.ensureActive()
            if (result.size >= MAX_CHANNELS) break
            val line = lines[i]
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTM3U", ignoreCase = true) -> {
                    val extracted = extractEpgUrls(line)
                    if (extracted.isNotEmpty()) {
                        epgUrls.addAll(extracted)
                        isM3uPlus = true
                    }
                    if (line.contains("tvg-", ignoreCase = true) || line.contains("catchup", ignoreCase = true)) {
                        isM3uPlus = true
                    }
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val attrs = mutableMapOf<String, String>()
                    attrRegex.findAll(line).forEach { m ->
                        attrs[m.groupValues[1].lowercase()] = m.groupValues[2].trim()
                    }
                    if (attrs.keys.any { it.startsWith("tvg-") || it == "group-title" || it.startsWith("catchup") }) {
                        isM3uPlus = true
                    }
                    if (attrs.containsKey("group-title")) {
                        pendingGroup = attrs["group-title"]?.takeIf { it.isNotBlank() } ?: pendingGroup
                    }
                    pendingLogo = attrs["tvg-logo"]?.takeIf { isSafeStreamUrl(it) }
                    pendingTvgId = attrs["tvg-id"]?.takeIf { it.isNotBlank() }
                    pendingTvgName = attrs["tvg-name"]?.takeIf { it.isNotBlank() }
                    pendingName = extractDisplayTitle(line) ?: pendingTvgName ?: "Channel ${result.size + 1}"
                }
                line.startsWith("#EXTGRP:", ignoreCase = true) -> {
                    isM3uPlus = true
                    pendingGroup = line.substring(8).trim().takeIf { it.isNotBlank() } ?: "Uncategorized"
                }
                line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                    isM3uPlus = true
                    val opt = line.substring(11).trim()
                    when {
                        opt.startsWith("http-user-agent=", ignoreCase = true) ->
                            pendingUa = IptvPlaybackPolicy.sanitizeHeaderValue(opt.substring(16))
                        opt.startsWith("http-referrer=", ignoreCase = true) ->
                            pendingRef = IptvPlaybackPolicy.sanitizeHeaderValue(opt.substring(14))
                    }
                }
                line.startsWith("#KODIPROP:", ignoreCase = true) -> {
                    isM3uPlus = true
                    // Treated strictly as inert metadata; never executes commands
                }
                line.startsWith("I:", ignoreCase = true) && !hasExtM3u -> {
                    val body = line.substring(2).trim()
                    val pipeParts = body.split('|', limit = 2)
                    val spaceParts = body.split(Regex("""\s+"""), limit = 2)
                    val (urlCandidate, nameCandidate) = when {
                        pipeParts.size == 2 && isSafeStreamUrl(pipeParts[0].trim()) -> pipeParts[0].trim() to pipeParts[1].trim()
                        spaceParts.size == 2 && isSafeStreamUrl(spaceParts[0].trim()) -> spaceParts[0].trim() to spaceParts[1].trim()
                        isSafeStreamUrl(body) -> body to "Channel ${result.size + 1}"
                        else -> "" to ""
                    }
                    if (isSafeStreamUrl(urlCandidate) && seenUrls.add(urlCandidate)) {
                        val idx = result.size + 1
                        result += HorusIptvChannel("ms_$idx", nameCandidate.ifBlank { "Channel $idx" }, urlCandidate, "MediaStar")
                    }
                }
                !line.startsWith("#") -> {
                    var urlCandidate = line
                    var fallbackName = pendingName
                    if (!isSafeStreamUrl(urlCandidate)) {
                        val commaIdx = line.lastIndexOf(',')
                        if (commaIdx in 1 until line.length - 1) {
                            val afterComma = line.substring(commaIdx + 1).trim()
                            if (isSafeStreamUrl(afterComma)) {
                                fallbackName = line.substring(0, commaIdx).trim()
                                urlCandidate = afterComma
                            }
                        } else {
                            val wsIdx = line.lastIndexOf(' ')
                            if (wsIdx in 1 until line.length - 1) {
                                val afterWs = line.substring(wsIdx + 1).trim()
                                if (isSafeStreamUrl(afterWs)) {
                                    fallbackName = line.substring(0, wsIdx).trim()
                                    urlCandidate = afterWs
                                }
                            }
                        }
                    }
                    if (isSafeStreamUrl(urlCandidate) && seenUrls.add(urlCandidate)) {
                        if (urlCandidate.contains(".m3u8", ignoreCase = true)) isM3u8 = true
                        val idx = result.size + 1
                        result += HorusIptvChannel(
                            id = "${pendingTvgId ?: "ch"}_$idx",
                            name = fallbackName?.takeIf { it.isNotBlank() } ?: "Stream $idx",
                            streamUrl = urlCandidate,
                            groupTitle = pendingGroup,
                            tvgLogo = pendingLogo,
                            tvgId = pendingTvgId,
                            tvgName = pendingTvgName,
                            httpUserAgent = pendingUa,
                            httpReferrer = pendingRef,
                        )
                        if (ctx != null && result.size % 50 == 0) onProgress(result.size)
                    }
                    pendingName = null
                    pendingTvgName = null
                    pendingGroup = "Uncategorized"
                    pendingLogo = null
                    pendingTvgId = null
                    pendingUa = null
                    pendingRef = null
                }
            }
        }
        if (result.isEmpty()) throw IllegalArgumentException("Unsupported IPTV playlist format")
        onProgress(result.size)
        val format = when {
            hasMediaStar -> PlaylistFormat.MEDIASTAR
            isM3uPlus -> PlaylistFormat.M3U_PLUS
            isM3u8 -> PlaylistFormat.M3U8
            hasExtM3u -> PlaylistFormat.M3U
            else -> PlaylistFormat.PLAIN_LIST
        }
        return PlaylistParseResult(format, result, epgUrls.toList())
    }

    fun filterChannels(
        channels: List<HorusIptvChannel>,
        category: String?,
        query: String,
        favoritesOnly: Boolean,
    ): List<HorusIptvChannel> {
        val normQuery = normalizeSearchText(query)
        return channels.filter { ch ->
            (!favoritesOnly || ch.isFavorite) &&
                (category.isNullOrBlank() || category == "All" || ch.groupTitle == category) &&
                (
                    normQuery.isEmpty() ||
                        normalizeSearchText(ch.name).contains(normQuery) ||
                        normalizeSearchText(ch.groupTitle).contains(normQuery) ||
                        (ch.tvgName != null && normalizeSearchText(ch.tvgName).contains(normQuery))
                    )
        }
    }

    fun parseXmltvTimestampUtc(raw: String): Long? {
        val s = raw.trim()
        if (s.length < 14) return null
        val year = s.substring(0, 4).toIntOrNull() ?: return null
        val month = s.substring(4, 6).toIntOrNull() ?: return null
        val day = s.substring(6, 8).toIntOrNull() ?: return null
        val hour = s.substring(8, 10).toIntOrNull() ?: return null
        val minute = s.substring(10, 12).toIntOrNull() ?: return null
        val second = s.substring(12, 14).toIntOrNull() ?: return null
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..60) {
            return null
        }
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month - 1, day, hour, minute, second)
        }
        var epochSec = cal.timeInMillis / 1000L
        val tz = s.substring(14).trim()
        if (tz.length >= 5 && (tz[0] == '+' || tz[0] == '-')) {
            val sign = if (tz[0] == '+') 1L else -1L
            val tzH = tz.substring(1, 3).toLongOrNull()
            val tzM = tz.substring(3, 5).toLongOrNull()
            if (tzH != null && tzM != null) {
                epochSec -= sign * (tzH * 3600L + tzM * 60L)
            }
        }
        return epochSec
    }

    fun parseXmltvEpg(rawXml: String): List<HorusEpgProgram> {
        if (rawXml.isBlank() || rawXml.length > MAX_EPG_BYTES) return emptyList()
        val programs = ArrayList<HorusEpgProgram>()
        for (match in xmlProgrammeRegex.findAll(rawXml)) {
            if (programs.size >= MAX_EPG_PROGRAMS) break
            val header = match.groupValues[1]
            val body = match.groupValues[2]
            val attrs = mutableMapOf<String, String>()
            attrRegex.findAll(header).forEach { m -> attrs[m.groupValues[1].lowercase()] = m.groupValues[2].trim() }
            val channelId = attrs["channel"]?.takeIf { it.isNotBlank() } ?: continue
            val startSec = attrs["start"]?.let(::parseXmltvTimestampUtc) ?: continue
            val stopSec = attrs["stop"]?.let(::parseXmltvTimestampUtc) ?: continue
            if (stopSec <= startSec) continue
            val rawTitle = xmlTitleRegex.find(body)?.groupValues?.get(1)?.trim() ?: continue
            val title = rawTitle
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
            if (title.isEmpty()) continue
            programs += HorusEpgProgram(channelId, title, startSec, stopSec)
        }
        return programs.sortedBy { it.startEpochSec }
    }

    fun findCurrentAndNextProgram(
        programs: List<HorusEpgProgram>,
        tvgId: String?,
        nowEpochSec: Long,
    ): HorusEpgNowNext {
        if (tvgId.isNullOrBlank()) return HorusEpgNowNext()
        var current: HorusEpgProgram? = null
        var next: HorusEpgProgram? = null
        for (p in programs) {
            if (p.channelTvgId != tvgId) continue
            if (nowEpochSec in p.startEpochSec until p.stopEpochSec) {
                current = p
            } else if (p.startEpochSec >= nowEpochSec && (next == null || p.startEpochSec < next.startEpochSec)) {
                next = p
            }
        }
        return HorusEpgNowNext(current = current, next = next)
    }
}
