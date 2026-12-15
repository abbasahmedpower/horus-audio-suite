package com.horus.audiocompanion.media.video

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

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
