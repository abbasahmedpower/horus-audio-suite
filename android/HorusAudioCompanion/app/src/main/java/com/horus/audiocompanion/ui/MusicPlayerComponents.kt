package com.horus.audiocompanion.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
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

/**
 * Modular Now-Playing card and Sleep Timer dialog (split from ProductScreens.kt).
 */
@Composable
internal fun MusicNowPlayingCard(
    playerState: MusicPlayerUiState,
    currentTrack: MusicTrackItem?,
    artworkBitmap: ImageBitmap?,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onToggleRepeat: () -> Unit,
    onCycleSpeed: () -> Unit,
    onOpenSleepDialog: () -> Unit,
    onToggleQueuePanel: () -> Unit,
    onCollapse: () -> Unit = {},
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
        colors = CardDefaults.cardColors(
            containerColor = if (artworkBitmap != null) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(HorusDesignTokens.RadiusButton))
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    if (artworkBitmap != null) {
                        Image(
                            bitmap = artworkBitmap,
                            contentDescription = currentTrack?.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_music_album_default),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(34.dp),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (playerState.activeAudioSessionId > 0) {
                            "${playerState.dspScopeLabel} • #${playerState.activeAudioSessionId}"
                        } else {
                            playerState.dspScopeLabel
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = currentTrack?.title ?: stringResource(R.string.no_track_selected),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onCollapse,
                    modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.action_close),
                    )
                }
            }
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = currentTrack?.artist ?: stringResource(R.string.import_music_hint),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val dur = playerState.durationMs.coerceAtLeast(1L).toFloat()
            Slider(
                value = playerState.positionMs.coerceIn(0L, playerState.durationMs.coerceAtLeast(1L)).toFloat(),
                onValueChange = { onSeek(it.toLong()) },
                valueRange = 0f..dur,
                enabled = currentTrack != null,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatTrackDurationMs(playerState.positionMs), style = MaterialTheme.typography.labelSmall)
                if (playerState.sleepTimerRemainingSec > 0) {
                    Text(
                        text = formatTrackDurationMs(playerState.sleepTimerRemainingSec * 1000L),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(formatTrackDurationMs(playerState.durationMs), style = MaterialTheme.typography.labelSmall)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onToggleShuffle,
                    modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_music_shuffle),
                        contentDescription = stringResource(R.string.shuffle_label),
                        tint = if (playerState.shuffleEnabled) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                    )
                }
                IconButton(
                    onClick = onPrevious,
                    modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = stringResource(R.string.prev_label))
                }
                FilledIconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(
                        painter = painterResource(
                            if (playerState.isPlaying && !playerState.isPaused) R.drawable.ic_player_pause else R.drawable.ic_player_play,
                        ),
                        contentDescription = stringResource(R.string.play_pause_label),
                    )
                }
                IconButton(
                    onClick = onNext,
                    modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = stringResource(R.string.next_label))
                }
                IconButton(
                    onClick = onToggleRepeat,
                    modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
                ) {
                    val tintColor = if (playerState.repeatMode != RepeatMode.OFF) MaterialTheme.colorScheme.primary else LocalContentColor.current
                    if (playerState.repeatMode == RepeatMode.REPEAT_ONE) {
                        Icon(
                            imageVector = Icons.Rounded.RepeatOne,
                            contentDescription = stringResource(R.string.repeat_label),
                            tint = tintColor,
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_music_repeat),
                            contentDescription = stringResource(R.string.repeat_label),
                            tint = tintColor,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onCycleSpeed,
                    modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(painter = painterResource(R.drawable.ic_player_speed), contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(HorusDesignTokens.SpaceXs))
                    Text("${playerState.playbackSpeed}x")
                }
                TextButton(
                    onClick = onOpenSleepDialog,
                    modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(painter = painterResource(R.drawable.ic_music_sleep_timer), contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(HorusDesignTokens.SpaceXs))
                    Text(if (playerState.sleepTimerRemainingSec > 0) stringResource(R.string.switch_state_on) else "0m")
                }
                TextButton(
                    onClick = onToggleQueuePanel,
                    modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(painter = painterResource(R.drawable.ic_music_queue), contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(HorusDesignTokens.SpaceXs))
                    Text(stringResource(R.string.queue_section_title, playerState.playlist.size))
                }
            }

            playerState.errorMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
internal fun SleepTimerDialog(
    onSelectMinutes: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
        title = { Text(stringResource(R.string.video_speed_cd)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                listOf(0, 5, 15, 30, 60).forEach { mins ->
                    OutlinedButton(
                        onClick = {
                            onSelectMinutes(mins)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text(if (mins == 0) stringResource(R.string.switch_state_off) else "${mins}m")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}

internal fun formatTrackDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60
    val sec = totalSec % 60
    return "%d:%02d".format(min, sec)
}
