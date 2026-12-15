package com.horus.audiocompanion.media.iptv

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.horus.audiocompanion.R
import com.horus.audiocompanion.engine.HorusLog
import com.horus.audiocompanion.ui.components.HorusScreenStateCard
import com.horus.audiocompanion.ui.components.HorusScreenStateKind
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * HORUS 10.1.0 IPTV Live / VOD / Series Screen (split cleanly <= 325 lines):
 * - Zero default/pirate channel lists.
 * - Encrypted credentials via [EncryptedIptvCredentialStore]; Room catalog persistence.
 * - Full Loading / Offline / Error / Empty states via [HorusScreenStateCard].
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

    var ui by remember { mutableStateOf(IptvScreenUiState()) }
    var isOnline by remember { mutableStateOf(IptvNetworkHelper.isOnline(context)) }
    var loadJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(Unit) {
        val stored = withContext(Dispatchers.IO) { credentialStore.load() }
        ui = ui.copy(
            playlistUrl = stored.m3uUrl,
            xtreamServer = stored.xtreamServerUrl,
            xtreamUser = stored.xtreamUsername,
            xtreamPass = stored.xtreamPassword,
            customUserAgent = stored.customUserAgent,
        )
        HorusIptvRepository.setCustomUserAgent(stored.customUserAgent)
    }

    val channels = repoState.channels
    val categories = remember(channels) { repoState.categories }
    val enriched = remember(channels, repoState.favoriteIds) { repoState.enrichedChannels }
    val visibleM3u = remember(enriched, ui.selectedCategory, ui.searchQuery, ui.favoritesOnly, ui.parentalControlEnabled) {
        HorusIptvParser.filterChannels(enriched, ui.selectedCategory, ui.searchQuery, ui.favoritesOnly)
            .filter { ch ->
                !ui.parentalControlEnabled ||
                    (!ch.groupTitle.contains("adult", ignoreCase = true) && !ch.name.contains("18+", ignoreCase = true))
            }
            .sortedWith(compareBy { it.name.lowercase() })
    }
    val visibleXtream = remember(ui.xtreamItems, ui.selectedXtreamCatId, ui.searchQuery, ui.favoritesOnly, ui.showRecentsOnly) {
        val normQuery = HorusIptvParser.normalizeSearchText(ui.searchQuery)
        ui.xtreamItems.filter { item ->
            (ui.selectedXtreamCatId == null || item.categoryId == ui.selectedXtreamCatId) &&
                (!ui.favoritesOnly || item.isFavorite) &&
                (!ui.showRecentsOnly || item.lastWatchedEpochMs > 0L) &&
                (normQuery.isEmpty() || HorusIptvParser.normalizeSearchText(item.title).contains(normQuery))
        }.sortedWith(compareBy { it.title.lowercase() })
    }

    fun triggerM3uLoad() {
        isOnline = IptvNetworkHelper.isOnline(context)
        if (!isOnline) return
        loadJob?.cancel()
        ui = ui.copy(isLoading = true, parsedCount = 0, errorMessage = null)
        val ua = IptvPlaybackPolicy.sanitizeUserAgent(ui.customUserAgent)
        HorusIptvRepository.setCustomUserAgent(ua)
        loadJob = scope.launch {
            withContext(Dispatchers.IO) {
                credentialStore.save(StoredIptvCredentials(ui.playlistUrl, ui.xtreamServer, ui.xtreamUser, ui.xtreamPass, ua))
            }
            runCatching {
                val text = IptvNetworkHelper.fetchM3uText(ui.playlistUrl, ua)
                withContext(Dispatchers.Default) {
                    HorusIptvParser.parseM3uCancellable(text) { cnt -> scope.launch(Dispatchers.Main) { ui = ui.copy(parsedCount = cnt) } }
                }
            }.onSuccess { list ->
                HorusIptvRepository.setChannels(list)
                ui = ui.copy(isLoading = false, selectedCategory = "All", statusDetail = "${list.size}")
            }.onFailure { err ->
                ui = ui.copy(isLoading = false, errorMessage = HorusLog.redactSecrets(err.message ?: err.javaClass.simpleName))
            }
        }
    }

    fun triggerXtreamSync() {
        isOnline = IptvNetworkHelper.isOnline(context)
        if (!isOnline) return
        loadJob?.cancel()
        ui = ui.copy(isLoading = true, errorMessage = null)
        val ua = IptvPlaybackPolicy.sanitizeUserAgent(ui.customUserAgent)
        HorusIptvRepository.setCustomUserAgent(ua)
        val cfg = HorusXtreamConfig(ui.xtreamServer.trim(), ui.xtreamUser.trim(), ui.xtreamPass)
        loadJob = scope.launch {
            withContext(Dispatchers.IO) {
                credentialStore.save(StoredIptvCredentials(ui.playlistUrl, ui.xtreamServer, ui.xtreamUser, ui.xtreamPass, ua))
            }
            runCatching {
                IptvNetworkHelper.syncXtreamCatalog(xtreamClient, catalogStore, cfg, ui.selectedMediaType, ua)
            }.onSuccess { (cats, streams) ->
                if (ui.selectedMediaType == XtreamMediaType.LIVE) {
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
                ui = ui.copy(
                    isLoading = false,
                    xtreamCategories = cats,
                    xtreamItems = streams,
                    selectedXtreamCatId = null,
                    statusDetail = "${streams.size} / ${cats.size}",
                )
            }.onFailure { err ->
                ui = ui.copy(isLoading = false, errorMessage = HorusLog.redactSecrets(err.message ?: err.javaClass.simpleName))
            }
        }
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            IptvDrawerSheetContent(
                ui = ui,
                onSelectMode = { ui = ui.copy(sourceMode = it) },
                onPlaylistUrlChange = { ui = ui.copy(playlistUrl = it) },
                onXtreamServerChange = { ui = ui.copy(xtreamServer = it) },
                onXtreamUserChange = { ui = ui.copy(xtreamUser = it) },
                onXtreamPassChange = { ui = ui.copy(xtreamPass = it) },
                onUserAgentChange = {
                    ui = ui.copy(customUserAgent = it)
                    HorusIptvRepository.setCustomUserAgent(it)
                },
                onLoadM3u = { triggerM3uLoad(); scope.launch { drawerState.close() } },
                onSyncXtream = { triggerXtreamSync(); scope.launch { drawerState.close() } },
                onCancelLoad = { loadJob?.cancel(); ui = ui.copy(isLoading = false) },
                onToggleParental = { ui = ui.copy(parentalControlEnabled = it) },
                onToggleRecents = { ui = ui.copy(showRecentsOnly = it) },
            )
        },
    ) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
    ) {
        if (!isOnline) {
            HorusScreenStateCard(
                kind = HorusScreenStateKind.OFFLINE,
                actionLabel = stringResource(R.string.action_retry),
                onAction = { isOnline = IptvNetworkHelper.isOnline(context) },
            )
        }

        IptvTopTabsBar(
            favoritesOnly = ui.favoritesOnly,
            gridMode = ui.gridMode,
            onOpenDrawer = { scope.launch { drawerState.open() } },
            onSelectFavorites = { ui = ui.copy(favoritesOnly = it) },
            onToggleGrid = { ui = ui.copy(gridMode = !ui.gridMode) },
        )

        if (channels.isEmpty() && ui.xtreamItems.isEmpty()) {
            IptvSourceConfigCard(
                ui = ui,
                onSelectMode = { ui = ui.copy(sourceMode = it) },
                onPlaylistUrlChange = { ui = ui.copy(playlistUrl = it) },
                onXtreamServerChange = { ui = ui.copy(xtreamServer = it) },
                onXtreamUserChange = { ui = ui.copy(xtreamUser = it) },
                onXtreamPassChange = { ui = ui.copy(xtreamPass = it) },
                onUserAgentChange = {
                    ui = ui.copy(customUserAgent = it)
                    HorusIptvRepository.setCustomUserAgent(it)
                },
                onLoadM3u = ::triggerM3uLoad,
                onSyncXtream = ::triggerXtreamSync,
                onCancelLoad = {
                    loadJob?.cancel()
                    ui = ui.copy(isLoading = false)
                },
            )
        }

        ui.errorMessage?.let { err ->
            HorusScreenStateCard(
                kind = HorusScreenStateKind.ERROR,
                description = err,
                actionLabel = stringResource(R.string.action_retry),
                onAction = { if (ui.sourceMode == IptvSourceMode.M3U) triggerM3uLoad() else triggerXtreamSync() },
            )
        }

        if (channels.isNotEmpty() || ui.xtreamItems.isNotEmpty()) {
            OutlinedTextField(
                value = ui.searchQuery,
                onValueChange = { ui = ui.copy(searchQuery = it) },
                label = { Text(stringResource(R.string.iptv_search_hint)) },
                shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (ui.sourceMode == IptvSourceMode.M3U && channels.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                item {
                    FilterChip(
                        selected = ui.favoritesOnly,
                        onClick = { ui = ui.copy(favoritesOnly = !ui.favoritesOnly) },
                        label = { Text("★") },
                    )
                }
                items(categories) { cat ->
                    FilterChip(
                        selected = ui.selectedCategory == cat,
                        onClick = { ui = ui.copy(selectedCategory = cat) },
                        label = { Text(cat) },
                    )
                }
            }
            IptvM3uChannelListOrGrid(
                channels = visibleM3u,
                gridMode = ui.gridMode,
                onPlayStreamUri = onPlayStreamUri,
                modifier = Modifier.weight(1f),
            )
        } else if (ui.sourceMode == IptvSourceMode.XTREAM && ui.xtreamItems.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                items(XtreamMediaType.entries) { mType ->
                    FilterChip(
                        selected = ui.selectedMediaType == mType,
                        onClick = {
                            ui = ui.copy(selectedMediaType = mType, selectedXtreamCatId = null)
                            scope.launch {
                                val cats = withContext(Dispatchers.IO) { catalogStore.getCategories(mType) }
                                val items = withContext(Dispatchers.IO) { catalogStore.getStreamsPaged(mType, null, 0, 200) }
                                ui = ui.copy(xtreamCategories = cats, xtreamItems = items)
                            }
                        },
                        label = { Text(mType.name) },
                    )
                }
                items(ui.xtreamCategories, key = { it.categoryId }) { cat ->
                    FilterChip(
                        selected = ui.selectedXtreamCatId == cat.categoryId,
                        onClick = { ui = ui.copy(selectedXtreamCatId = if (ui.selectedXtreamCatId == cat.categoryId) null else cat.categoryId) },
                        label = { Text(cat.categoryName) },
                    )
                }
            }
            IptvXtreamChannelList(
                items = visibleXtream,
                modifier = Modifier.weight(1f),
                onPlayItem = { item ->
                    val now = System.currentTimeMillis()
                    scope.launch(Dispatchers.IO) { catalogStore.markWatched(item.id, now) }
                    ui = ui.copy(xtreamItems = ui.xtreamItems.map { if (it.id == item.id) it.copy(lastWatchedEpochMs = now) else it })
                    HorusIptvRepository.selectActiveChannel(
                        HorusIptvChannel(item.id, item.title, item.streamUrl, item.mediaType.name, item.logoUrl, item.tvgId, isFavorite = item.isFavorite),
                        backupUrl = item.backupStreamUrl,
                    )
                    onPlayStreamUri(Uri.parse(item.streamUrl))
                },
                onToggleFavorite = { item ->
                    val nextFav = !item.isFavorite
                    scope.launch(Dispatchers.IO) { catalogStore.setFavorite(item.id, nextFav) }
                    ui = ui.copy(xtreamItems = ui.xtreamItems.map { if (it.id == item.id) it.copy(isFavorite = nextFav) else it })
                },
            )
        } else if (!ui.isLoading && ui.errorMessage == null) {
            HorusScreenStateCard(
                kind = HorusScreenStateKind.EMPTY,
                title = stringResource(R.string.iptv_empty_title),
                description = stringResource(R.string.iptv_empty_desc),
            )
        }
    }
    }
}
