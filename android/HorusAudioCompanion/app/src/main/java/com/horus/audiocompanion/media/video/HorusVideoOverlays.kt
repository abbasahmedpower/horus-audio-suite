package com.horus.audiocompanion.media.video

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.HorusDspMath
import com.horus.audiocompanion.audio.HorusDspPreset
import com.horus.audiocompanion.media.iptv.HorusIptvChannel
import com.horus.audiocompanion.media.iptv.HorusIptvParser
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.OverlayColors

@Composable
internal fun IptvOverlayDrawer(
    modifier: Modifier,
    channels: List<HorusIptvChannel>,
    categories: List<String>,
    activeChannelId: String?,
    connectionLabel: String,
    epgLookup: (String?) -> String?,
    onToggleFavorite: (String) -> Unit,
    onSelectChannel: (HorusIptvChannel) -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("All") }
    var favoritesOnly by remember { mutableStateOf(false) }
    val filtered = remember(channels, selectedCategory, query, favoritesOnly) {
        HorusIptvParser.filterChannels(channels, selectedCategory, query, favoritesOnly)
    }

    Surface(
        modifier = modifier,
        color = OverlayColors.VideoDrawerBg,
        shape = RoundedCornerShape(topEnd = HorusDesignTokens.RadiusArt, bottomEnd = HorusDesignTokens.RadiusArt),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(stringResource(R.string.iptv_title), color = DarkColors.Primary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(connectionLabel, color = DarkColors.Secondary, style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_close), tint = DarkColors.OnBackground)
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.iptv_search_hint)) },
                shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                item {
                    FilterChip(selected = favoritesOnly, onClick = { favoritesOnly = !favoritesOnly }, label = { Text("★") })
                }
                items(categories) { cat ->
                    FilterChip(selected = selectedCategory == cat, onClick = { selectedCategory = cat }, label = { Text(cat) })
                }
            }
            if (filtered.isEmpty()) {
                Text(stringResource(R.string.iptv_empty_desc), color = DarkColors.OnSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            } else {
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                    items(filtered, key = { it.id }) { ch ->
                        val isCurrent = ch.id == activeChannelId
                        val nowPlaying = epgLookup(ch.tvgId)
                        Surface(
                            color = if (isCurrent) OverlayColors.VideoItemActive else DarkColors.SurfaceVariant,
                            shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                            modifier = Modifier.fillMaxWidth().clickable { onSelectChannel(ch) },
                        ) {
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                                    .padding(horizontal = HorusDesignTokens.SpaceMd, vertical = HorusDesignTokens.SpaceSm),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ch.name, color = if (isCurrent) DarkColors.Primary else DarkColors.OnBackground, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    Text(ch.groupTitle, color = DarkColors.OnSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                                    if (!nowPlaying.isNullOrBlank()) {
                                        Text(nowPlaying, color = DarkColors.Secondary, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    }
                                }
                                IconButton(onClick = { onToggleFavorite(ch.id) }) {
                                    Icon(
                                        if (ch.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                        contentDescription = ch.name,
                                        tint = if (ch.isFavorite) DarkColors.Primary else DarkColors.OnSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun HorusAudioStudioOverlayDrawer(
    modifier: Modifier,
    audioSessionId: Int,
    studioState: VideoStudioDspState,
    onToggleDsp: (Boolean) -> Unit,
    onBoostChange: (Float) -> Unit,
    onSelectPreset: (HorusDspPreset) -> Unit,
    onUpdateBand: (Int, Float) -> Unit,
    onResetEq: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(
        modifier = modifier,
        color = OverlayColors.VideoDrawerBg,
        shape = RoundedCornerShape(topStart = HorusDesignTokens.RadiusArt, bottomStart = HorusDesignTokens.RadiusArt),
    ) {
        Column(
            modifier = Modifier
                .padding(HorusDesignTokens.SpaceLg)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(stringResource(R.string.video_boost_drawer_cd), color = DarkColors.Primary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.gauge_session_fmt, audioSessionId), color = DarkColors.Secondary, style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_close), tint = DarkColors.OnBackground)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.boost_hero_title), color = DarkColors.OnBackground)
                HorusSwitch(
                    checked = studioState.dspEnabled,
                    onCheckedChange = onToggleDsp,
                    contentDescriptionLabel = stringResource(R.string.boost_master_toggle_cd),
                )
            }
            Text(
                text = stringResource(R.string.gauge_requested_fmt, studioState.boostDb),
                color = DarkColors.Primary,
                style = MaterialTheme.typography.labelSmall,
            )
            Text(
                text = stringResource(R.string.gauge_limiter_fmt, -1.0f, studioState.liveGainReductionDb),
                color = DarkColors.Secondary,
                style = MaterialTheme.typography.labelSmall,
            )
            Slider(
                value = studioState.boostDb.coerceIn(0f, 120f),
                onValueChange = onBoostChange,
                valueRange = 0f..120f,
                enabled = studioState.dspEnabled,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.sound_profiles_title), color = DarkColors.OnBackground, style = MaterialTheme.typography.titleSmall)
                OutlinedButton(onClick = onResetEq) {
                    Text(stringResource(R.string.eq_reset_flat), color = DarkColors.Primary)
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                items(HorusDspPreset.entries) { preset ->
                    FilterChip(
                        selected = studioState.selectedPreset == preset,
                        onClick = { onSelectPreset(preset) },
                        label = { Text(preset.displayName) },
                    )
                }
            }
            HorusDspMath.BAND_FREQUENCIES_HZ.forEachIndexed { idx, hz ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("${hz.toInt()}Hz", color = DarkColors.OnSurfaceVariant, modifier = Modifier.width(48.dp), style = MaterialTheme.typography.labelSmall)
                    Slider(
                        value = studioState.eqBandsDb[idx],
                        onValueChange = { onUpdateBand(idx, it) },
                        valueRange = -12f..12f,
                        enabled = studioState.dspEnabled,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${"%.1f".format(studioState.eqBandsDb[idx])}", color = DarkColors.OnBackground, modifier = Modifier.width(34.dp), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
internal fun VideoSubtitleOverlay(
    text: String,
    fontSizeSp: Float,
    bgAlpha: Float,
    bottomOffsetDp: Float,
    controlsLocked: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = DarkColors.Background.copy(alpha = bgAlpha.coerceIn(0f, 0.85f)),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusChip),
        modifier = modifier.padding(horizontal = 20.dp, vertical = (bottomOffsetDp + if (controlsLocked) 0f else 64f).dp),
    ) {
        Text(
            text = text,
            color = DarkColors.OnBackground,
            fontSize = fontSizeSp.coerceIn(14f, 32f).sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}
