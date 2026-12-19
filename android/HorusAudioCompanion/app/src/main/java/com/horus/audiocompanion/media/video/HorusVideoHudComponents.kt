package com.horus.audiocompanion.media.video

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.util.Rational
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.horus.audiocompanion.R
import com.horus.audiocompanion.media.iptv.IptvStreamConnectionState
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.OverlayColors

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
    isLandscapeLocked: Boolean = false,
    onToggleRotate: () -> Unit = {},
    showQuickActions: Boolean = false,
    onToggleQuickActions: () -> Unit = {},
    loopEnabled: Boolean = false,
    onToggleLoop: () -> Unit = {},
    abRepeatActive: Boolean = false,
    onToggleAbRepeat: () -> Unit = {},
    onOpenExternalPlayer: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val batteryPct = remember(context) {
        runCatching {
            (context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                ?.takeIf { it in 0..100 }
        }.getOrNull()
    }
    val clockStr = remember {
        java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date())
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .background(OverlayColors.ScrimDark),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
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
                    Text(title, color = DarkColors.OnBackground, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val metaText = listOfNotNull(
                        batteryPct?.let { "$it%" },
                        clockStr,
                        iptvStatus?.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    Text(
                        text = metaText,
                        color = if (iptvPlaying) DarkColors.Secondary else DarkColors.OnSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onCycleDecoder) {
                    Text(decoderPref.name, color = DarkColors.Primary, style = MaterialTheme.typography.labelMedium)
                }
                IconButton(onClick = onOpenExternalPlayer, modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget)) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = stringResource(R.string.ext_player_title), tint = DarkColors.OnBackground)
                }
                IconButton(onClick = onToggleRotate, modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget)) {
                    Icon(Icons.Rounded.ScreenRotation, contentDescription = stringResource(R.string.video_rotate_cd), tint = if (isLandscapeLocked) DarkColors.Primary else DarkColors.OnBackground)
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
                IconButton(onClick = onToggleQuickActions) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.video_quick_actions_cd), tint = if (showQuickActions) DarkColors.Primary else DarkColors.OnBackground)
                }
                IconButton(onClick = onLockControls) {
                    Icon(painter = painterResource(R.drawable.ic_player_lock), contentDescription = stringResource(R.string.video_lock_cd), tint = DarkColors.OnBackground)
                }
            }
        }
        if (showQuickActions) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = HorusDesignTokens.SpaceMd, vertical = HorusDesignTokens.SpaceXs),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                FilterChip(selected = boostHighlighted, onClick = onToggleAudioDrawer, label = { Text("Boost", maxLines = 1, softWrap = false) })
                FilterChip(selected = speedHighlighted, onClick = onOpenSpeed, label = { Text("Speed", maxLines = 1, softWrap = false) })
                FilterChip(selected = abRepeatActive, onClick = onToggleAbRepeat, label = { Text("A-B", maxLines = 1, softWrap = false) })
                FilterChip(selected = loopEnabled, onClick = onToggleLoop, label = { Text("Loop", maxLines = 1, softWrap = false) })
                FilterChip(selected = isLandscapeLocked, onClick = onToggleRotate, label = { Text("Rotate", maxLines = 1, softWrap = false) })
                FilterChip(selected = showAudioDrawer, onClick = onToggleAudioDrawer, label = { Text("EQ", maxLines = 1, softWrap = false) })
                FilterChip(selected = false, onClick = onOpenExternalPlayer, label = { Text("Ext", maxLines = 1, softWrap = false) })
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
    onTogglePlayPause: () -> Unit,
    onSeekPreview: (Long) -> Unit,
    onSeekCommit: () -> Unit,
    onCycleAspect: () -> Unit,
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
                    Icon(
                        painter = painterResource(R.drawable.ic_player_aspect),
                        contentDescription = "${stringResource(R.string.video_aspect_cd)} (${aspectMode.label})",
                        tint = DarkColors.Primary,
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
