package com.horus.audiocompanion.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.data.LibrarySortOrder
import com.horus.audiocompanion.data.LocalAudioLibraryFilter
import com.horus.audiocompanion.data.LocalAudioTrack
import com.horus.audiocompanion.data.LocalVideoItem
import com.horus.audiocompanion.data.VideoLibraryTab
import com.horus.audiocompanion.data.VideoPermissionState
import com.horus.audiocompanion.media.video.MxGestureMath
import com.horus.audiocompanion.viewmodel.LibraryUiState

@Composable
fun VideoLibraryScreen(
    libraryState: LibraryUiState,
    onRequestVideoPermission: () -> Unit,
    onOpenVideoPlayer: () -> Unit,
    onScanVideos: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearchAndFilters: () -> Unit,
    onSelectVideoTab: (VideoLibraryTab) -> Unit,
    onSelectVideoSortOrder: (LibrarySortOrder) -> Unit,
    onPlayLocalVideo: (Uri) -> Unit,
    onPlayMatchingAudioTrack: (LocalAudioTrack) -> Unit,
) {
    var selectedVideoFolder by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when (libraryState.videoPermissionState) {
            VideoPermissionState.DENIED -> Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.video_library_perm_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        stringResource(R.string.video_library_perm_desc),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onRequestVideoPermission,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.video_perm_allow))
                        }
                        OutlinedButton(
                            onClick = onOpenVideoPlayer,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.video_open_file))
                        }
                    }
                }
            }

            VideoPermissionState.PARTIAL_ACCESS -> Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.video_partial_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            stringResource(R.string.video_partial_desc, libraryState.videos.size),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    FilledTonalButton(onClick = onRequestVideoPermission) {
                        Text(stringResource(R.string.video_select_more))
                    }
                }
            }

            VideoPermissionState.FULL_ACCESS -> Unit
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onOpenVideoPlayer,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.Movie, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.video_open_player))
            }
            if (libraryState.hasVideoPermission) {
                OutlinedButton(
                    onClick = onScanVideos,
                    enabled = !libraryState.isVideoScanning,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (libraryState.isVideoScanning) {
                            stringResource(R.string.scanning_library)
                        } else {
                            "${stringResource(R.string.rescan_library)} (${libraryState.videos.size})"
                        },
                    )
                }
            }
        }

        if (libraryState.hasVideoPermission || libraryState.hasAudioPermission) {
            OutlinedTextField(
                value = libraryState.searchQuery,
                onValueChange = onSearchQueryChange,
                label = { Text(stringResource(R.string.search_unified_hint)) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (libraryState.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.clear_search))
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (libraryState.hasVideoPermission) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(VideoLibraryTab.entries) { tab ->
                    val label = when (tab) {
                        VideoLibraryTab.VIDEOS -> stringResource(R.string.video_tab_all)
                        VideoLibraryTab.FOLDERS -> stringResource(R.string.video_tab_folders)
                    }
                    FilterChip(
                        selected = libraryState.selectedVideoTab == tab,
                        onClick = {
                            selectedVideoFolder = null
                            onSelectVideoTab(tab)
                        },
                        label = { Text(label) },
                    )
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(LibrarySortOrder.entries) { order ->
                    FilterChip(
                        selected = libraryState.videoSortOrder == order,
                        onClick = { onSelectVideoSortOrder(order) },
                        label = { Text(sortOrderLabel(order)) },
                    )
                }
            }
        }

        if (libraryState.isVideoScanning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        libraryState.videoScanError?.let { err ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.library_scan_error_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    TextButton(onClick = onScanVideos) {
                        Text(stringResource(R.string.retry_scan))
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (libraryState.hasVideoPermission) {
                val filteredVideos = libraryState.filteredVideos
                if (filteredVideos.isEmpty() && libraryState.hasScannedVideosOnce && !libraryState.isVideoScanning && libraryState.videoScanError == null) {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = if (libraryState.searchQuery.isNotBlank()) {
                                        stringResource(R.string.no_search_matches, libraryState.searchQuery)
                                    } else {
                                        stringResource(R.string.video_empty_library)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (libraryState.searchQuery.isNotBlank()) {
                                    OutlinedButton(onClick = onClearSearchAndFilters) {
                                        Text(stringResource(R.string.clear_search_and_filters))
                                    }
                                }
                            }
                        }
                    }
                } else if (libraryState.selectedVideoTab == VideoLibraryTab.FOLDERS) {
                    val foldersMap = LocalAudioLibraryFilter.groupVideosByFolder(filteredVideos)
                    val activeFolder = selectedVideoFolder
                    if (activeFolder == null) {
                        items(foldersMap.entries.toList(), key = { "vfolder_${it.key}" }) { (folderName, vids) ->
                            val totalDurationMs = vids.sumOf { it.durationMs }
                            Card(
                                onClick = { selectedVideoFolder = folderName },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Default.Folder, contentDescription = null)
                                        Column {
                                            Text(folderName, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                            Text(
                                                "${stringResource(R.string.video_folder_count, vids.size)} • ${MxGestureMath.formatDurationMs(totalDurationMs)}",
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                    }
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                }
                            }
                        }
                    } else {
                        item {
                            TextButton(onClick = { selectedVideoFolder = null }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.video_back_to_folders, activeFolder))
                            }
                        }
                        val folderVideos = foldersMap[activeFolder].orEmpty()
                        items(folderVideos, key = { "vid_${it.id}" }) { vid ->
                            VideoItemCard(vid = vid, onPlayLocalVideo = onPlayLocalVideo)
                        }
                    }
                } else {
                    items(filteredVideos, key = { "vid_${it.id}" }) { vid ->
                        VideoItemCard(vid = vid, onPlayLocalVideo = onPlayLocalVideo)
                    }
                }
            }

            // Unified cross-library matches: show matching Audio tracks when searching from Video tab
            if (libraryState.searchQuery.isNotBlank() && libraryState.filteredTracks.isNotEmpty()) {
                item {
                    Text(
                        stringResource(R.string.unified_matching_audio, libraryState.filteredTracks.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                items(libraryState.filteredTracks.take(8), key = { "uaudio_${it.id}" }) { track ->
                    Card(
                        onClick = { onPlayMatchingAudioTrack(track) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.MusicNote, contentDescription = null)
                                Column {
                                    Text(track.title, fontWeight = FontWeight.Medium, maxLines = 1)
                                    Text("${track.artist} • ${track.folderName}", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                                }
                            }
                            Text(MxGestureMath.formatDurationMs(track.durationMs), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoItemCard(
    vid: LocalVideoItem,
    onPlayLocalVideo: (Uri) -> Unit,
) {
    Card(
        onClick = { onPlayLocalVideo(Uri.parse(vid.uriString)) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(vid.title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(
                    "${vid.folderName} • ${MxGestureMath.formatDurationMs(vid.durationMs)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Icon(Icons.Default.PlayArrow, contentDescription = "Play ${vid.title}")
        }
    }
}

@Composable
internal fun sortOrderLabel(order: LibrarySortOrder): String = when (order) {
    LibrarySortOrder.TITLE_ASC -> stringResource(R.string.sort_title_asc)
    LibrarySortOrder.TITLE_DESC -> stringResource(R.string.sort_title_desc)
    LibrarySortOrder.DURATION_DESC -> stringResource(R.string.sort_duration_desc)
    LibrarySortOrder.DURATION_ASC -> stringResource(R.string.sort_duration_asc)
    LibrarySortOrder.FOLDER_ASC -> stringResource(R.string.sort_folder_asc)
}
