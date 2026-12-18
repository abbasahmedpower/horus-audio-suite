package com.horus.audiocompanion.media.iptv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import kotlin.math.absoluteValue

@Composable
internal fun IptvSourceConfigCard(
    ui: IptvScreenUiState,
    onSelectMode: (IptvSourceMode) -> Unit,
    onPlaylistUrlChange: (String) -> Unit,
    onXtreamServerChange: (String) -> Unit,
    onXtreamPortChange: (String) -> Unit = {},
    onXtreamUserChange: (String) -> Unit,
    onXtreamPassChange: (String) -> Unit,
    onUserAgentChange: (String) -> Unit,
    onLoadM3u: () -> Unit,
    onImportLocalFiles: () -> Unit = {},
    onSyncXtream: () -> Unit,
    onCancelLoad: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                Icon(Icons.Rounded.LiveTv, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = stringResource(R.string.iptv_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                FilterChip(
                    selected = ui.sourceMode == IptvSourceMode.M3U,
                    onClick = { onSelectMode(IptvSourceMode.M3U) },
                    label = { Text(stringResource(R.string.iptv_add_m3u)) },
                )
                FilterChip(
                    selected = ui.sourceMode == IptvSourceMode.XTREAM,
                    onClick = { onSelectMode(IptvSourceMode.XTREAM) },
                    label = { Text(stringResource(R.string.iptv_add_xtream)) },
                )
            }

            if (ui.sourceMode == IptvSourceMode.M3U) {
                OutlinedTextField(
                    value = ui.playlistUrl,
                    onValueChange = onPlaylistUrlChange,
                    label = { Text("M3U / M3U8 URL (http/https)") },
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                val originResult = XtreamOriginNormalizer.normalize(ui.xtreamServer, ui.xtreamPort)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = ui.xtreamServer,
                        onValueChange = onXtreamServerChange,
                        label = { Text("Xtream URL (http/https)") },
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        singleLine = true,
                        modifier = Modifier.weight(2.2f),
                    )
                    OutlinedTextField(
                        value = ui.xtreamPort,
                        onValueChange = { raw -> onXtreamPortChange(raw.filter { it.isDigit() }.take(5)) },
                        label = { Text("Port") },
                        placeholder = { Text("25463") },
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (ui.xtreamServer.isNotBlank() && originResult.isFailure) {
                    Text(
                        text = originResult.exceptionOrNull()?.message ?: "Invalid host/port",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = ui.xtreamUser,
                        onValueChange = onXtreamUserChange,
                        label = { Text("User") },
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = ui.xtreamPass,
                        onValueChange = onXtreamPassChange,
                        label = { Text("Pass") },
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            OutlinedTextField(
                value = ui.customUserAgent,
                onValueChange = onUserAgentChange,
                label = { Text("User-Agent") },
                shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                if (ui.sourceMode == IptvSourceMode.M3U) {
                    Button(
                        enabled = !ui.isLoading && HorusIptvParser.isSafeStreamUrl(ui.playlistUrl),
                        onClick = onLoadM3u,
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text(stringResource(R.string.iptv_add_m3u))
                    }
                    OutlinedButton(
                        enabled = !ui.isLoading,
                        onClick = onImportLocalFiles,
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text(stringResource(R.string.iptv_import_local))
                    }
                } else {
                    val xtreamValid = XtreamOriginNormalizer.normalize(ui.xtreamServer, ui.xtreamPort).isSuccess
                    Button(
                        enabled = !ui.isLoading && xtreamValid &&
                            ui.xtreamUser.isNotBlank() && ui.xtreamPass.isNotBlank(),
                        onClick = onSyncXtream,
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text(stringResource(R.string.iptv_add_xtream))
                    }
                }
                if (ui.isLoading) {
                    OutlinedButton(
                        onClick = onCancelLoad,
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }

            if (ui.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (ui.sourceMode == IptvSourceMode.M3U && ui.parsedCount > 0) {
                    Text("${ui.parsedCount}", style = MaterialTheme.typography.labelSmall)
                }
            }
            ui.statusDetail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun IptvChannelBadge(
    title: String,
    logoUrl: String?,
    modifier: Modifier = Modifier,
) {
    val palette = listOf(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.secondary,
        MaterialTheme.colorScheme.tertiary,
    )
    val badgeColor = palette[(title.hashCode().absoluteValue) % palette.size]
    val initial = title.trim().firstOrNull()?.uppercase() ?: "?"
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(RoundedCornerShape(HorusDesignTokens.RadiusButton))
            .background(badgeColor.copy(alpha = 0.20f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = initial, color = badgeColor, fontWeight = FontWeight.Bold)
        if (!logoUrl.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(logoUrl).crossfade(true).build(),
                contentDescription = title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
internal fun IptvStreamRowCard(
    title: String,
    subtitle: String,
    isFavorite: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    logoUrl: String? = null,
) {
    Card(
        onClick = onPlay,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                .padding(horizontal = HorusDesignTokens.SpaceMd, vertical = HorusDesignTokens.SpaceSm),
            horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IptvChannelBadge(title = title, logoUrl = logoUrl)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = title,
                    )
                }
                Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.play_pause_label))
            }
        }
    }
}

@Composable
internal fun IptvProfileSwitcherBar(
    profiles: List<IptvPlaylistProfileEntity>,
    activeProfileId: String?,
    onSelectProfile: (IptvPlaylistProfileEntity) -> Unit,
) {
    if (profiles.isEmpty()) return
    androidx.compose.foundation.lazy.LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
    ) {
        items(profiles.size, key = { profiles[it].id }) { idx ->
            val prof = profiles[idx]
            FilterChip(
                selected = prof.id == activeProfileId,
                onClick = { onSelectProfile(prof) },
                label = { Text("${prof.displayName} (${prof.channelCount})") },
            )
        }
    }
}
