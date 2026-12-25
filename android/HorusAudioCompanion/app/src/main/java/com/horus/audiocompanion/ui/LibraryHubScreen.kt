package com.horus.audiocompanion.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.MusicPlayerUiState
import com.horus.audiocompanion.data.AudioLibraryCategory
import com.horus.audiocompanion.data.LibrarySortOrder
import com.horus.audiocompanion.data.LocalAudioTrack
import com.horus.audiocompanion.data.MusicLibraryTab
import com.horus.audiocompanion.data.VideoLibraryTab
import com.horus.audiocompanion.media.iptv.HorusIptvScreen
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.viewmodel.LibraryUiState

enum class LibrarySegment(val labelRes: Int) {
    MUSIC(R.string.library_seg_music),
    VIDEO(R.string.library_seg_video),
    LIVE(R.string.library_seg_live),
}

/**
 * Tab 3 — Unified Library Hub (Music | Video | Live as clean internal segments).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryHubScreen(
    activeSegment: LibrarySegment,
    onSelectSegment: (LibrarySegment) -> Unit,
    playerState: MusicPlayerUiState,
    libraryState: LibraryUiState,
    onRequestAudioPermission: () -> Unit,
    onRequestVideoPermission: () -> Unit,
    onScanLibrary: () -> Unit,
    onScanVideos: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearchAndFilters: () -> Unit,
    onPlayLibraryTrack: (LocalAudioTrack) -> Unit,
    onImportMusic: () -> Unit,
    onPlayTrack: (Int) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onToggleRepeat: () -> Unit,
    onToggleShuffle: () -> Unit,
    onSelectLibraryTab: (MusicLibraryTab) -> Unit,
    onSelectAudioCategory: (AudioLibraryCategory) -> Unit,
    onSelectAudioSortOrder: (LibrarySortOrder) -> Unit,
    onSelectVideoTab: (VideoLibraryTab) -> Unit,
    onSelectVideoSortOrder: (LibrarySortOrder) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onSetPlaybackSpeed: (Float) -> Unit,
    onSetSleepTimerMinutes: (Int) -> Unit,
    onOpenVideoPlayer: () -> Unit,
    onPlayLocalVideo: (Uri) -> Unit,
    onPlayIptvStream: (Uri) -> Unit,
    showListDetail: Boolean = false,
    hingeGapDp: Int = 16,
    startPaneWeight: Float = 0.55f,
) {
    val segments = LibrarySegment.entries
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            segments.forEachIndexed { idx, seg ->
                SegmentedButton(
                    selected = activeSegment == seg,
                    onClick = { onSelectSegment(seg) },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = segments.size),
                    modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(
                        text = stringResource(seg.labelRes),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        val listContent: @Composable () -> Unit = {
            when (activeSegment) {
                LibrarySegment.MUSIC -> PlayerScreen(
                    playerState = playerState,
                    libraryState = libraryState,
                    onRequestAudioPermission = onRequestAudioPermission,
                    onRequestVideoPermission = onRequestVideoPermission,
                    onScanLibrary = onScanLibrary,
                    onSearchQueryChange = onSearchQueryChange,
                    onPlayLibraryTrack = onPlayLibraryTrack,
                    onImportMusic = onImportMusic,
                    onPlayTrack = onPlayTrack,
                    onTogglePlayPause = onTogglePlayPause,
                    onSeek = onSeek,
                    onNext = onNext,
                    onPrevious = onPrevious,
                    onToggleRepeat = onToggleRepeat,
                    onToggleShuffle = onToggleShuffle,
                    onSelectLibraryTab = onSelectLibraryTab,
                    onSelectAudioCategory = onSelectAudioCategory,
                    onSelectAudioSortOrder = onSelectAudioSortOrder,
                    onClearSearchAndFilters = onClearSearchAndFilters,
                    onPlayMatchingVideo = onPlayLocalVideo,
                    onMoveQueueItem = onMoveQueueItem,
                    onSetPlaybackSpeed = onSetPlaybackSpeed,
                    onSetSleepTimerMinutes = onSetSleepTimerMinutes,
                )
                LibrarySegment.VIDEO -> VideoLibraryScreen(
                    libraryState = libraryState,
                    onRequestVideoPermission = onRequestVideoPermission,
                    onOpenVideoPlayer = onOpenVideoPlayer,
                    onScanVideos = onScanVideos,
                    onSearchQueryChange = onSearchQueryChange,
                    onClearSearchAndFilters = onClearSearchAndFilters,
                    onSelectVideoTab = onSelectVideoTab,
                    onSelectVideoSortOrder = onSelectVideoSortOrder,
                    onPlayLocalVideo = onPlayLocalVideo,
                    onPlayMatchingAudioTrack = { track ->
                        onPlayLibraryTrack(track)
                        onSelectSegment(LibrarySegment.MUSIC)
                    },
                )
                LibrarySegment.LIVE -> HorusIptvScreen(
                    onPlayStreamUri = onPlayIptvStream,
                )
            }
        }

        if (showListDetail) {
            val safeStart = startPaneWeight.coerceIn(0.35f, 0.65f)
            val safeEnd = (1.0f - safeStart).coerceIn(0.35f, 0.65f)
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(hingeGapDp.coerceAtLeast(12).dp),
            ) {
                Box(modifier = Modifier.weight(safeStart).fillMaxHeight()) {
                    listContent()
                }
                LibraryDetailPane(
                    playerState = playerState,
                    activeSegment = activeSegment,
                    onTogglePlayPause = onTogglePlayPause,
                    onNext = onNext,
                    onPrevious = onPrevious,
                    onOpenVideoPlayer = onOpenVideoPlayer,
                    modifier = Modifier.weight(safeEnd).fillMaxHeight(),
                )
            }
        } else {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                listContent()
            }
        }
    }
}

@Composable
private fun LibraryDetailPane(
    playerState: MusicPlayerUiState,
    activeSegment: LibrarySegment,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onOpenVideoPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeTrack = playerState.playlist.getOrNull(playerState.currentIndex)
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.library_detail_pane_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = activeTrack?.title ?: stringResource(R.string.mini_player_idle_short),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (activeTrack != null) {
                Text(
                    text = stringResource(R.string.library_detail_queue_fmt, playerState.currentIndex + 1, playerState.playlist.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                    OutlinedButton(onClick = onPrevious) { Text(stringResource(R.string.prev_label)) }
                    OutlinedButton(onClick = onTogglePlayPause) { Text(stringResource(R.string.play_pause_label)) }
                    OutlinedButton(onClick = onNext) { Text(stringResource(R.string.next_label)) }
                }
            } else if (activeSegment == LibrarySegment.VIDEO) {
                OutlinedButton(onClick = onOpenVideoPlayer) {
                    Text(stringResource(R.string.video_open_player))
                }
            }
        }
    }
}
