package com.horus.audiocompanion.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.horus.audiocompanion.BuildConfig
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.HorusMusicPlayer
import com.horus.audiocompanion.audio.MusicPlayerUiState
import com.horus.audiocompanion.ui.components.CompactMusicNowPlayingBar
import com.horus.audiocompanion.data.AudioLibraryCategory
import com.horus.audiocompanion.data.LibrarySortOrder
import com.horus.audiocompanion.data.LocalAudioLibraryFilter
import com.horus.audiocompanion.data.LocalAudioTrack
import com.horus.audiocompanion.data.MusicLibraryTab
import com.horus.audiocompanion.data.VideoPermissionState
import com.horus.audiocompanion.ui.components.HorusScreenStateCard
import com.horus.audiocompanion.ui.components.HorusScreenStateKind
import com.horus.audiocompanion.ui.components.LibraryDiagnosticsCard
import com.horus.audiocompanion.ui.components.MusicFastScrollRail
import com.horus.audiocompanion.ui.components.PartialMediaAccessBanner
import com.horus.audiocompanion.ui.components.openAppPermissionsSettings
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.viewmodel.LibraryAudioEmptyState
import com.horus.audiocompanion.viewmodel.LibraryUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Local Music Player & Library Screen (<= 315 lines):
 * - Off-main-thread debounced cached search, 4 distinct empty/error states, Android 14 partial
 *   media access banner, Songs/Albums/Artists/Folders/Recently Added/Playlists, fast scroll rail,
 *   stable keys, and debug-mode Library Diagnostics toggle.
 */
@Composable
fun PlayerScreen(
    playerState: MusicPlayerUiState,
    libraryState: LibraryUiState,
    onRequestAudioPermission: () -> Unit,
    onRequestVideoPermission: () -> Unit = {},
    onScanLibrary: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onPlayLibraryTrack: (LocalAudioTrack) -> Unit,
    onImportMusic: () -> Unit,
    onPlayTrack: (Int) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onToggleRepeat: () -> Unit,
    onToggleShuffle: () -> Unit,
    onSelectLibraryTab: (MusicLibraryTab) -> Unit = {},
    onSelectAudioCategory: (AudioLibraryCategory) -> Unit = {},
    onSelectAudioSortOrder: (LibrarySortOrder) -> Unit = {},
    onClearSearchAndFilters: () -> Unit = {},
    onPlayMatchingVideo: (Uri) -> Unit = {},
    onMoveQueueItem: (Int, Int) -> Unit = { _, _ -> },
    onSetPlaybackSpeed: (Float) -> Unit = {},
    onSetSleepTimerMinutes: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val currentTrack = playerState.playlist.getOrNull(playerState.currentIndex)
    var showQueuePanel by rememberSaveable { mutableStateOf(false) }
    var expandPlayerCard by rememberSaveable { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var showDebugDiag by remember { mutableStateOf(false) }
    var selectedGroupFilter by remember { mutableStateOf<String?>(null) }
    var artworkBitmap by remember(currentTrack?.uriString) { mutableStateOf<ImageBitmap?>(null) }

    BackHandler(enabled = expandPlayerCard || showQueuePanel) {
        if (showQueuePanel) {
            showQueuePanel = false
        } else {
            expandPlayerCard = false
        }
    }

    LaunchedEffect(currentTrack?.uriString) {
        val uri = currentTrack?.uriString
        artworkBitmap = uri?.let {
            withContext(Dispatchers.IO) {
                HorusMusicPlayer.extractEmbeddedArtworkBytes(context, it)?.let { bytes ->
                    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
                }
            }
        }
    }

    if (showSleepDialog) {
        SleepTimerDialog(onSelectMinutes = onSetSleepTimerMinutes, onDismiss = { showSleepDialog = false })
    }

    val fastScrollBuckets = remember(libraryState.filteredTracks, libraryState.selectedTab) {
        if (libraryState.selectedTab == MusicLibraryTab.TRACKS && libraryState.filteredTracks.size >= 20) {
            LocalAudioLibraryFilter.buildFastScrollIndex(libraryState.filteredTracks)
        } else {
            emptyList()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
    ) {
        if (currentTrack != null) {
            if (expandPlayerCard) {
                MusicNowPlayingCard(
                    playerState = playerState,
                    currentTrack = currentTrack,
                    artworkBitmap = artworkBitmap,
                    onSeek = onSeek,
                    onToggleShuffle = onToggleShuffle,
                    onPrevious = onPrevious,
                    onTogglePlayPause = onTogglePlayPause,
                    onNext = onNext,
                    onToggleRepeat = onToggleRepeat,
                    onCycleSpeed = {
                        val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                        onSetPlaybackSpeed(speeds[(speeds.indexOf(playerState.playbackSpeed) + 1) % speeds.size])
                    },
                    onOpenSleepDialog = { showSleepDialog = true },
                    onToggleQueuePanel = { showQueuePanel = !showQueuePanel },
                    onCollapse = { expandPlayerCard = false },
                )
            } else {
                CompactMusicNowPlayingBar(
                    currentTrack = currentTrack,
                    playerState = playerState,
                    expanded = expandPlayerCard,
                    onToggleExpand = { expandPlayerCard = !expandPlayerCard },
                    onToggleShuffle = onToggleShuffle,
                    onToggleRepeat = onToggleRepeat,
                    onTogglePlayPause = onTogglePlayPause,
                    onNext = onNext,
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
            if (!libraryState.hasAudioPermission) {
                Button(
                    onClick = onRequestAudioPermission,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(painter = painterResource(R.drawable.ic_music_folder), contentDescription = null)
                    Spacer(Modifier.width(HorusDesignTokens.SpaceXs))
                    Text(stringResource(R.string.scan_device_library))
                }
            } else {
                Button(
                    onClick = onScanLibrary,
                    enabled = !libraryState.isScanning,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null)
                    Spacer(Modifier.width(HorusDesignTokens.SpaceXs))
                    Text(stringResource(if (libraryState.isScanning) R.string.scanning_library else R.string.rescan_library))
                }
            }
            OutlinedButton(
                onClick = onImportMusic,
                shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
            ) {
                Icon(Icons.Rounded.LibraryMusic, contentDescription = null)
                Spacer(Modifier.width(HorusDesignTokens.SpaceXs))
                Text(stringResource(R.string.add_local_music))
            }
        }

        if (libraryState.videoPermissionState == VideoPermissionState.PARTIAL_ACCESS) {
            PartialMediaAccessBanner(
                onSelectMore = onRequestVideoPermission,
                onGrantFullAccess = { openAppPermissionsSettings(context) },
            )
        }

        if (libraryState.hasAudioPermission || libraryState.hasVideoPermission) {
            OutlinedTextField(
                value = libraryState.searchQuery,
                onValueChange = onSearchQueryChange,
                label = { Text(stringResource(R.string.search_unified_hint)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (libraryState.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Rounded.Clear, contentDescription = stringResource(R.string.clear_search))
                        }
                    }
                },
                shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (libraryState.isFiltering) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (libraryState.hasAudioPermission) {
            MusicLibraryFilterChips(
                selectedTab = libraryState.selectedTab,
                selectedCategory = libraryState.selectedCategory,
                sortOrder = libraryState.audioSortOrder,
                showDebugDiag = showDebugDiag,
                onSelectTab = { selectedGroupFilter = null; onSelectLibraryTab(it) },
                onSelectCategory = onSelectAudioCategory,
                onSelectSortOrder = onSelectAudioSortOrder,
                onToggleDebugDiag = { showDebugDiag = !showDebugDiag },
            )
        }

        if (BuildConfig.DEBUG && showDebugDiag) {
            LibraryDiagnosticsCard(diagnostics = libraryState.diagnostics)
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                if (libraryState.isScanning) {
                    item(key = "state_loading") { HorusScreenStateCard(kind = HorusScreenStateKind.LOADING) }
                }
                libraryState.resolveAudioEmptyState()?.let { emptyState ->
                    item(key = "state_${emptyState.name}") {
                        AudioLibraryEmptyStateView(
                            emptyState = emptyState,
                            libraryState = libraryState,
                            onRequestAudioPermission = onRequestAudioPermission,
                            onScanLibrary = onScanLibrary,
                            onImportMusic = onImportMusic,
                            onClearSearchAndFilters = onClearSearchAndFilters,
                        )
                    }
                }

                if ((showQueuePanel || libraryState.selectedTab == MusicLibraryTab.PLAYLISTS) && playerState.playlist.isNotEmpty()) {
                    item(key = "queue_header") { Text(stringResource(R.string.queue_section_title, playerState.playlist.size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
                    itemsIndexed(playerState.playlist, key = { idx, item -> "q_${idx}_${item.uriString}" }) { idx, item ->
                        MusicQueueRowCard(item, idx, playerState.currentIndex, playerState.playlist.lastIndex, { onPlayTrack(idx) }, { onMoveQueueItem(idx, idx - 1) }, { onMoveQueueItem(idx, idx + 1) })
                    }
                }
                if (libraryState.filteredTracks.isNotEmpty()) {
                    val groupedMap = when (libraryState.selectedTab) {
                        MusicLibraryTab.ALBUMS -> LocalAudioLibraryFilter.groupByAlbum(libraryState.filteredTracks)
                        MusicLibraryTab.ARTISTS -> LocalAudioLibraryFilter.groupByArtist(libraryState.filteredTracks)
                        MusicLibraryTab.FOLDERS -> LocalAudioLibraryFilter.groupByFolder(libraryState.filteredTracks)
                        else -> null
                    }
                    if (groupedMap != null && selectedGroupFilter == null) {
                        items(groupedMap.entries.toList(), key = { "grp_${it.key}" }) { (name, tracks) ->
                            MusicGroupRowCard(name, tracks.size) { selectedGroupFilter = name }
                        }
                    } else {
                        val tracksToShow = if (groupedMap != null && selectedGroupFilter != null) groupedMap[selectedGroupFilter].orEmpty() else libraryState.filteredTracks
                        if (selectedGroupFilter != null) {
                            item(key = "grp_back") { TextButton(onClick = { selectedGroupFilter = null }) { Text("${stringResource(R.string.action_back)}: $selectedGroupFilter") } }
                        }
                        item(key = "tracks_header") { Text(stringResource(R.string.device_library_section_title, tracksToShow.size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
                        items(tracksToShow, key = { "track_${it.id}" }) { track -> MusicTrackRowCard(track) { onPlayLibraryTrack(track) } }
                    }
                }
                if (libraryState.searchQuery.isNotBlank() && libraryState.filteredVideos.isNotEmpty()) {
                    item(key = "uvideo_header") { Text(stringResource(R.string.unified_matching_videos, libraryState.filteredVideos.size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
                    items(libraryState.filteredVideos.take(8), key = { "uvideo_${it.id}" }) { vid -> MatchingVideoRowCard(vid, onPlayMatchingVideo) }
                }
            }
            if (fastScrollBuckets.isNotEmpty()) {
                MusicFastScrollRail(
                    buckets = fastScrollBuckets,
                    onJumpToIndex = { targetTrackIdx -> scope.launch { listState.scrollToItem((targetTrackIdx + 1).coerceAtLeast(0)) } },
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        }
    }
}
