package com.horus.audiocompanion.media.iptv

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

internal enum class IptvSourceMode { M3U, XTREAM }

internal data class IptvScreenUiState(
    val sourceMode: IptvSourceMode = IptvSourceMode.M3U,
    val playlistUrl: String = "",
    val xtreamServer: String = "",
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
    val isLoading: Boolean = false,
    val parsedCount: Int = 0,
    val errorMessage: String? = null,
    val statusDetail: String? = null,
)

internal object IptvNetworkHelper {
    fun isOnline(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    suspend fun fetchM3uText(url: String, userAgent: String): String = withContext(Dispatchers.IO) {
        val conn = (URL(url.trim()).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", userAgent)
        }
        try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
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
}
