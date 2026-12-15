package com.horus.audiocompanion.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.horus.audiocompanion.BuildConfig
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.MusicTrackItem
import com.horus.audiocompanion.data.AudioLibraryCategory
import com.horus.audiocompanion.data.LibrarySortOrder
import com.horus.audiocompanion.data.LocalAudioTrack
import com.horus.audiocompanion.data.LocalVideoItem
import com.horus.audiocompanion.data.MusicLibraryTab
import com.horus.audiocompanion.media.video.MxGestureMath
import com.horus.audiocompanion.ui.components.HorusScreenStateCard
import com.horus.audiocompanion.ui.components.HorusScreenStateKind
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.viewmodel.LibraryAudioEmptyState
import com.horus.audiocompanion.viewmodel.LibraryUiState

@Composable
internal fun MusicLibraryFilterChips(
    selectedTab: MusicLibraryTab,
    selectedCategory: AudioLibraryCategory,
    sortOrder: LibrarySortOrder,
    showDebugDiag: Boolean,
    onSelectTab: (MusicLibraryTab) -> Unit,
    onSelectCategory: (AudioLibraryCategory) -> Unit,
    onSelectSortOrder: (LibrarySortOrder) -> Unit,
    onToggleDebugDiag: () -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
        items(MusicLibraryTab.entries) { tab ->
            val tabText = when (tab) {
                MusicLibraryTab.TRACKS -> stringResource(R.string.library_tab_songs)
                MusicLibraryTab.ALBUMS -> stringResource(R.string.library_tab_albums)
                MusicLibraryTab.ARTISTS -> stringResource(R.string.library_tab_artists)
                MusicLibraryTab.FOLDERS -> stringResource(R.string.library_tab_folders)
                MusicLibraryTab.RECENTLY_ADDED -> stringResource(R.string.library_tab_recent)
                MusicLibraryTab.PLAYLISTS -> stringResource(R.string.library_tab_playlists)
            }
            FilterChip(selected = selectedTab == tab, onClick = { onSelectTab(tab) }, label = { Text(tabText) })
        }
        if (BuildConfig.DEBUG) {
            item {
                FilterChip(
                    selected = showDebugDiag,
                    onClick = onToggleDebugDiag,
                    label = { Text(stringResource(R.string.library_diag_toggle)) },
                )
            }
        }
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
        items(AudioLibraryCategory.entries) { category ->
            val catLabel = when (category) {
                AudioLibraryCategory.ALL_AUDIO -> stringResource(R.string.cat_all_audio)
                AudioLibraryCategory.MUSIC -> stringResource(R.string.cat_music)
                AudioLibraryCategory.PODCASTS -> stringResource(R.string.cat_podcasts)
                AudioLibraryCategory.AUDIOBOOKS -> stringResource(R.string.cat_audiobooks)
                AudioLibraryCategory.RECORDINGS -> stringResource(R.string.cat_recordings)
            }
            FilterChip(selected = selectedCategory == category, onClick = { onSelectCategory(category) }, label = { Text(catLabel) })
        }
        items(LibrarySortOrder.entries) { order ->
            FilterChip(selected = sortOrder == order, onClick = { onSelectSortOrder(order) }, label = { Text(sortOrderLabel(order)) })
        }
    }
}

@Composable
internal fun AudioLibraryEmptyStateView(
    emptyState: LibraryAudioEmptyState,
    libraryState: LibraryUiState,
    onRequestAudioPermission: () -> Unit,
    onScanLibrary: () -> Unit,
    onImportMusic: () -> Unit,
    onClearSearchAndFilters: () -> Unit,
) {
    when (emptyState) {
        LibraryAudioEmptyState.NO_PERMISSION -> HorusScreenStateCard(
            kind = HorusScreenStateKind.PERMISSION_NEEDED,
            title = stringResource(R.string.library_empty_no_perm_title),
            description = stringResource(R.string.library_empty_no_perm_desc),
            actionLabel = stringResource(R.string.perm_grant),
            onAction = onRequestAudioPermission,
        )
        LibraryAudioEmptyState.SCAN_FAILED -> HorusScreenStateCard(
            kind = HorusScreenStateKind.ERROR,
            title = stringResource(R.string.library_scan_error_title),
            description = libraryState.audioScanError.orEmpty(),
            actionLabel = stringResource(R.string.retry_scan),
            onAction = onScanLibrary,
        )
        LibraryAudioEmptyState.LIBRARY_EMPTY -> HorusScreenStateCard(
            kind = HorusScreenStateKind.EMPTY,
            title = stringResource(R.string.library_empty_library_title),
            description = stringResource(R.string.library_empty_library_desc),
            actionLabel = stringResource(R.string.add_local_music),
            onAction = onImportMusic,
        )
        LibraryAudioEmptyState.NO_SEARCH_RESULTS -> HorusScreenStateCard(
            kind = HorusScreenStateKind.EMPTY,
            title = stringResource(R.string.library_empty_no_results_title),
            description = stringResource(R.string.library_empty_no_results_desc, libraryState.searchQuery, libraryState.tracks.size),
            actionLabel = stringResource(R.string.clear_search_and_filters),
            onAction = onClearSearchAndFilters,
        )
    }
}

@Composable
internal fun MusicQueueRowCard(
    item: MusicTrackItem,
    index: Int,
    currentIndex: Int,
    lastIndex: Int,
    onPlay: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    Card(
        onClick = onPlay,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                .padding(HorusDesignTokens.SpaceMd),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(item.title, fontWeight = if (index == currentIndex) FontWeight.Bold else FontWeight.Normal)
                Text(item.artist, style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onMoveUp, enabled = index > 0) {
                    Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = stringResource(R.string.prev_label))
                }
                IconButton(onClick = onMoveDown, enabled = index < lastIndex) {
                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(R.string.next_label))
                }
                Text(formatTrackDurationMs(item.durationMs), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
internal fun MusicGroupRowCard(
    groupName: String,
    trackCount: Int,
    onOpenGroup: () -> Unit,
) {
    Card(
        onClick = onOpenGroup,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                .padding(HorusDesignTokens.SpaceMd),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                Icon(painter = painterResource(R.drawable.ic_music_folder), contentDescription = null)
                Text(groupName, fontWeight = FontWeight.SemiBold)
            }
            Text("$trackCount", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun MusicTrackRowCard(
    track: LocalAudioTrack,
    onPlay: () -> Unit,
) {
    Card(
        onClick = onPlay,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                .padding(HorusDesignTokens.SpaceMd),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(HorusDesignTokens.RadiusButton))
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(track.uriString)
                            .crossfade(true)
                            .build(),
                        contentDescription = track.title,
                        placeholder = painterResource(R.drawable.ic_music_album_default),
                        error = painterResource(R.drawable.ic_music_album_default),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(track.title, fontWeight = FontWeight.Medium, maxLines = 1)
                    Text("${track.artist} • ${track.folderName}", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
            Text(formatTrackDurationMs(track.durationMs), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun MatchingVideoRowCard(
    video: LocalVideoItem,
    onPlay: (Uri) -> Unit,
) {
    Card(
        onClick = { onPlay(Uri.parse(video.uriString)) },
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                .padding(HorusDesignTokens.SpaceMd),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Rounded.Movie, contentDescription = null)
                Column {
                    Text(video.title, fontWeight = FontWeight.Medium, maxLines = 1)
                    Text(
                        "${video.folderName} • ${MxGestureMath.formatDurationMs(video.durationMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                }
            }
            Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.play_pause_label))
        }
    }
}
