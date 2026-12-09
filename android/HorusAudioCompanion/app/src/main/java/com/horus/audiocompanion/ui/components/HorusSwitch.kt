package com.horus.audiocompanion.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.LightColors

/**
 * Custom animated HORUS Switch (fixes D7):
 * - Track color animates smoothly via `animateColorAsState` (180ms).
 * - Circular 26dp thumb slides cleanly inside the 52x32dp pill track via `animateDpAsState` + `spring`.
 * - Enforces >= 48dp x 48dp touch target, focusable state, ripple indication, and TalkBack `contentDescription`.
 */
@Composable
fun HorusSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescriptionLabel: String = if (checked) "On" else "Off",
) {
    val isDark = MaterialTheme.colorScheme.background == DarkColors.Background
    val offTrackColor = if (isDark) DarkColors.SwitchTrackOff else LightColors.SwitchTrackOff
    val onTrackColor = MaterialTheme.colorScheme.primary

    val trackColor by animateColorAsState(
        targetValue = if (checked) onTrackColor else offTrackColor,
        animationSpec = tween(durationMillis = 180),
        label = "horus_switch_track",
    )

    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 23.dp else 3.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "horus_switch_thumb",
    )

    val thumbColor by animateColorAsState(
        targetValue = if (checked) MaterialTheme.colorScheme.onPrimary else Color(0xFFFCFBF8),
        animationSpec = tween(durationMillis = 180),
        label = "horus_switch_thumb_color",
    )

    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .defaultMinSize(
                minWidth = HorusDesignTokens.MinTouchTarget,
                minHeight = HorusDesignTokens.MinTouchTarget,
            )
            .semantics(mergeDescendants = true) {
                contentDescription = contentDescriptionLabel
            }
            .focusable(enabled = enabled, interactionSource = interactionSource)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = interactionSource,
                indication = ripple(bounded = false, radius = 24.dp),
                onValueChange = onCheckedChange,
            )
            .alpha(if (enabled) 1f else 0.45f),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = HorusDesignTokens.SwitchWidth, height = HorusDesignTokens.SwitchHeight)
                .clip(RoundedCornerShape(HorusDesignTokens.RadiusPill))
                .background(trackColor),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(HorusDesignTokens.SwitchThumbSize)
                    .shadow(elevation = 2.dp, shape = CircleShape)
                    .clip(CircleShape)
                    .background(thumbColor),
            )
        }
    }
}
