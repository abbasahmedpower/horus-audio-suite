package com.horus.audiocompanion.media.iptv

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.horus.audiocompanion.engine.HorusLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

internal enum class IptvSourceMode { M3U, XTREAM }

internal data class IptvScreenUiState(
    val sourceMode: IptvSourceMode = IptvSourceMode.M3U,
    val playlistUrl: String = "",
    val xtreamServer: String = "",
    val xtreamPort: String = "",
    val xtreamUser: String = "",
    val xtreamPass: String = "",
    val customUserAgent: String = StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT,
    val selectedMediaType: XtreamMediaType = XtreamMediaType.LIVE,
    val xtreamItems: List<XtreamStreamItem> = emptyList(),
    val xtreamCategories: List<XtreamCategory> = emptyList(),
    val selectedXtreamCatId: String? = null,
    val showRecentsOnly: Boolean = false,
    val searchQuery: String = "",
    val selectedCategory: String = "All",
    val favoritesOnly: Boolean = false,
    val gridMode: Boolean = false,
    val parentalControlEnabled: Boolean = false,
    val showSourceDrawer: Boolean = false,
    val isLoading: Boolean = false,
    val parsedCount: Int = 0,
    val errorMessage: String? = null,
    val statusDetail: String? = null,
)

/**
 * Atomic, generation-guarded state holder for [HorusIptvScreen] (H4).
 * Uses lock-free CAS (`MutableStateFlow.update`) so background parser progress ticks
 * never cause read-modify-write lost updates against concurrent Main-thread UI edits,
 * and stale ticks from cancelled or superseded loads are discarded deterministically.
 */
internal class IptvUiStateStore(
    initial: IptvScreenUiState = IptvScreenUiState(),
) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<IptvScreenUiState> = _state.asStateFlow()
    private val activeLoadGen = AtomicLong(0L)

    val current: IptvScreenUiState
        get() = _state.value

    fun update(transform: (IptvScreenUiState) -> IptvScreenUiState) {
        _state.update(transform)
    }

    fun beginM3uLoad(): Long {
        val gen = activeLoadGen.incrementAndGet()
        _state.update { it.copy(isLoading = true, parsedCount = 0, errorMessage = null) }
        return gen
    }

    fun beginXtreamSync(): Long {
        val gen = activeLoadGen.incrementAndGet()
        _state.update { it.copy(isLoading = true, errorMessage = null) }
        return gen
    }

    fun cancelLoad() {
        activeLoadGen.incrementAndGet()
        _state.update { it.copy(isLoading = false) }
    }

    fun reportParsedCount(generation: Long, count: Int) {
        if (generation != activeLoadGen.get()) return
        _state.update { cur ->
            if (!cur.isLoading || generation != activeLoadGen.get()) {
                cur
            } else {
                cur.copy(parsedCount = maxOf(cur.parsedCount, count))
            }
        }
    }

    fun isCurrentGeneration(generation: Long): Boolean = generation == activeLoadGen.get()

    fun completeM3uLoad(generation: Long, channelCount: Int): Boolean {
        if (generation != activeLoadGen.get()) return false
        _state.update { cur ->
            if (generation != activeLoadGen.get()) {
                cur
            } else {
                cur.copy(isLoading = false, selectedCategory = "All", statusDetail = "$channelCount")
            }
        }
        return true
    }

    fun completeXtreamSync(
        generation: Long,
        categories: List<XtreamCategory>,
        streams: List<XtreamStreamItem>,
    ): Boolean {
        if (generation != activeLoadGen.get()) return false
        _state.update { cur ->
            if (generation != activeLoadGen.get()) {
                cur
            } else {
                cur.copy(
                    isLoading = false,
                    xtreamCategories = categories,
                    xtreamItems = streams,
                    selectedXtreamCatId = null,
                    statusDetail = "${streams.size} / ${categories.size}",
                )
            }
        }
        return true
    }

    fun failLoad(generation: Long, redactedError: String): Boolean {
        if (generation != activeLoadGen.get()) return false
        _state.update { cur ->
            if (generation != activeLoadGen.get()) {
                cur
            } else {
                cur.copy(isLoading = false, errorMessage = redactedError)
            }
        }
        return true
    }
}

internal object IptvNetworkHelper {
    fun isOnline(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    private const val MAX_M3U_RESPONSE_BYTES = HorusIptvParser.MAX_PLAYLIST_BYTES
    private const val MAX_REDIRECT_HOPS = 3

    /**
     * Validates an HTTP 3xx redirect target against [HorusIptvParser.isSafeStreamUrl] and
     * strictly blocks HTTPS -> HTTP protocol downgrades (S1).
     */
    internal fun resolveSafeRedirect(currentUrl: String, locationHeader: String?): String? {
        val loc = locationHeader?.trim().orEmpty()
        if (loc.isEmpty()) return null
        val resolved = runCatching { URL(URL(currentUrl), loc).toString() }.getOrNull() ?: return null
        if (!HorusIptvParser.isSafeStreamUrl(resolved)) return null
        if (currentUrl.startsWith("https://", ignoreCase = true) && resolved.startsWith("http://", ignoreCase = true)) {
            return null
        }
        val current = runCatching { URL(currentUrl) }.getOrNull() ?: return null
        val next = runCatching { URL(resolved) }.getOrNull() ?: return null
        // Redirects are deliberately same-origin only: this prevents credential-bearing
        // Xtream query/path components from being forwarded to another origin.
        if (!sameOrigin(current, next)) return null
        if (!next.userInfo.isNullOrBlank() || containsCredentialComponent(next)) return null
        return resolved
    }

    private fun sameOrigin(a: URL, b: URL): Boolean =
        a.protocol.equals(b.protocol, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            effectivePort(a) == effectivePort(b)

    private fun effectivePort(url: URL): Int = if (url.port >= 0) url.port else url.defaultPort

    private fun containsCredentialComponent(url: URL): Boolean {
        val query = url.query.orEmpty()
        if (Regex("(?i)(^|&)(username|user|password|passwd|pass|pwd|token|auth|api[_-]?key|key|secret)=").containsMatchIn(query)) {
            return true
        }
        return Regex("(?i)/(?:live|movie|series)/[^/]+/[^/]+/").containsMatchIn(url.path)
    }

    suspend fun fetchM3uText(url: String, userAgent: String): String = withContext(Dispatchers.IO) {
        var currentUrl = url.trim()
        require(HorusIptvParser.isSafeStreamUrl(currentUrl)) { "Unsafe M3U URL scheme or host rejected" }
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
                    if (hops >= MAX_REDIRECT_HOPS) throw IllegalStateException("Too many playlist redirects")
                    val nextUrl = resolveSafeRedirect(currentUrl, conn.getHeaderField("Location"))
                        ?: throw IllegalStateException("Unsafe or downgraded playlist redirect rejected")
                    currentUrl = nextUrl
                    hops++
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("Playlist server returned HTTP $code")
                }
                return@withContext conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buf = CharArray(8192)
                    val out = StringBuilder()
                    var total = 0
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_M3U_RESPONSE_BYTES) {
                            throw IllegalStateException("Playlist exceeded 16 MB safety cap")
                        }
                        out.append(buf, 0, n)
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

    suspend fun syncXtreamCatalog(
        client: XtreamCodesClient,
        catalogStore: RoomIptvCatalogStore,
        cfg: HorusXtreamConfig,
        mediaType: XtreamMediaType,
        userAgent: String,
    ): Pair<List<XtreamCategory>, List<XtreamStreamItem>> {
        val cats = when (mediaType) {
            XtreamMediaType.LIVE -> client.getLiveCategories(cfg, userAgent)
            XtreamMediaType.VOD -> client.getVodCategories(cfg, userAgent)
            XtreamMediaType.SERIES -> client.getSeriesCategories(cfg, userAgent)
        }
        val streams = when (mediaType) {
            XtreamMediaType.LIVE -> client.getLiveStreams(cfg, null, userAgent)
            XtreamMediaType.VOD -> client.getVodStreams(cfg, null, userAgent)
            XtreamMediaType.SERIES -> client.getSeries(cfg, null, userAgent)
        }
        withContext(Dispatchers.IO) {
            catalogStore.saveCategories(cats)
            catalogStore.saveStreams(streams)
        }
        return cats to streams
    }

    suspend fun persistProfileAndChannels(
        profileStore: IptvProfileStore,
        id: String,
        displayName: String,
        sourceType: IptvProfileSourceType,
        sourceUriOrUrl: String,
        credentialRef: String?,
        channels: List<HorusIptvChannel>,
        categoryCount: Int,
    ) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val profile = IptvPlaylistProfileEntity(
            id = id,
            displayName = displayName,
            sourceType = sourceType.name,
            sourceUriOrUrl = sourceUriOrUrl,
            credentialRef = credentialRef,
            importedAtMs = now,
            lastRefreshedAtMs = now,
            lastSyncSuccessAtMs = now,
            channelCount = channels.size,
            categoryCount = categoryCount,
            enabled = true,
            isDefault = true,
        )
        profileStore.upsertProfile(profile)
        profileStore.setDefaultProfile(id)
        profileStore.replaceProfileChannels(id, channels)
        HorusIptvRepository.setProfiles(profileStore.getAllProfiles(), id)
    }
}
