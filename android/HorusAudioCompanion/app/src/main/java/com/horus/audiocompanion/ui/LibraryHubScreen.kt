package com.horus.audiocompanion.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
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
) {
    val segments = LibrarySegment.entries
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            segments.forEachIndexed { idx, seg ->
                SegmentedButton(
                    selected = activeSegment == seg,
                    onClick = { onSelectSegment(seg) },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = segments.size),
                    modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(seg.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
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
    }
}
