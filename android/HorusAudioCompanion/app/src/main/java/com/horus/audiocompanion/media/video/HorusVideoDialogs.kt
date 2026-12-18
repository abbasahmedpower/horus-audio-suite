package com.horus.audiocompanion.media.video

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

@Composable
internal fun VideoSubtitleDialog(
    textTracks: List<MediaTrackOption>,
    subtitleDelayMs: Long,
    onPickSubtitle: () -> Unit,
    onSelectTextTrack: (MediaTrackOption) -> Unit,
    onSubtitleDelayChange: (Long) -> Unit,
    onDismiss: () -> Unit,
    subtitleFontSizeSp: Float = 18f,
    subtitleBgAlpha: Float = 0.65f,
    subtitleBottomOffsetDp: Float = 44f,
    onSubtitleFontSizeChange: (Float) -> Unit = {},
    onSubtitleBgAlphaChange: (Float) -> Unit = {},
    onSubtitleBottomOffsetChange: (Float) -> Unit = {},
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
        title = { Text(stringResource(R.string.video_subtitles_cd)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                Button(
                    onClick = {
                        onDismiss()
                        onPickSubtitle()
                    },
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.video_open_file))
                }
                textTracks.forEach { tr ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                            .clickable {
                                onSelectTextTrack(tr)
                                onDismiss()
                            }
                            .padding(vertical = HorusDesignTokens.SpaceXs),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(tr.label)
                        if (tr.selected) Text("✓", color = MaterialTheme.colorScheme.secondary)
                    }
                }
                HorizontalDivider()
                Text(
                    text = "${"%+.1f".format(subtitleDelayMs / 1000f)} s",
                    style = MaterialTheme.typography.labelMedium,
                )
                Slider(
                    value = subtitleDelayMs.toFloat(),
                    onValueChange = { onSubtitleDelayChange(MxGestureMath.clampSubtitleOffsetMs(it.toLong())) },
                    valueRange = MxGestureMath.SUBTITLE_OFFSET_MIN_MS.toFloat()..MxGestureMath.SUBTITLE_OFFSET_MAX_MS.toFloat(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                    OutlinedButton(onClick = { onSubtitleDelayChange(MxGestureMath.clampSubtitleOffsetMs(subtitleDelayMs - 500L)) }) { Text("-0.5s") }
                    OutlinedButton(onClick = { onSubtitleDelayChange(0L) }) { Text("0.0s") }
                    OutlinedButton(onClick = { onSubtitleDelayChange(MxGestureMath.clampSubtitleOffsetMs(subtitleDelayMs + 500L)) }) { Text("+0.5s") }
                }
                HorizontalDivider()
                Text(
                    text = "${stringResource(R.string.video_subtitles_cd)}: ${subtitleFontSizeSp.toInt()}sp",
                    style = MaterialTheme.typography.labelMedium,
                )
                Slider(
                    value = subtitleFontSizeSp.coerceIn(14f, 32f),
                    onValueChange = { onSubtitleFontSizeChange(it.coerceIn(14f, 32f)) },
                    valueRange = 14f..32f,
                )
                Text(
                    text = "BG ${(subtitleBgAlpha * 100).toInt()}% • Y ${subtitleBottomOffsetDp.toInt()}dp",
                    style = MaterialTheme.typography.labelMedium,
                )
                Slider(
                    value = subtitleBgAlpha.coerceIn(0f, 0.85f),
                    onValueChange = { onSubtitleBgAlphaChange(it.coerceIn(0f, 0.85f)) },
                    valueRange = 0f..0.85f,
                )
                Slider(
                    value = subtitleBottomOffsetDp.coerceIn(12f, 120f),
                    onValueChange = { onSubtitleBottomOffsetChange(it.coerceIn(12f, 120f)) },
                    valueRange = 12f..120f,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

@Composable
internal fun VideoAudioTrackDialog(
    audioTracks: List<MediaTrackOption>,
    audioSessionId: Int,
    btAvSyncMs: Long = 0L,
    onBtAvSyncChange: (Long) -> Unit = {},
    onSelectAudioTrack: (MediaTrackOption) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
        title = { Text(stringResource(R.string.video_audio_track_cd)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                if (audioTracks.isEmpty()) {
                    Text(stringResource(R.string.gauge_session_fmt, audioSessionId))
                } else {
                    audioTracks.forEach { tr ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                                .clickable {
                                    onSelectAudioTrack(tr)
                                    onDismiss()
                                }
                                .padding(vertical = HorusDesignTokens.SpaceXs),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(tr.label)
                            if (tr.selected) Text("✓", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.video_bt_sync_fmt, btAvSyncMs),
                    style = MaterialTheme.typography.labelMedium,
                )
                Slider(
                    value = btAvSyncMs.toFloat(),
                    onValueChange = { onBtAvSyncChange(MxGestureMath.clampBtAvSyncMs(it.toLong())) },
                    valueRange = MxGestureMath.BT_AV_SYNC_MIN_MS.toFloat()..MxGestureMath.BT_AV_SYNC_MAX_MS.toFloat(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                    OutlinedButton(onClick = { onBtAvSyncChange(-200L) }) { Text("-200ms") }
                    OutlinedButton(onClick = { onBtAvSyncChange(0L) }) { Text("0ms") }
                    OutlinedButton(onClick = { onBtAvSyncChange(150L) }) { Text("+150ms") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

@Composable
internal fun VideoSpeedDialog(
    currentSpeed: Float,
    onSelectSpeed: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
        title = { Text(stringResource(R.string.video_speed_cd)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                MxGestureMath.PLAYBACK_SPEED_OPTIONS.forEach { sp ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                            .clickable {
                                onSelectSpeed(sp)
                                onDismiss()
                            }
                            .padding(vertical = HorusDesignTokens.SpaceXs),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("${sp}x")
                        if (currentSpeed == sp) Text("✓", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

@Composable
internal fun VideoErrorBanner(
    errorMessage: String,
    showTrySoftwareDecoder: Boolean,
    onTrySoftwareDecoder: () -> Unit,
    onRetry: () -> Unit = {},
    onOpenExternalPlayer: () -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier.padding(HorusDesignTokens.SpaceXl),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.video_error_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                Button(
                    onClick = onRetry,
                    modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.action_retry))
                }
                OutlinedButton(
                    onClick = onOpenExternalPlayer,
                    modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.ext_player_title))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                if (showTrySoftwareDecoder) {
                    OutlinedButton(
                        onClick = onTrySoftwareDecoder,
                        modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text(stringResource(R.string.video_try_sw_decoder))
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.action_close))
                }
            }
        }
    }
}
