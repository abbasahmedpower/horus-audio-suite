package com.horus.audiocompanion.media.video

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.OverlayColors
import kotlin.math.roundToInt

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
internal fun HorusCollapsibleQuickActionsRow(
    expanded: Boolean,
    boostActive: Boolean,
    eqActive: Boolean,
    repeatMode: VideoRepeatMode,
    isLandscapeLocked: Boolean,
    bgAudioActive: Boolean,
    nightModeActive: Boolean,
    muted: Boolean,
    sleepActive: Boolean,
    abRepeatActive: Boolean,
    speed: Float,
    onToggleExpanded: () -> Unit,
    onOpenBoost: () -> Unit,
    onOpenEq: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleRotate: () -> Unit,
    onToggleBgAudio: () -> Unit,
    onToggleNight: () -> Unit,
    onToggleMute: () -> Unit,
    onCycleSleep: () -> Unit,
    onToggleAb: () -> Unit,
    onOpenSpeed: () -> Unit,
    onSnap: () -> Unit,
    onOpenExternal: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = HorusDesignTokens.SpaceMd, vertical = HorusDesignTokens.SpaceXs),
        horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val loopIcon = if (repeatMode == VideoRepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Loop
        val loopActive = repeatMode != VideoRepeatMode.OFF
        if (!expanded) {
            QuickCircleBtn(Icons.Rounded.GraphicEq, "Boost", boostActive, onOpenBoost)
            QuickCircleBtn(Icons.Rounded.Equalizer, "EQ", eqActive, onOpenEq)
            QuickCircleBtn(loopIcon, repeatMode.label, loopActive, onCycleRepeat)
            QuickCircleBtn(Icons.Rounded.ScreenRotation, "Rotate", isLandscapeLocked, onToggleRotate)
            QuickCircleBtn(Icons.Rounded.Headphones, "Audio", bgAudioActive, onToggleBgAudio)
            QuickCircleBtn(Icons.Rounded.ChevronRight, "More", false, onToggleExpanded)
        } else {
            QuickCircleBtn(Icons.Rounded.NightsStay, "Night", nightModeActive, onToggleNight)
            QuickCircleBtn(Icons.Rounded.GraphicEq, "Boost", boostActive, onOpenBoost)
            QuickCircleBtn(Icons.AutoMirrored.Rounded.VolumeOff, "Mute", muted, onToggleMute)
            QuickCircleBtn(Icons.Rounded.Bedtime, "Sleep", sleepActive, onCycleSleep)
            QuickCircleBtn(Icons.Rounded.RepeatOne, "A-B", abRepeatActive, onToggleAb)
            QuickCircleBtn(Icons.Rounded.Speed, "${speed}X", speed != 1.0f, onOpenSpeed)
            QuickCircleBtn(Icons.Rounded.CameraAlt, "Snap", false, onSnap)
            QuickCircleBtn(Icons.Rounded.Headphones, "Audio", bgAudioActive, onToggleBgAudio)
            QuickCircleBtn(Icons.Rounded.ScreenRotation, "Rotate", isLandscapeLocked, onToggleRotate)
            QuickCircleBtn(loopIcon, repeatMode.label, loopActive, onCycleRepeat)
            QuickCircleBtn(Icons.Rounded.Equalizer, "EQ", eqActive, onOpenEq)
            QuickCircleBtn(Icons.AutoMirrored.Rounded.OpenInNew, "External", false, onOpenExternal)
            QuickCircleBtn(Icons.Rounded.ChevronLeft, "Less", true, onToggleExpanded)
        }
    }
}

@Composable
private fun QuickCircleBtn(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (active) DarkColors.Primary else OverlayColors.VideoHudSurface),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) DarkColors.OnPrimary else DarkColors.OnBackground,
                modifier = Modifier.size(19.dp),
            )
        }
        Text(
            text = label,
            color = if (active) DarkColors.Primary else DarkColors.OnBackground,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
internal fun HorusSlimSeekBar(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var trackWidthPx by remember { mutableStateOf(1) }
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-4f)
    val frac = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val density = LocalDensity.current
    val thumbSizePx = with(density) { 14.dp.toPx() }
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .height(32.dp)
            .onSizeChanged { trackWidthPx = it.width.coerceAtLeast(1) }
            .pointerInput(valueRange) {
                detectTapGestures { offset ->
                    val f = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                    onValueChange(valueRange.start + f * span)
                    onValueChangeFinished()
                }
            }
            .pointerInput(valueRange) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val f = (change.position.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                        onValueChange(valueRange.start + f * span)
                    },
                    onDragEnd = { onValueChangeFinished() },
                    onDragCancel = { onValueChangeFinished() },
                )
            },
    ) {
        Box(modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(DarkColors.OnSurfaceVariant.copy(alpha = 0.4f)))
        Box(modifier = Modifier.fillMaxWidth(frac).height(4.dp).clip(CircleShape).background(DarkColors.Primary))
        val offsetX = ((trackWidthPx - thumbSizePx) * frac).roundToInt().coerceAtLeast(0)
        Box(modifier = Modifier.offset { IntOffset(offsetX, 0) }.size(14.dp).clip(CircleShape).background(DarkColors.OnBackground))
    }
}

@Composable
internal fun VideoVerticalGestureIndicator(
    side: String,
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = OverlayColors.VideoHudSurface,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
        modifier = modifier.padding(horizontal = 24.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
        ) {
            Icon(
                imageVector = if (side == "BRIGHT") Icons.Rounded.BrightnessHigh else Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = side,
                tint = DarkColors.Primary,
                modifier = Modifier.size(20.dp),
            )
            Box(
                contentAlignment = Alignment.BottomCenter,
                modifier = Modifier.width(6.dp).height(110.dp).clip(CircleShape).background(DarkColors.OnSurfaceVariant.copy(alpha = 0.35f)),
            ) {
                Box(modifier = Modifier.fillMaxWidth().fillMaxHeight(fraction.coerceIn(0f, 1f)).clip(CircleShape).background(DarkColors.Primary))
            }
            Text("${(fraction.coerceIn(0f, 1f) * 100).roundToInt()}%", color = DarkColors.OnBackground, style = MaterialTheme.typography.labelSmall)
        }
    }
}
