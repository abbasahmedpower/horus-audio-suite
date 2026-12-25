package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.MusicPlayerUiState
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

/**
 * Persistent mini-player bar positioned directly above the 4-tab bottom navigation bar.
 * Displays current track (or calm idle prompt), active boost badge, Play/Pause, and Next controls
 * with >= 48dp touch targets and full RTL mirroring.
 */
@Composable
fun HorusPersistentMiniPlayer(
    playerState: MusicPlayerUiState,
    boostEnabled: Boolean,
    effectiveBoostDb: Float,
    onTogglePlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onOpenLibrary: () -> Unit,
    modifier: Modifier = Modifier,
    boostedSessionActive: Boolean = false,
) {
    val activeTrack = playerState.playlist.getOrNull(playerState.currentIndex)
    val openCd = stringResource(R.string.mini_player_open_cd)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = HorusDesignTokens.SpaceMd, vertical = HorusDesignTokens.SpaceXs),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = HorusDesignTokens.ElevationCard,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                .clickable(onClick = onOpenLibrary)
                .semantics { contentDescription = openCd }
                .padding(horizontal = HorusDesignTokens.SpaceMd, vertical = HorusDesignTokens.SpaceXs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = activeTrack?.title ?: stringResource(R.string.mini_player_idle_short),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                if (boostEnabled && boostedSessionActive && effectiveBoostDb > 0.05f) {
                    Text(
                        text = stringResource(R.string.mini_player_boost_badge, effectiveBoostDb),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (activeTrack == null) {
                Text(
                    text = stringResource(R.string.mini_player_browse_action),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false,
                )
            } else {
                IconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.defaultMinSize(
                        minWidth = HorusDesignTokens.MinTouchTarget,
                        minHeight = HorusDesignTokens.MinTouchTarget,
                    ),
                ) {
                    Icon(
                        imageVector = if (playerState.isPlaying && !playerState.isPaused) {
                            Icons.Rounded.Pause
                        } else {
                            Icons.Rounded.PlayArrow
                        },
                        contentDescription = stringResource(R.string.play_pause_label),
                    )
                }
                IconButton(
                    onClick = onNextTrack,
                    modifier = Modifier.defaultMinSize(
                        minWidth = HorusDesignTokens.MinTouchTarget,
                        minHeight = HorusDesignTokens.MinTouchTarget,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = stringResource(R.string.next_label),
                    )
                }
            }
        }
    }
}
