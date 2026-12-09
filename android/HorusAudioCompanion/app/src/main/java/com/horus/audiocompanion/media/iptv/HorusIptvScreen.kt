package com.horus.audiocompanion.media.iptv

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private enum class IptvSourceMode { M3U, XTREAM }

/**
 * HORUS 9.0.0 IPTV Live / VOD / Series Screen (Phase 7 / D5):
 * - Zero default/pirate channel lists.
 * - Supports user M3U/M3U8 playlists AND Xtream Codes API (`player_api.php`).
 * - Credentials stored strictly in `EncryptedSharedPreferences` (`EncryptedIptvCredentialStore`); zero credential logging.
 * - Room catalog persistence with paged queries, per-type favorites & recents, and short EPG TTL cache.
 */
@Composable
fun HorusIptvScreen(
    onPlayStreamUri: (Uri) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repoState by HorusIptvRepository.state.collectAsState()
    val credentialStore = remember(context) { EncryptedIptvCredentialStore(context) }
    val catalogStore = remember(context) { RoomIptvCatalogStore(HorusIptvDatabase.getInstance(context).catalogDao()) }
    val xtreamClient = remember { XtreamCodesClient() }

    var sourceMode by remember { mutableStateOf(IptvSourceMode.M3U) }
    var playlistUrl by remember { mutableStateOf("") }
    var xtreamServer by remember { mutableStateOf("") }
    var xtreamUser by remember { mutableStateOf("") }
    var xtreamPass by remember { mutableStateOf("") }
    var customUserAgent by remember { mutableStateOf(StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT) }

    var selectedMediaType by remember { mutableStateOf(XtreamMediaType.LIVE) }
    var xtreamItems by remember { mutableStateOf<List<XtreamStreamItem>>(emptyList()) }
    var xtreamCategories by remember { mutableStateOf<List<XtreamCategory>>(emptyList()) }
    var selectedXtreamCatId by remember { mutableStateOf<String?>(null) }
    var showRecentsOnly by remember { mutableStateOf(false) }

    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("All") }
    var favoritesOnly by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var parsedCount by remember { mutableIntStateOf(0) }
    var statusMessage by remember { mutableStateOf("أدخل رابط M3U/M3U8 أو بيانات Xtream Codes الخاصة بك — لا توجد قنوات افتراضية.") }
    var loadJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(Unit) {
        val stored = withContext(Dispatchers.IO) { credentialStore.load() }
        playlistUrl = stored.m3uUrl
        xtreamServer = stored.xtreamServerUrl
        xtreamUser = stored.xtreamUsername
        xtreamPass = stored.xtreamPassword
        customUserAgent = stored.customUserAgent
        HorusIptvRepository.setCustomUserAgent(stored.customUserAgent)
    }

    val channels = repoState.channels
    val categories = remember(channels) { repoState.categories }
    val enriched = remember(channels, repoState.favoriteIds) { repoState.enrichedChannels }
    val visibleM3u = remember(enriched, selectedCategory, searchQuery, favoritesOnly) {
        HorusIptvParser.filterChannels(enriched, selectedCategory, searchQuery, favoritesOnly)
    }

    val visibleXtream = remember(xtreamItems, selectedXtreamCatId, searchQuery, favoritesOnly, showRecentsOnly) {
        val normQuery = HorusIptvParser.normalizeSearchText(searchQuery)
        xtreamItems.filter { item ->
            val catOk = selectedXtreamCatId == null || item.categoryId == selectedXtreamCatId
            val favOk = !favoritesOnly || item.isFavorite
            val recOk = !showRecentsOnly || item.lastWatchedEpochMs > 0L
            val queryOk = normQuery.isEmpty() || HorusIptvParser.normalizeSearchText(item.title).contains(normQuery)
            catOk && favOk && recOk && queryOk
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.LiveTv, contentDescription = null)
                        Text("IPTV Live / مباشر (Path A DSP)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = sourceMode == IptvSourceMode.M3U,
                        onClick = { sourceMode = IptvSourceMode.M3U },
                        label = { Text("M3U / M3U8") },
                    )
                    FilterChip(
                        selected = sourceMode == IptvSourceMode.XTREAM,
                        onClick = { sourceMode = IptvSourceMode.XTREAM },
                        label = { Text("Xtream Codes") },
                    )
                }

                if (sourceMode == IptvSourceMode.M3U) {
                    OutlinedTextField(
                        value = playlistUrl,
                        onValueChange = { playlistUrl = it },
                        label = { Text("User M3U / M3U8 URL (http/https)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = xtreamServer,
                        onValueChange = { xtreamServer = it },
                        label = { Text("Xtream Server URL (http/https)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = xtreamUser,
                            onValueChange = { xtreamUser = it },
                            label = { Text("Username") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = xtreamPass,
                            onValueChange = { xtreamPass = it },
                            label = { Text("Password") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                OutlinedTextField(
                    value = customUserAgent,
                    onValueChange = {
                        customUserAgent = it
                        HorusIptvRepository.setCustomUserAgent(it)
                    },
                    label = { Text("Custom User-Agent") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (sourceMode == IptvSourceMode.M3U) {
                        Button(
                            enabled = !isLoading && HorusIptvParser.isSafeStreamUrl(playlistUrl),
                            onClick = {
                                loadJob?.cancel()
                                isLoading = true
                                parsedCount = 0
                                statusMessage = "Loading M3U playlist..."
                                val ua = IptvPlaybackPolicy.sanitizeUserAgent(customUserAgent)
                                HorusIptvRepository.setCustomUserAgent(ua)
                                loadJob = scope.launch {
                                    withContext(Dispatchers.IO) {
                                        credentialStore.save(
                                            StoredIptvCredentials(playlistUrl, xtreamServer, xtreamUser, xtreamPass, ua),
                                        )
                                    }
                                    val res = runCatching {
                                        val text = withContext(Dispatchers.IO) {
                                            val conn = (URL(playlistUrl.trim()).openConnection() as HttpURLConnection).apply {
                                                connectTimeout = 10_000
                                                readTimeout = 15_000
                                                setRequestProperty("User-Agent", ua)
                                            }
                                            try {
                                                conn.inputStream.bufferedReader().use { it.readText() }
                                            } finally {
                                                conn.disconnect()
                                            }
                                        }
                                        withContext(Dispatchers.Default) {
                                            HorusIptvParser.parseM3uCancellable(text) { cnt ->
                                                parsedCount = cnt
                                            }
                                        }
                                    }
                                    isLoading = false
                                    res.onSuccess { list ->
                                        HorusIptvRepository.setChannels(list)
                                        selectedCategory = "All"
                                        statusMessage = "Loaded ${list.size} M3U channels."
                                    }.onFailure { err ->
                                        statusMessage = "Failed to load playlist: ${err.message ?: err.javaClass.simpleName}"
                                    }
                                }
                            },
                        ) {
                            Text("Load M3U")
                        }
                    } else {
                        Button(
                            enabled = !isLoading && HorusIptvParser.isSafeStreamUrl(xtreamServer) &&
                                xtreamUser.isNotBlank() && xtreamPass.isNotBlank(),
                            onClick = {
                                loadJob?.cancel()
                                isLoading = true
                                statusMessage = "Syncing Xtream ${selectedMediaType.name} catalog..."
                                val ua = IptvPlaybackPolicy.sanitizeUserAgent(customUserAgent)
                                HorusIptvRepository.setCustomUserAgent(ua)
                                val cfg = HorusXtreamConfig(xtreamServer.trim(), xtreamUser.trim(), xtreamPass)
                                loadJob = scope.launch {
                                    withContext(Dispatchers.IO) {
                                        credentialStore.save(
                                            StoredIptvCredentials(playlistUrl, xtreamServer, xtreamUser, xtreamPass, ua),
                                        )
                                    }
                                    val res = runCatching {
                                        val cats = when (selectedMediaType) {
                                            XtreamMediaType.LIVE -> xtreamClient.getLiveCategories(cfg, ua)
                                            XtreamMediaType.VOD -> xtreamClient.getVodCategories(cfg, ua)
                                            XtreamMediaType.SERIES -> xtreamClient.getSeriesCategories(cfg, ua)
                                        }
                                        val streams = when (selectedMediaType) {
                                            XtreamMediaType.LIVE -> xtreamClient.getLiveStreams(cfg, null, ua)
                                            XtreamMediaType.VOD -> xtreamClient.getVodStreams(cfg, null, ua)
                                            XtreamMediaType.SERIES -> xtreamClient.getSeries(cfg, null, ua)
                                        }
                                        withContext(Dispatchers.IO) {
                                            catalogStore.saveCategories(cats)
                                            catalogStore.saveStreams(streams)
                                        }
                                        cats to streams
                                    }
                                    isLoading = false
                                    res.onSuccess { (cats, streams) ->
                                        xtreamCategories = cats
                                        xtreamItems = streams
                                        selectedXtreamCatId = null
                                        if (selectedMediaType == XtreamMediaType.LIVE) {
                                            HorusIptvRepository.setChannels(
                                                streams.map {
                                                    HorusIptvChannel(
                                                        id = it.id,
                                                        name = it.title,
                                                        streamUrl = it.streamUrl,
                                                        groupTitle = cats.firstOrNull { c -> c.categoryId == it.categoryId }?.categoryName ?: "Live",
                                                        tvgLogo = it.logoUrl,
                                                        tvgId = it.tvgId,
                                                        isFavorite = it.isFavorite,
                                                    )
                                                },
                                            )
                                        }
                                        statusMessage = "Loaded ${streams.size} ${selectedMediaType.name} items (${cats.size} categories)."
                                    }.onFailure { err ->
                                        statusMessage = "Xtream sync failed: ${err.message ?: err.javaClass.simpleName}"
                                    }
                                }
                            },
                        ) {
                            Text("Sync Xtream")
                        }
                    }
                    if (isLoading) {
                        OutlinedButton(onClick = {
                            loadJob?.cancel()
                            isLoading = false
                            statusMessage = "Cancelled."
                        }) {
                            Text("Cancel")
                        }
                    }
                }
                if (isLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    if (sourceMode == IptvSourceMode.M3U) {
                        Text("Parsed $parsedCount channels...", style = MaterialTheme.typography.labelSmall)
                    }
                }
                Text(statusMessage, style = MaterialTheme.typography.bodySmall)
            }
        }

        if (sourceMode == IptvSourceMode.XTREAM) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(XtreamMediaType.entries) { mType ->
                    FilterChip(
                        selected = selectedMediaType == mType,
                        onClick = {
                            selectedMediaType = mType
                            selectedXtreamCatId = null
                            scope.launch {
                                val cachedCats = withContext(Dispatchers.IO) { catalogStore.getCategories(mType) }
                                val cachedItems = withContext(Dispatchers.IO) { catalogStore.getStreamsPaged(mType, null, 0, 200) }
                                xtreamCategories = cachedCats
                                xtreamItems = cachedItems
                            }
                        },
                        label = { Text(mType.name) },
                    )
                }
                item {
                    FilterChip(
                        selected = favoritesOnly,
                        onClick = { favoritesOnly = !favoritesOnly },
                        label = { Text("Favorites") },
                    )
                }
                item {
                    FilterChip(
                        selected = showRecentsOnly,
                        onClick = { showRecentsOnly = !showRecentsOnly },
                        label = { Text("Recents") },
                    )
                }
            }
        }

        if (channels.isNotEmpty() || xtreamItems.isNotEmpty()) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Search channels / VOD / series...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (sourceMode == IptvSourceMode.M3U && channels.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    FilterChip(
                        selected = favoritesOnly,
                        onClick = { favoritesOnly = !favoritesOnly },
                        label = { Text("Favorites") },
                    )
                }
                items(categories) { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat) },
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visibleM3u, key = { it.id }) { ch ->
                    val isFav = ch.isFavorite
                    Card(
                        onClick = {
                            HorusIptvRepository.selectActiveChannel(ch)
                            onPlayStreamUri(Uri.parse(ch.streamUrl))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(ch.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(ch.groupTitle, style = MaterialTheme.typography.bodySmall)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { HorusIptvRepository.toggleFavorite(ch.id) }) {
                                    Icon(
                                        imageVector = if (isFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = "Favorite",
                                    )
                                }
                                Icon(Icons.Default.PlayArrow, contentDescription = "Play")
                            }
                        }
                    }
                }
            }
        } else if (sourceMode == IptvSourceMode.XTREAM && xtreamItems.isNotEmpty()) {
            if (xtreamCategories.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = selectedXtreamCatId == null,
                            onClick = { selectedXtreamCatId = null },
                            label = { Text("All") },
                        )
                    }
                    items(xtreamCategories, key = { it.categoryId }) { cat ->
                        FilterChip(
                            selected = selectedXtreamCatId == cat.categoryId,
                            onClick = { selectedXtreamCatId = cat.categoryId },
                            label = { Text(cat.categoryName) },
                        )
                    }
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visibleXtream, key = { it.id }) { item ->
                    Card(
                        onClick = {
                            val now = System.currentTimeMillis()
                            scope.launch(Dispatchers.IO) { catalogStore.markWatched(item.id, now) }
                            xtreamItems = xtreamItems.map { if (it.id == item.id) it.copy(lastWatchedEpochMs = now) else it }
                            HorusIptvRepository.selectActiveChannel(
                                channel = HorusIptvChannel(
                                    id = item.id,
                                    name = item.title,
                                    streamUrl = item.streamUrl,
                                    groupTitle = item.mediaType.name,
                                    tvgLogo = item.logoUrl,
                                    tvgId = item.tvgId,
                                    isFavorite = item.isFavorite,
                                ),
                                backupUrl = item.backupStreamUrl,
                            )
                            onPlayStreamUri(Uri.parse(item.streamUrl))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(item.mediaType.name, style = MaterialTheme.typography.bodySmall)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        val nextFav = !item.isFavorite
                                        scope.launch(Dispatchers.IO) { catalogStore.setFavorite(item.id, nextFav) }
                                        xtreamItems = xtreamItems.map {
                                            if (it.id == item.id) it.copy(isFavorite = nextFav) else it
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = if (item.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = "Favorite",
                                    )
                                }
                                Icon(Icons.Default.PlayArrow, contentDescription = "Play")
                            }
                        }
                    }
                }
            }
        }
    }
}
