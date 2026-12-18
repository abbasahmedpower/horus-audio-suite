package com.horus.audiocompanion.media.iptv

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.horus.audiocompanion.R
import com.horus.audiocompanion.media.video.HorusVideoUriValidator
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

@Composable
internal fun IptvTopTabsBar(
    favoritesOnly: Boolean,
    gridMode: Boolean,
    onOpenDrawer: () -> Unit,
    onSelectFavorites: (Boolean) -> Unit,
    onToggleGrid: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onOpenDrawer) {
            Icon(Icons.Rounded.Menu, contentDescription = stringResource(R.string.iptv_more_sources))
        }
        TabRow(selectedTabIndex = if (favoritesOnly) 0 else 1, modifier = Modifier.weight(1f)) {
            Tab(selected = favoritesOnly, onClick = { onSelectFavorites(true) }, text = { Text(stringResource(R.string.iptv_tab_favorites)) })
            Tab(selected = !favoritesOnly, onClick = { onSelectFavorites(false) }, text = { Text(stringResource(R.string.iptv_tab_all)) })
        }
        IconButton(onClick = onToggleGrid) {
            Icon(
                imageVector = if (gridMode) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                contentDescription = stringResource(if (gridMode) R.string.iptv_view_list else R.string.iptv_view_grid),
            )
        }
    }
}

@Composable
internal fun IptvDrawerSheetContent(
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
    onToggleParental: (Boolean) -> Unit,
    onToggleRecents: (Boolean) -> Unit,
) {
    ModalDrawerSheet {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceMd),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(stringResource(R.string.iptv_more_sources), style = MaterialTheme.typography.titleMedium)
            IptvSourceConfigCard(
                ui = ui,
                onSelectMode = onSelectMode,
                onPlaylistUrlChange = onPlaylistUrlChange,
                onXtreamServerChange = onXtreamServerChange,
                onXtreamPortChange = onXtreamPortChange,
                onXtreamUserChange = onXtreamUserChange,
                onXtreamPassChange = onXtreamPassChange,
                onUserAgentChange = onUserAgentChange,
                onLoadM3u = onLoadM3u,
                onImportLocalFiles = onImportLocalFiles,
                onSyncXtream = onSyncXtream,
                onCancelLoad = onCancelLoad,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.iptv_parental_control))
                Switch(checked = ui.parentalControlEnabled, onCheckedChange = onToggleParental)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.iptv_recent))
                Switch(checked = ui.showRecentsOnly, onCheckedChange = onToggleRecents)
            }
        }
    }
}

@Composable
internal fun IptvM3uChannelListOrGrid(
    channels: List<HorusIptvChannel>,
    gridMode: Boolean,
    onPlayStreamUri: (Uri) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (gridMode) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(HorusDesignTokens.MinTouchTarget * 3),
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
        ) {
            items(channels, key = { it.id }) { ch ->
                IptvStreamRowCard(
                    title = ch.name,
                    subtitle = ch.groupTitle,
                    isFavorite = ch.isFavorite,
                    logoUrl = ch.tvgLogo,
                    onPlay = {
                        if (HorusVideoUriValidator.isSafeNetworkStreamUrl(ch.streamUrl)) {
                            HorusIptvRepository.selectActiveChannel(ch)
                            onPlayStreamUri(Uri.parse(ch.streamUrl.trim()))
                        }
                    },
                    onToggleFavorite = { HorusIptvRepository.toggleFavorite(ch.id) },
                )
            }
        }
    } else {
        LazyColumn(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
        ) {
            items(channels, key = { it.id }) { ch ->
                IptvStreamRowCard(
                    title = ch.name,
                    subtitle = ch.groupTitle,
                    isFavorite = ch.isFavorite,
                    logoUrl = ch.tvgLogo,
                    onPlay = {
                        if (HorusVideoUriValidator.isSafeNetworkStreamUrl(ch.streamUrl)) {
                            HorusIptvRepository.selectActiveChannel(ch)
                            onPlayStreamUri(Uri.parse(ch.streamUrl.trim()))
                        }
                    },
                    onToggleFavorite = { HorusIptvRepository.toggleFavorite(ch.id) },
                )
            }
        }
    }
}

@Composable
internal fun IptvXtreamChannelList(
    items: List<XtreamStreamItem>,
    onPlayItem: (XtreamStreamItem) -> Unit,
    onToggleFavorite: (XtreamStreamItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
    ) {
        items(items, key = { it.id }) { item ->
            IptvStreamRowCard(
                title = item.title,
                subtitle = item.mediaType.name,
                isFavorite = item.isFavorite,
                logoUrl = item.logoUrl,
                onPlay = { onPlayItem(item) },
                onToggleFavorite = { onToggleFavorite(item) },
            )
        }
    }
}
