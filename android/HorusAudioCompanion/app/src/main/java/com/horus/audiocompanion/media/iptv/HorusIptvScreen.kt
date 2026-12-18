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
    val db = remember(context) { HorusIptvDatabase.getInstance(context) }
    val catalogStore = remember(context) { RoomIptvCatalogStore(db.catalogDao()) }
    val profileStore = remember(context) { RoomIptvProfileStore(db.profileDao()) }
    val xtreamClient = remember { XtreamCodesClient() }

    val uiStore = remember { IptvUiStateStore() }
    val ui by uiStore.state.collectAsState()
    var isOnline by remember { mutableStateOf(IptvNetworkHelper.isOnline(context)) }
    var loadJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(Unit) {
        val stored = withContext(Dispatchers.IO) { credentialStore.load() }
        val savedProfiles = withContext(Dispatchers.IO) { profileStore.getAllProfiles() }
        val activeProf = savedProfiles.firstOrNull { it.isDefault && it.enabled }
            ?: savedProfiles.firstOrNull { it.enabled }
        val initialChannels = if (activeProf != null && repoState.channels.isEmpty()) {
            withContext(Dispatchers.IO) { profileStore.getChannelsForProfile(activeProf.id) }
        } else {
            emptyList()
        }
        HorusIptvRepository.setProfiles(savedProfiles, activeProf?.id)
        if (initialChannels.isNotEmpty()) {
            HorusIptvRepository.setChannels(initialChannels)
        }
        uiStore.update {
            it.copy(
                playlistUrl = stored.m3uUrl,
                xtreamServer = stored.xtreamServerUrl,
                xtreamUser = stored.xtreamUsername,
                xtreamPass = stored.xtreamPassword,
                customUserAgent = stored.customUserAgent,
            )
        }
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
        val snap = uiStore.current
        val gen = uiStore.beginM3uLoad()
        val ua = IptvPlaybackPolicy.sanitizeUserAgent(snap.customUserAgent)
        HorusIptvRepository.setCustomUserAgent(ua)
        loadJob = scope.launch {
            withContext(Dispatchers.IO) {
                credentialStore.save(StoredIptvCredentials(snap.playlistUrl, snap.xtreamServer, snap.xtreamUser, snap.xtreamPass, ua))
            }
            runCatching {
                val text = IptvNetworkHelper.fetchM3uText(snap.playlistUrl, ua)
                withContext(Dispatchers.Default) {
                    HorusIptvParser.parseM3uCancellable(text) { cnt -> uiStore.reportParsedCount(gen, cnt) }
                }
            }.onSuccess { list ->
                if (uiStore.completeM3uLoad(gen, list.size)) {
                    val now = System.currentTimeMillis()
                    val cleanUrl = snap.playlistUrl.trim()
                    val profileId = "m3u_${cleanUrl.hashCode().toUInt().toString(16)}"
                    val label = Uri.parse(cleanUrl).host?.takeIf { it.isNotBlank() } ?: "M3U Playlist"
                    val profile = IptvPlaylistProfileEntity(
                        id = profileId,
                        displayName = label,
                        sourceType = IptvProfileSourceType.M3U_URL.name,
                        sourceUriOrUrl = cleanUrl,
                        credentialRef = null,
                        importedAtMs = now,
                        lastRefreshedAtMs = now,
                        lastSyncSuccessAtMs = now,
                        channelCount = list.size,
                        categoryCount = list.map { it.groupTitle }.distinct().size,
                        enabled = true,
                        isDefault = true,
                    )
                    withContext(Dispatchers.IO) {
                        profileStore.upsertProfile(profile)
                        profileStore.setDefaultProfile(profileId)
                        profileStore.replaceProfileChannels(profileId, list)
                        HorusIptvRepository.setProfiles(profileStore.getAllProfiles(), profileId)
                    }
                    HorusIptvRepository.setChannels(list)
                }
            }.onFailure { err ->
                uiStore.failLoad(gen, HorusLog.redactSecrets(err.message ?: err.javaClass.simpleName))
            }
        }
    }

    fun triggerXtreamSync() {
        isOnline = IptvNetworkHelper.isOnline(context)
        if (!isOnline) return
        loadJob?.cancel()
        val snap = uiStore.current
        val gen = uiStore.beginXtreamSync()
        val ua = IptvPlaybackPolicy.sanitizeUserAgent(snap.customUserAgent)
        HorusIptvRepository.setCustomUserAgent(ua)
        val cfg = HorusXtreamConfig(snap.xtreamServer.trim(), snap.xtreamUser.trim(), snap.xtreamPass)
        loadJob = scope.launch {
            withContext(Dispatchers.IO) {
                credentialStore.save(StoredIptvCredentials(snap.playlistUrl, snap.xtreamServer, snap.xtreamUser, snap.xtreamPass, ua))
            }
            runCatching {
                IptvNetworkHelper.syncXtreamCatalog(xtreamClient, catalogStore, cfg, snap.selectedMediaType, ua)
            }.onSuccess { (cats, streams) ->
                if (uiStore.completeXtreamSync(gen, cats, streams) && snap.selectedMediaType == XtreamMediaType.LIVE) {
                    val mapped = streams.map {
                        HorusIptvChannel(
                            id = it.id,
                            name = it.title,
                            streamUrl = it.streamUrl,
                            groupTitle = cats.firstOrNull { c -> c.categoryId == it.categoryId }?.categoryName ?: "Live",
                            logoUrl = it.logoUrl,
                            tvgId = it.tvgId,
                            isFavorite = it.isFavorite,
                        )
                    }
                    val now = System.currentTimeMillis()
                    val srv = snap.xtreamServer.trim()
                    val profileId = "xtream_${srv.hashCode().toUInt().toString(16)}"
                    val label = Uri.parse(srv).host?.takeIf { it.isNotBlank() } ?: "Xtream"
                    val profile = IptvPlaylistProfileEntity(
                        id = profileId,
                        displayName = label,
                        sourceType = IptvProfileSourceType.XTREAM.name,
                        sourceUriOrUrl = srv,
                        credentialRef = profileId,
                        importedAtMs = now,
                        lastRefreshedAtMs = now,
                        lastSyncSuccessAtMs = now,
                        channelCount = mapped.size,
                        categoryCount = cats.size,
                        enabled = true,
                        isDefault = true,
                    )
                    withContext(Dispatchers.IO) {
                        profileStore.upsertProfile(profile)
                        profileStore.setDefaultProfile(profileId)
                        profileStore.replaceProfileChannels(profileId, mapped)
                        HorusIptvRepository.setProfiles(profileStore.getAllProfiles(), profileId)
                    }
                    HorusIptvRepository.setChannels(mapped)
                }
            }.onFailure { err ->
                uiStore.failLoad(gen, HorusLog.redactSecrets(err.message ?: err.javaClass.simpleName))
            }
        }
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            IptvDrawerSheetContent(
                ui = ui,
                onSelectMode = { mode -> uiStore.update { it.copy(sourceMode = mode) } },
                onPlaylistUrlChange = { url -> uiStore.update { it.copy(playlistUrl = url) } },
                onXtreamServerChange = { srv -> uiStore.update { it.copy(xtreamServer = srv) } },
                onXtreamUserChange = { user -> uiStore.update { it.copy(xtreamUser = user) } },
                onXtreamPassChange = { pass -> uiStore.update { it.copy(xtreamPass = pass) } },
                onUserAgentChange = { ua ->
                    uiStore.update { it.copy(customUserAgent = ua) }
                    HorusIptvRepository.setCustomUserAgent(ua)
                },
                onLoadM3u = { triggerM3uLoad(); scope.launch { drawerState.close() } },
                onSyncXtream = { triggerXtreamSync(); scope.launch { drawerState.close() } },
                onCancelLoad = { loadJob?.cancel(); uiStore.cancelLoad() },
                onToggleParental = { enabled -> uiStore.update { it.copy(parentalControlEnabled = enabled) } },
                onToggleRecents = { recents -> uiStore.update { it.copy(showRecentsOnly = recents) } },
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
            onSelectFavorites = { fav -> uiStore.update { it.copy(favoritesOnly = fav) } },
            onToggleGrid = { uiStore.update { it.copy(gridMode = !it.gridMode) } },
        )

        if (repoState.profiles.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                items(repoState.profiles, key = { it.id }) { prof ->
                    FilterChip(
                        selected = prof.id == repoState.activeProfileId,
                        onClick = {
                            scope.launch {
                                val chs = withContext(Dispatchers.IO) {
                                    profileStore.setDefaultProfile(prof.id)
                                    profileStore.getChannelsForProfile(prof.id)
                                }
                                HorusIptvRepository.setProfiles(
                                    withContext(Dispatchers.IO) { profileStore.getAllProfiles() },
                                    prof.id,
                                )
                                HorusIptvRepository.setChannels(chs)
                            }
                        },
                        label = { Text("${prof.displayName} (${prof.channelCount})") },
                    )
                }
            }
        }

        if (channels.isEmpty() && ui.xtreamItems.isEmpty()) {
            IptvSourceConfigCard(
                ui = ui,
                onSelectMode = { mode -> uiStore.update { it.copy(sourceMode = mode) } },
                onPlaylistUrlChange = { url -> uiStore.update { it.copy(playlistUrl = url) } },
                onXtreamServerChange = { srv -> uiStore.update { it.copy(xtreamServer = srv) } },
                onXtreamUserChange = { user -> uiStore.update { it.copy(xtreamUser = user) } },
                onXtreamPassChange = { pass -> uiStore.update { it.copy(xtreamPass = pass) } },
                onUserAgentChange = { ua ->
                    uiStore.update { it.copy(customUserAgent = ua) }
                    HorusIptvRepository.setCustomUserAgent(ua)
                },
                onLoadM3u = ::triggerM3uLoad,
                onSyncXtream = ::triggerXtreamSync,
                onCancelLoad = { loadJob?.cancel(); uiStore.cancelLoad() },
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
                onValueChange = { q -> uiStore.update { it.copy(searchQuery = q) } },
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
                        onClick = { uiStore.update { it.copy(favoritesOnly = !it.favoritesOnly) } },
                        label = { Text("★") },
                    )
                }
                items(categories) { cat ->
                    FilterChip(
                        selected = ui.selectedCategory == cat,
                        onClick = { uiStore.update { it.copy(selectedCategory = cat) } },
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
                            uiStore.update { it.copy(selectedMediaType = mType, selectedXtreamCatId = null) }
                            scope.launch {
                                val cats = withContext(Dispatchers.IO) { catalogStore.getCategories(mType) }
                                val items = withContext(Dispatchers.IO) { catalogStore.getStreamsPaged(mType, null, 0, 200) }
                                uiStore.update { it.copy(xtreamCategories = cats, xtreamItems = items) }
                            }
                        },
                        label = { Text(mType.name) },
                    )
                }
                items(ui.xtreamCategories, key = { it.categoryId }) { cat ->
                    FilterChip(
                        selected = ui.selectedXtreamCatId == cat.categoryId,
                        onClick = { uiStore.update { cur -> cur.copy(selectedXtreamCatId = if (cur.selectedXtreamCatId == cat.categoryId) null else cat.categoryId) } },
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
                    uiStore.update { cur -> cur.copy(xtreamItems = cur.xtreamItems.map { if (it.id == item.id) it.copy(lastWatchedEpochMs = now) else it }) }
                    HorusIptvRepository.selectActiveChannel(
                        HorusIptvChannel(item.id, item.title, item.streamUrl, item.mediaType.name, item.logoUrl, item.tvgId, isFavorite = item.isFavorite),
                        backupUrl = item.backupStreamUrl,
                    )
                    onPlayStreamUri(Uri.parse(item.streamUrl))
                },
                onToggleFavorite = { item ->
                    val nextFav = !item.isFavorite
                    scope.launch(Dispatchers.IO) { catalogStore.setFavorite(item.id, nextFav) }
                    uiStore.update { cur -> cur.copy(xtreamItems = cur.xtreamItems.map { if (it.id == item.id) it.copy(isFavorite = nextFav) else it }) }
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
