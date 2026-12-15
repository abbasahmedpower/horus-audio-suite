package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.MusicPlayerUiState
import com.horus.audiocompanion.audio.MusicTrackItem
import com.horus.audiocompanion.audio.RepeatMode
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

@Composable
internal fun CompactMusicNowPlayingBar(
    currentTrack: MusicTrackItem,
    playerState: MusicPlayerUiState,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleRepeat: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
                .padding(horizontal = HorusDesignTokens.SpaceMd, vertical = HorusDesignTokens.SpaceXs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(currentTrack.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(currentTrack.artist, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onToggleShuffle) {
                Icon(
                    painterResource(R.drawable.ic_music_shuffle),
                    contentDescription = stringResource(R.string.shuffle_label),
                    tint = if (playerState.shuffleEnabled) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onToggleRepeat) {
                val tint = if (playerState.repeatMode != RepeatMode.OFF) MaterialTheme.colorScheme.primary else LocalContentColor.current
                if (playerState.repeatMode == RepeatMode.REPEAT_ONE) {
                    Icon(Icons.Rounded.RepeatOne, contentDescription = stringResource(R.string.repeat_label), tint = tint, modifier = Modifier.size(18.dp))
                } else {
                    Icon(painterResource(R.drawable.ic_music_repeat), contentDescription = stringResource(R.string.repeat_label), tint = tint, modifier = Modifier.size(18.dp))
                }
            }
            IconButton(onClick = onTogglePlayPause) {
                Icon(if (playerState.isPlaying && !playerState.isPaused) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.play_pause_label))
            }
            IconButton(onClick = onNext) {
                Icon(Icons.Rounded.SkipNext, contentDescription = stringResource(R.string.next_label))
            }
            IconButton(onClick = onToggleExpand) {
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null)
            }
        }
    }
}
