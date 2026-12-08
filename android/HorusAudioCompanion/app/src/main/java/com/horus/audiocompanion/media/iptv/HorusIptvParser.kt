package com.horus.audiocompanion.media.iptv

import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

data class HorusIptvChannel(
    val id: String,
    val name: String,
    val streamUrl: String,
    val groupTitle: String = "Uncategorized",
    val tvgLogo: String? = null,
    val tvgId: String? = null,
    val isFavorite: Boolean = false,
)

data class HorusXtreamConfig(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
) {
    fun toM3uUrl(): String? {
        val base = serverUrl.trim().trimEnd('/')
        val user = username.trim()
        val pass = password.trim()
        if (base.isEmpty() || user.isEmpty() || pass.isEmpty()) return null
        if (!base.startsWith("http://") && !base.startsWith("https://")) return null
        return "$base/get.php?username=$user&password=$pass&type=m3u_plus&output=ts"
    }
}

/**
 * Clean-room HORUS 9.0.0 M3U/M3U8 parser.
 * Zero default/pirate channels; supports progress reporting, cancellation, categories, search, and favorites.
 */
object HorusIptvParser {
    private val attrRegex = Regex("""([a-zA-Z0-9_-]+)="([^"]*)"""")
    const val MAX_CHANNELS = 50_000

    fun parseM3uSync(rawText: String): List<HorusIptvChannel> {
        if (rawText.isBlank()) return emptyList()
        val lines = rawText.lineSequence().iterator()
        val result = ArrayList<HorusIptvChannel>()
        var pendingName: String? = null
        var pendingGroup = "Uncategorized"
        var pendingLogo: String? = null
        var pendingTvgId: String? = null

        while (lines.hasNext() && result.size < MAX_CHANNELS) {
            val line = lines.next().trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val attrs = mutableMapOf<String, String>()
                attrRegex.findAll(line).forEach { m ->
                    attrs[m.groupValues[1].lowercase()] = m.groupValues[2].trim()
                }
                pendingGroup = attrs["group-title"]?.takeIf { it.isNotBlank() } ?: "Uncategorized"
                pendingLogo = attrs["tvg-logo"]?.takeIf { it.isNotBlank() }
                pendingTvgId = attrs["tvg-id"]?.takeIf { it.isNotBlank() }
                val commaIdx = line.lastIndexOf(',')
                pendingName = if (commaIdx >= 0 && commaIdx + 1 < line.length) {
                    line.substring(commaIdx + 1).trim()
                } else {
                    attrs["tvg-name"] ?: "Channel ${result.size + 1}"
                }
            } else if (!line.startsWith("#")) {
                if (line.startsWith("http://", true) ||
                    line.startsWith("https://", true) ||
                    line.startsWith("rtsp://", true) ||
                    line.startsWith("rtmp://", true)
                ) {
                    val idx = result.size + 1
                    val name = pendingName?.takeIf { it.isNotBlank() } ?: "Stream $idx"
                    result += HorusIptvChannel(
                        id = "${pendingTvgId ?: "ch"}_$idx",
                        name = name,
                        streamUrl = line,
                        groupTitle = pendingGroup,
                        tvgLogo = pendingLogo,
                        tvgId = pendingTvgId,
                    )
                }
                pendingName = null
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
        if (rawText.isBlank()) return emptyList()
        val lines = rawText.split('\n')
        val result = ArrayList<HorusIptvChannel>()
        var pendingName: String? = null
        var pendingGroup = "Uncategorized"
        var pendingLogo: String? = null
        var pendingTvgId: String? = null

        for (i in lines.indices) {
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
                pendingLogo = attrs["tvg-logo"]?.takeIf { it.isNotBlank() }
                pendingTvgId = attrs["tvg-id"]?.takeIf { it.isNotBlank() }
                val commaIdx = line.lastIndexOf(',')
                pendingName = if (commaIdx >= 0 && commaIdx + 1 < line.length) {
                    line.substring(commaIdx + 1).trim()
                } else {
                    attrs["tvg-name"] ?: "Channel ${result.size + 1}"
                }
            } else if (!line.startsWith("#")) {
                if (line.startsWith("http://", true) ||
                    line.startsWith("https://", true) ||
                    line.startsWith("rtsp://", true) ||
                    line.startsWith("rtmp://", true)
                ) {
                    val idx = result.size + 1
                    result += HorusIptvChannel(
                        id = "${pendingTvgId ?: "ch"}_$idx",
                        name = pendingName?.takeIf { it.isNotBlank() } ?: "Stream $idx",
                        streamUrl = line,
                        groupTitle = pendingGroup,
                        tvgLogo = pendingLogo,
                        tvgId = pendingTvgId,
                    )
                    if (result.size % 50 == 0) onProgress(result.size)
                }
                pendingName = null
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
        val q = query.trim().lowercase()
        return channels.filter { ch ->
            (!favoritesOnly || ch.isFavorite) &&
                (category.isNullOrBlank() || category == "All" || ch.groupTitle == category) &&
                (q.isEmpty() || ch.name.lowercase().contains(q) || ch.groupTitle.lowercase().contains(q))
        }
    }
}
