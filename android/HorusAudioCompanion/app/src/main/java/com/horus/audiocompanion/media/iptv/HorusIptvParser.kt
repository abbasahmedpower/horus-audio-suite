package com.horus.audiocompanion.media.iptv

import kotlinx.coroutines.ensureActive
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.TimeZone
import kotlin.coroutines.coroutineContext

data class HorusIptvChannel(
    val id: String,
    val name: String,
    val streamUrl: String,
    val groupTitle: String = "Uncategorized",
    val tvgLogo: String? = null,
    val tvgId: String? = null,
    val tvgName: String? = null,
    val isFavorite: Boolean = false,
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
        val content = rawText.removePrefix("\uFEFF")
        val lines = content.lineSequence().iterator()
        val result = ArrayList<HorusIptvChannel>()
        val seenUrls = HashSet<String>()
        var lineCount = 0
        var pendingName: String? = null
        var pendingTvgName: String? = null
        var pendingGroup = "Uncategorized"
        var pendingLogo: String? = null
        var pendingTvgId: String? = null

        while (lines.hasNext() && lineCount < MAX_PLAYLIST_LINES && result.size < MAX_CHANNELS) {
            lineCount++
            val line = lines.next().trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val attrs = mutableMapOf<String, String>()
                attrRegex.findAll(line).forEach { m ->
                    attrs[m.groupValues[1].lowercase()] = m.groupValues[2].trim()
                }
                pendingGroup = attrs["group-title"]?.takeIf { it.isNotBlank() } ?: "Uncategorized"
                pendingLogo = attrs["tvg-logo"]?.takeIf { isSafeStreamUrl(it) }
                pendingTvgId = attrs["tvg-id"]?.takeIf { it.isNotBlank() }
                pendingTvgName = attrs["tvg-name"]?.takeIf { it.isNotBlank() }
                pendingName = extractDisplayTitle(line) ?: pendingTvgName ?: "Channel ${result.size + 1}"
            } else if (!line.startsWith("#")) {
                if (isSafeStreamUrl(line) && seenUrls.add(line)) {
                    val idx = result.size + 1
                    val name = pendingName?.takeIf { it.isNotBlank() } ?: "Stream $idx"
                    result += HorusIptvChannel(
                        id = "${pendingTvgId ?: "ch"}_$idx",
                        name = name,
                        streamUrl = line,
                        groupTitle = pendingGroup,
                        tvgLogo = pendingLogo,
                        tvgId = pendingTvgId,
                        tvgName = pendingTvgName,
                    )
                }
                pendingName = null
                pendingTvgName = null
                pendingGroup = "Uncategorized"
                pendingLogo = null
                pendingTvgId = null
            }
        }
        return result
    }

    suspend fun parseM3uCancellable(
        rawText: String,
        onProgress: (parsedCount: Int) -> Unit = {},
    ): List<HorusIptvChannel> {
        if (rawText.isBlank() || rawText.length > MAX_PLAYLIST_BYTES) return emptyList()
        val content = rawText.removePrefix("\uFEFF")
        val lines = content.split('\n')
        val result = ArrayList<HorusIptvChannel>()
        val seenUrls = HashSet<String>()
        var pendingName: String? = null
        var pendingTvgName: String? = null
        var pendingGroup = "Uncategorized"
        var pendingLogo: String? = null
        var pendingTvgId: String? = null

        val limit = minOf(lines.size, MAX_PLAYLIST_LINES)
        for (i in 0 until limit) {
            if (i % 128 == 0) coroutineContext.ensureActive()
            if (result.size >= MAX_CHANNELS) break
            val line = lines[i].trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val attrs = mutableMapOf<String, String>()
                attrRegex.findAll(line).forEach { m ->
                    attrs[m.groupValues[1].lowercase()] = m.groupValues[2].trim()
                }
                pendingGroup = attrs["group-title"]?.takeIf { it.isNotBlank() } ?: "Uncategorized"
                pendingLogo = attrs["tvg-logo"]?.takeIf { isSafeStreamUrl(it) }
                pendingTvgId = attrs["tvg-id"]?.takeIf { it.isNotBlank() }
                pendingTvgName = attrs["tvg-name"]?.takeIf { it.isNotBlank() }
                pendingName = extractDisplayTitle(line) ?: pendingTvgName ?: "Channel ${result.size + 1}"
            } else if (!line.startsWith("#")) {
                if (isSafeStreamUrl(line) && seenUrls.add(line)) {
                    val idx = result.size + 1
                    result += HorusIptvChannel(
                        id = "${pendingTvgId ?: "ch"}_$idx",
                        name = pendingName?.takeIf { it.isNotBlank() } ?: "Stream $idx",
                        streamUrl = line,
                        groupTitle = pendingGroup,
                        tvgLogo = pendingLogo,
                        tvgId = pendingTvgId,
                        tvgName = pendingTvgName,
                    )
                    if (result.size % 50 == 0) onProgress(result.size)
                }
                pendingName = null
                pendingTvgName = null
                pendingGroup = "Uncategorized"
                pendingLogo = null
                pendingTvgId = null
            }
        }
        onProgress(result.size)
        return result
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
