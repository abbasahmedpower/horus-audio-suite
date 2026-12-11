package com.horus.audiocompanion.media.video

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.media.iptv.IptvStreamConnectionState
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.OverlayColors

@Composable
internal fun VideoEmptyLaunchView(
    supportedDecoders: List<String>,
    onPickVideo: () -> Unit,
    onOpenIptvDrawer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(HorusDesignTokens.Space2xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
    ) {
        Text(
            text = stringResource(R.string.app_title),
            color = DarkColors.OnBackground,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = stringResource(R.string.boost_hero_subtitle),
            color = DarkColors.Primary,
            style = MaterialTheme.typography.bodySmall,
        )
        if (supportedDecoders.isNotEmpty()) {
            Text(
                text = supportedDecoders.take(4).joinToString(),
                color = DarkColors.OnSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd)) {
            Button(
                onClick = onPickVideo,
                shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
            ) {
                Icon(Icons.Rounded.VideoFile, contentDescription = null)
                Spacer(Modifier.width(HorusDesignTokens.SpaceSm))
                Text(stringResource(R.string.video_open_file))
            }
            OutlinedButton(
                onClick = onOpenIptvDrawer,
                shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
            ) {
                Icon(painter = painterResource(R.drawable.ic_player_iptv_list), contentDescription = null, tint = DarkColors.Primary)
                Spacer(Modifier.width(HorusDesignTokens.SpaceXs))
                Text(stringResource(R.string.iptv_title), color = DarkColors.OnBackground)
            }
        }
    }
}

@Composable
internal fun VideoUnlockPill(
    onUnlock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledIconButton(
        onClick = onUnlock,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = OverlayColors.VideoHudSurface),
        modifier = modifier
            .statusBarsPadding()
            .padding(HorusDesignTokens.SpaceLg)
            .defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_player_unlock),
            contentDescription = stringResource(R.string.video_unlock_cd),
            tint = DarkColors.Primary,
        )
    }
}

@Composable
internal fun VideoTopControlBar(
    context: Context,
    title: String,
    iptvStatus: String?,
    iptvPlaying: Boolean,
    decoderPref: VideoDecoderPreference,
    showIptvDrawer: Boolean,
    showAudioDrawer: Boolean,
    boostHighlighted: Boolean,
    subtitlesHighlighted: Boolean,
    speedHighlighted: Boolean,
    onBack: () -> Unit,
    onCycleDecoder: () -> Unit,
    onToggleIptvDrawer: () -> Unit,
    onToggleAudioDrawer: () -> Unit,
    onOpenAudioTracks: () -> Unit,
    onOpenSubtitles: () -> Unit,
    onOpenSpeed: () -> Unit,
    onLockControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .background(OverlayColors.ScrimDark)
            .padding(horizontal = HorusDesignTokens.SpaceXs, vertical = HorusDesignTokens.SpaceXs),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = DarkColors.OnBackground)
            }
            Column {
                Text(title, color = DarkColors.OnBackground, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                if (!iptvStatus.isNullOrBlank()) {
                    Text(
                        text = iptvStatus,
                        color = if (iptvPlaying) DarkColors.Secondary else DarkColors.Primary,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onCycleDecoder) {
                Text(decoderPref.name, color = DarkColors.Primary, style = MaterialTheme.typography.labelMedium)
            }
            IconButton(onClick = onToggleIptvDrawer) {
                Icon(
                    painter = painterResource(R.drawable.ic_player_iptv_list),
                    contentDescription = stringResource(R.string.video_iptv_drawer_cd),
                    tint = if (showIptvDrawer) DarkColors.Primary else DarkColors.OnBackground,
                )
            }
            IconButton(onClick = onToggleAudioDrawer) {
                Icon(
                    painter = painterResource(R.drawable.ic_player_horus_boost),
                    contentDescription = stringResource(R.string.video_boost_drawer_cd),
                    tint = if (showAudioDrawer || boostHighlighted) DarkColors.Primary else DarkColors.OnBackground,
                )
            }
            IconButton(onClick = onOpenAudioTracks) {
                Icon(painter = painterResource(R.drawable.ic_player_audio_track), contentDescription = stringResource(R.string.video_audio_track_cd), tint = DarkColors.OnBackground)
            }
            IconButton(onClick = onOpenSubtitles) {
                Icon(
                    painter = painterResource(R.drawable.ic_player_subtitles),
                    contentDescription = stringResource(R.string.video_subtitles_cd),
                    tint = if (subtitlesHighlighted) DarkColors.Secondary else DarkColors.OnBackground,
                )
            }
            IconButton(onClick = onOpenSpeed) {
                Icon(
                    painter = painterResource(R.drawable.ic_player_speed),
                    contentDescription = stringResource(R.string.video_speed_cd),
                    tint = if (speedHighlighted) DarkColors.Primary else DarkColors.OnBackground,
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
            ) {
                IconButton(
                    onClick = {
                        val act = context as? Activity ?: return@IconButton
                        runCatching {
                            act.enterPictureInPictureMode(
                                PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build(),
                            )
                        }
                    },
                ) {
                    Icon(painter = painterResource(R.drawable.ic_player_pip), contentDescription = "PiP", tint = DarkColors.OnBackground)
                }
            }
            IconButton(onClick = onLockControls) {
                Icon(painter = painterResource(R.drawable.ic_player_lock), contentDescription = stringResource(R.string.video_lock_cd), tint = DarkColors.OnBackground)
            }
        }
    }
}

@Composable
internal fun VideoBottomTransportBar(
    hasVideo: Boolean,
    isPlaying: Boolean,
    activeSubtitle: String?,
    displayPositionMs: Long,
    durationMs: Long,
    aspectMode: VideoAspectMode,
    isLandscapeFullscreen: Boolean = false,
    onTogglePlayPause: () -> Unit,
    onSeekPreview: (Long) -> Unit,
    onSeekCommit: () -> Unit,
    onCycleAspect: () -> Unit,
    onToggleLandscape: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .background(OverlayColors.ScrimDark)
            .padding(horizontal = HorusDesignTokens.SpaceMd, vertical = HorusDesignTokens.SpaceSm),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
    ) {
        activeSubtitle?.let { sub ->
            Surface(color = OverlayColors.VideoHudSurface, shape = RoundedCornerShape(HorusDesignTokens.RadiusChip)) {
                Text(
                    text = sub,
                    color = DarkColors.OnBackground,
                    modifier = Modifier.padding(horizontal = HorusDesignTokens.SpaceMd, vertical = HorusDesignTokens.SpaceXs),
                )
            }
        }
        if (hasVideo) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                IconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(
                        painter = painterResource(if (isPlaying) R.drawable.ic_player_pause else R.drawable.ic_player_play),
                        contentDescription = stringResource(R.string.play_pause_label),
                        tint = DarkColors.OnBackground,
                    )
                }
                Text(MxGestureMath.formatDurationMs(displayPositionMs), color = DarkColors.OnBackground, style = MaterialTheme.typography.labelSmall)
                Slider(
                    value = displayPositionMs.coerceIn(0L, durationMs.coerceAtLeast(1L)).toFloat(),
                    onValueChange = { onSeekPreview(it.toLong()) },
                    onValueChangeFinished = onSeekCommit,
                    valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(),
                    modifier = Modifier.weight(1f),
                )
                Text(MxGestureMath.formatDurationMs(durationMs), color = DarkColors.OnSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                IconButton(
                    onClick = onCycleAspect,
                    modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(painter = painterResource(R.drawable.ic_player_aspect), contentDescription = "${stringResource(R.string.video_aspect_cd)} (${aspectMode.label})", tint = DarkColors.Primary)
                }
                IconButton(
                    onClick = onToggleLandscape,
                    modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = if (isLandscapeFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.ScreenRotation,
                        contentDescription = stringResource(if (isLandscapeFullscreen) R.string.video_exit_landscape_cd else R.string.video_rotate_landscape_cd),
                        tint = DarkColors.OnBackground,
                    )
                }
            }
        }
    }
}

@Composable
internal fun VideoGestureHud(hudText: String, modifier: Modifier = Modifier) {
    Surface(
        color = OverlayColors.VideoHudSurface,
        modifier = modifier,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
    ) {
        Text(
            text = hudText,
            color = DarkColors.OnBackground,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = HorusDesignTokens.SpaceLg, vertical = HorusDesignTokens.SpaceSm),
        )
    }
}
