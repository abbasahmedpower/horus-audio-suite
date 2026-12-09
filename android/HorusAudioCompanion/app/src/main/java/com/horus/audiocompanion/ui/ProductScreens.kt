package com.horus.audiocompanion.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.*
import com.horus.audiocompanion.bluetooth.BatteryFreshnessStatus
import com.horus.audiocompanion.bluetooth.EarbudsArtworkKind
import com.horus.audiocompanion.bluetooth.EarbudsBatteryFormatter
import com.horus.audiocompanion.bluetooth.EarbudsCatalogParser
import com.horus.audiocompanion.bluetooth.EarbudsIdentityResolver
import com.horus.audiocompanion.bluetooth.HorusConnectionState
import com.horus.audiocompanion.bluetooth.IdentityConfidence
import com.horus.audiocompanion.data.AudioLibraryCategory
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.audiocompanion.data.LibrarySortOrder
import com.horus.audiocompanion.data.LocalAudioLibraryFilter
import com.horus.audiocompanion.data.LocalAudioTrack
import com.horus.audiocompanion.data.MusicLibraryTab
import com.horus.audiocompanion.media.video.MxGestureMath
import com.horus.audiocompanion.ui.components.HorusGainHeadroomGauge
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.viewmodel.LibraryUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeProductScreen(
    snap: AuthoritativeBatterySnapshot,
    isScanning: Boolean,
    onRefresh: () -> Unit,
    onOpenSound: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenFindMyBuds: () -> Unit,
) {
    val context = LocalContext.current
    val identityResolver = remember(context) {
        EarbudsIdentityResolver(EarbudsCatalogParser.loadFromAssets(context).entries)
    }
    val resolvedIdentity = remember(snap.deviceName, snap.modelNumber, identityResolver) {
        identityResolver.resolve(
            bluetoothName = snap.deviceName,
            fastPairModelIdHex = snap.modelNumber,
        )
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val updatedText = snap.lastUpdatedEpochMs?.let { timeFmt.format(Date(it)) }
        ?: stringResource(R.string.never_updated)

    val connectionLabel = when (snap.connectionState) {
        HorusConnectionState.DISCONNECTED -> stringResource(R.string.conn_disconnected)
        HorusConnectionState.SCANNING -> stringResource(R.string.scanning_label)
        HorusConnectionState.DISCOVERED -> stringResource(R.string.conn_discovered)
        HorusConnectionState.IDENTIFIED -> stringResource(R.string.conn_identified)
        HorusConnectionState.CONNECTING -> stringResource(R.string.conn_connecting)
        HorusConnectionState.CONNECTED -> stringResource(R.string.conn_connected)
        HorusConnectionState.RECONNECTING -> stringResource(R.string.conn_reconnecting)
        HorusConnectionState.CONNECTION_LOST -> stringResource(R.string.conn_lost)
        HorusConnectionState.UNSUPPORTED -> stringResource(R.string.conn_unsupported)
        HorusConnectionState.PERMISSION_REQUIRED -> stringResource(R.string.perm_title)
        HorusConnectionState.BLUETOOTH_DISABLED -> stringResource(R.string.conn_bt_disabled)
        HorusConnectionState.UNKNOWN_ERROR -> stringResource(R.string.conn_unknown_error)
    }

    val freshnessLabel = when (snap.freshness) {
        BatteryFreshnessStatus.FRESH -> stringResource(R.string.freshness_fresh)
        BatteryFreshnessStatus.STALE -> stringResource(R.string.freshness_stale)
        BatteryFreshnessStatus.UNAVAILABLE -> stringResource(R.string.unavailable_label)
    }
    val confidenceLabel = when (snap.identityConfidence) {
        IdentityConfidence.CONFIRMED_REDMI_BUDS_4_LITE -> stringResource(R.string.id_confirmed_redmi)
        IdentityConfidence.PROBABLE_REDMI_BUDS_4_LITE -> stringResource(R.string.id_probable_redmi)
        IdentityConfidence.UNKNOWN_XIAOMI_DEVICE -> stringResource(R.string.id_unknown_xiaomi)
        IdentityConfidence.CONFLICTING_IDENTITY -> stringResource(R.string.id_conflicting)
        IdentityConfidence.UNKNOWN_BLUETOOTH_DEVICE -> stringResource(R.string.id_unknown_bt)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF1F2330)),
                                contentAlignment = Alignment.Center,
                            ) {
                                val iconRes = when (resolvedIdentity.artworkKind) {
                                    EarbudsArtworkKind.REDMI_BUDS_4_LITE -> R.drawable.ic_earbuds_redmi_4_lite
                                    EarbudsArtworkKind.GENERIC_FALLBACK -> R.drawable.ic_earbuds_generic
                                }
                                Icon(
                                    painter = painterResource(iconRes),
                                    contentDescription = resolvedIdentity.displayName,
                                    tint = Color.Unspecified,
                                    modifier = Modifier.size(36.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(resolvedIdentity.displayName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Text(
                                    text = if (resolvedIdentity.isCatalogMatch) {
                                        "${resolvedIdentity.modelId} • ${resolvedIdentity.vendorId} (${resolvedIdentity.matchedBy})"
                                    } else {
                                        confidenceLabel
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        FilledTonalButton(onClick = onRefresh, enabled = !isScanning) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh_action))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isScanning) stringResource(R.string.scanning_label) else stringResource(R.string.refresh_action))
                        }
                    }
                    Text("${stringResource(R.string.connection_state_label)}: $connectionLabel", style = MaterialTheme.typography.bodyMedium)
                    Text("${stringResource(R.string.last_updated_label)}: $updatedText ($freshnessLabel)", style = MaterialTheme.typography.bodySmall)
                    snap.lastRefreshStatus?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    }
                    snap.lastError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BatterySlotCard(
                    title = stringResource(R.string.left_earbud),
                    percent = snap.leftPercent,
                    charging = snap.leftCharging,
                    modifier = Modifier.weight(1f),
                )
                BatterySlotCard(
                    title = stringResource(R.string.right_earbud),
                    percent = snap.rightPercent,
                    charging = snap.rightCharging,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        item {
            BatterySlotCard(
                title = stringResource(R.string.charging_case),
                percent = snap.casePercent,
                charging = snap.caseCharging,
                unavailableHint = stringResource(R.string.case_unavailable_hint),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenSound, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.tab_sound))
                }
                OutlinedButton(onClick = onOpenPlayer, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.tab_player))
                }
                OutlinedButton(onClick = onOpenFindMyBuds, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.tab_find_buds))
                }
            }
        }
    }
}

@Composable
private fun BatterySlotCard(
    title: String,
    percent: Int?,
    charging: Boolean,
    modifier: Modifier = Modifier,
    unavailableHint: String? = null,
) {
    val unavailableText = stringResource(R.string.unavailable_label)
    val validPercent = percent?.takeIf { it in 0..100 }
    Card(modifier = modifier) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(
                text = EarbudsBatteryFormatter.formatPercentOrUnavailable(validPercent, unavailableText),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            if (validPercent != null) {
                Text(
                    text = if (charging) stringResource(R.string.charging_label) else stringResource(R.string.discharging_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else if (unavailableHint != null) {
                Text(unavailableHint, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun SoundProductScreen(
    playerState: MusicPlayerUiState,
    onSelectProfile: (SoundProfile) -> Unit,
    onToggleAbOriginal: (Boolean) -> Unit,
    onUpdateCustomBand: (Int, Float) -> Unit,
    onResetToFlat: () -> Unit,
    onUndoEq: () -> Unit,
    onRestoreSaved: () -> Unit,
) {
    var showAdvancedEq by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(playerState.dspScopeLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.sound_profiles_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    HorusGainHeadroomGauge(
                        requestedGainDb = playerState.maxBoostGainDb,
                        appliedGainDb = if (playerState.abCompareOriginal) 0f else playerState.maxBoostGainDb,
                        limiterReductionDb = playerState.limiterGainReductionDb,
                        audioSessionId = playerState.activeAudioSessionId,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.ab_compare_label))
                        HorusSwitch(
                            checked = playerState.abCompareOriginal,
                            onCheckedChange = onToggleAbOriginal,
                            contentDescriptionLabel = stringResource(R.string.ab_compare_label),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${stringResource(R.string.active_profile_label)}: ${if (playerState.abCompareOriginal) "Original (Bypass)" else playerState.activeProfile.displayName}",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(onClick = onResetToFlat) {
                            Text("Reset 0 dB")
                        }
                    }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SoundProfile.entries.forEach { profile ->
                    val selected = !playerState.abCompareOriginal && playerState.activeProfile == profile ||
                        (playerState.abCompareOriginal && profile == SoundProfile.ORIGINAL)
                    Card(
                        onClick = { onSelectProfile(profile) },
                        colors = CardDefaults.cardColors(
                            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(profile.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(profile.calibrationStatus, style = MaterialTheme.typography.bodySmall)
                            }
                            if (selected) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null)
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.advanced_eq_label), style = MaterialTheme.typography.titleMedium)
                HorusSwitch(
                    checked = showAdvancedEq,
                    onCheckedChange = { showAdvancedEq = it },
                    contentDescriptionLabel = stringResource(R.string.advanced_eq_label),
                )
            }
        }

        if (showAdvancedEq) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onResetToFlat, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.eq_reset_flat))
                    }
                    OutlinedButton(
                        onClick = onUndoEq,
                        enabled = playerState.canUndoEq,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.eq_undo))
                    }
                    OutlinedButton(onClick = onRestoreSaved, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.eq_restore_saved))
                    }
                }
            }
            itemsIndexed(HorusDspMath.BAND_FREQUENCIES_HZ.toList()) { idx, freq ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("${freq.toInt()} Hz: ${"%.1f".format(playerState.customBandsDb[idx])} dB", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = playerState.customBandsDb[idx],
                        onValueChange = { onUpdateCustomBand(idx, it) },
                        valueRange = -12f..12f,
                    )
                }
            }
        }
    }
}

@Composable
fun PlayerScreen(
    playerState: MusicPlayerUiState,
    libraryState: LibraryUiState,
    onRequestAudioPermission: () -> Unit,
    onScanLibrary: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onPlayLibraryTrack: (LocalAudioTrack) -> Unit,
    onImportMusic: () -> Unit,
    onPlayTrack: (Int) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onToggleRepeat: () -> Unit,
    onToggleShuffle: () -> Unit,
    onSelectLibraryTab: (MusicLibraryTab) -> Unit = {},
    onSelectAudioCategory: (AudioLibraryCategory) -> Unit = {},
    onSelectAudioSortOrder: (LibrarySortOrder) -> Unit = {},
    onClearSearchAndFilters: () -> Unit = {},
    onPlayMatchingVideo: (Uri) -> Unit = {},
    onMoveQueueItem: (Int, Int) -> Unit = { _, _ -> },
    onSetPlaybackSpeed: (Float) -> Unit = {},
    onSetSleepTimerMinutes: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    val currentTrack = playerState.playlist.getOrNull(playerState.currentIndex)
    var showQueuePanel by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var selectedGroupFilter by remember { mutableStateOf<String?>(null) }

    var artworkBitmap by remember(currentTrack?.uriString) {
        mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    }
    LaunchedEffect(currentTrack?.uriString) {
        val uri = currentTrack?.uriString
        artworkBitmap = if (uri == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                val bytes = HorusMusicPlayer.extractEmbeddedArtworkBytes(context, uri)
                if (bytes == null) {
                    null
                } else {
                    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
                }
            }
        }
    }

    if (showSleepDialog) {
        AlertDialog(
            onDismissRequest = { showSleepDialog = false },
            title = { Text("Sleep Timer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Off", 5 to "5 min", 15 to "15 min", 30 to "30 min", 60 to "60 min").forEach { (mins, label) ->
                        OutlinedButton(
                            onClick = {
                                onSetSleepTimerMinutes(mins)
                                showSleepDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSleepDialog = false }) { Text("Close") } },
        )
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (artworkBitmap != null) {
                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            ),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF1F2330)),
                        contentAlignment = Alignment.Center,
                    ) {
                        val art = artworkBitmap
                        if (art != null) {
                            Image(
                                bitmap = art,
                                contentDescription = "Embedded Album Art",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(
                                painter = painterResource(R.drawable.ic_music_album_default),
                                contentDescription = "Default Album Art",
                                tint = Color(0xFFE0B94A),
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (playerState.activeAudioSessionId > 0) {
                                "${playerState.dspScopeLabel} · Session #${playerState.activeAudioSessionId}"
                            } else {
                                playerState.dspScopeLabel
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            currentTrack?.title ?: stringResource(R.string.no_track_selected),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                        Text(
                            currentTrack?.artist ?: stringResource(R.string.import_music_hint),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                        )
                    }
                }

                val dur = playerState.durationMs.coerceAtLeast(1L).toFloat()
                Slider(
                    value = playerState.positionMs.coerceIn(0L, playerState.durationMs.coerceAtLeast(1L)).toFloat(),
                    onValueChange = { onSeek(it.toLong()) },
                    valueRange = 0f..dur,
                    enabled = currentTrack != null,
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatMs(playerState.positionMs), style = MaterialTheme.typography.labelSmall)
                    if (playerState.sleepTimerRemainingSec > 0) {
                        Text(
                            "Sleep: ${formatMs(playerState.sleepTimerRemainingSec * 1000L)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(formatMs(playerState.durationMs), style = MaterialTheme.typography.labelSmall)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onToggleShuffle) {
                        Icon(
                            painter = painterResource(R.drawable.ic_music_shuffle),
                            contentDescription = stringResource(R.string.shuffle_label),
                            tint = if (playerState.shuffleEnabled) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                        )
                    }
                    IconButton(onClick = onPrevious) { Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(R.string.prev_label)) }
                    FilledIconButton(onClick = onTogglePlayPause) {
                        Icon(
                            painter = painterResource(
                                if (playerState.isPlaying && !playerState.isPaused) R.drawable.ic_player_pause else R.drawable.ic_player_play,
                            ),
                            contentDescription = stringResource(R.string.play_pause_label),
                        )
                    }
                    IconButton(onClick = onNext) { Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.next_label)) }
                    IconButton(onClick = onToggleRepeat) {
                        Icon(
                            painter = painterResource(R.drawable.ic_music_repeat),
                            contentDescription = stringResource(R.string.repeat_label),
                            tint = if (playerState.repeatEnabled) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                        )
                    }
                }

                // Utility strip: Playback Speed, Sleep Timer, Queue toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                            val next = speeds[(speeds.indexOf(playerState.playbackSpeed) + 1) % speeds.size]
                            onSetPlaybackSpeed(next)
                        },
                    ) {
                        Icon(painter = painterResource(R.drawable.ic_player_speed), contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("${playerState.playbackSpeed}x")
                    }
                    TextButton(onClick = { showSleepDialog = true }) {
                        Icon(painter = painterResource(R.drawable.ic_music_sleep_timer), contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (playerState.sleepTimerRemainingSec > 0) "Timer ON" else "Sleep")
                    }
                    TextButton(onClick = { showQueuePanel = !showQueuePanel }) {
                        Icon(painter = painterResource(R.drawable.ic_music_queue), contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Queue (${playerState.playlist.size})")
                    }
                }

                playerState.errorMessage?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!libraryState.hasAudioPermission) {
                Button(onClick = onRequestAudioPermission, modifier = Modifier.weight(1f)) {
                    Icon(painter = painterResource(R.drawable.ic_music_folder), contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.scan_device_library))
                }
            } else {
                Button(onClick = onScanLibrary, modifier = Modifier.weight(1f), enabled = !libraryState.isScanning) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (libraryState.isScanning) R.string.scanning_library else R.string.rescan_library))
                }
            }
            OutlinedButton(onClick = onImportMusic, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.LibraryMusic, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.add_local_music))
            }
        }

        if (libraryState.hasAudioPermission || libraryState.hasVideoPermission) {
            OutlinedTextField(
                value = libraryState.searchQuery,
                onValueChange = onSearchQueryChange,
                label = { Text(stringResource(R.string.search_unified_hint)) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (libraryState.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.clear_search))
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (libraryState.hasAudioPermission) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(MusicLibraryTab.entries) { tab ->
                    FilterChip(
                        selected = libraryState.selectedTab == tab,
                        onClick = {
                            selectedGroupFilter = null
                            onSelectLibraryTab(tab)
                        },
                        label = { Text(tab.label) },
                    )
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(AudioLibraryCategory.entries) { category ->
                    val catLabel = when (category) {
                        AudioLibraryCategory.ALL_AUDIO -> stringResource(R.string.cat_all_audio)
                        AudioLibraryCategory.MUSIC -> stringResource(R.string.cat_music)
                        AudioLibraryCategory.PODCASTS -> stringResource(R.string.cat_podcasts)
                        AudioLibraryCategory.AUDIOBOOKS -> stringResource(R.string.cat_audiobooks)
                        AudioLibraryCategory.RECORDINGS -> stringResource(R.string.cat_recordings)
                    }
                    FilterChip(
                        selected = libraryState.selectedCategory == category,
                        onClick = { onSelectAudioCategory(category) },
                        label = { Text(catLabel) },
                    )
                }
                items(LibrarySortOrder.entries) { order ->
                    FilterChip(
                        selected = libraryState.audioSortOrder == order,
                        onClick = { onSelectAudioSortOrder(order) },
                        label = { Text(sortOrderLabel(order)) },
                    )
                }
            }
        }

        if (libraryState.isScanning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        libraryState.audioScanError?.let { err ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.library_scan_error_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    TextButton(onClick = onScanLibrary) {
                        Text(stringResource(R.string.retry_scan))
                    }
                }
            }
        }

        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if ((showQueuePanel || libraryState.selectedTab == MusicLibraryTab.PLAYLISTS) && playerState.playlist.isNotEmpty()) {
                item {
                    Text(
                        stringResource(R.string.queue_section_title, playerState.playlist.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                itemsIndexed(playerState.playlist) { idx, item ->
                    Card(
                        onClick = { onPlayTrack(idx) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, fontWeight = if (idx == playerState.currentIndex) FontWeight.Bold else FontWeight.Normal)
                                Text(item.artist, style = MaterialTheme.typography.bodySmall)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { onMoveQueueItem(idx, idx - 1) },
                                    enabled = idx > 0,
                                ) {
                                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move Up")
                                }
                                IconButton(
                                    onClick = { onMoveQueueItem(idx, idx + 1) },
                                    enabled = idx < playerState.playlist.lastIndex,
                                ) {
                                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move Down")
                                }
                                Text(formatMs(item.durationMs), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            if (libraryState.filteredTracks.isNotEmpty()) {
                val groupedMap: Map<String, List<LocalAudioTrack>>? = when (libraryState.selectedTab) {
                    MusicLibraryTab.ALBUMS -> LocalAudioLibraryFilter.groupByAlbum(libraryState.filteredTracks)
                    MusicLibraryTab.ARTISTS -> LocalAudioLibraryFilter.groupByArtist(libraryState.filteredTracks)
                    MusicLibraryTab.FOLDERS -> LocalAudioLibraryFilter.groupByFolder(libraryState.filteredTracks)
                    else -> null
                }

                if (groupedMap != null && selectedGroupFilter == null) {
                    items(groupedMap.entries.toList(), key = { it.key }) { (groupName, groupTracks) ->
                        Card(
                            onClick = { selectedGroupFilter = groupName },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(painter = painterResource(R.drawable.ic_music_folder), contentDescription = null)
                                    Text(groupName, fontWeight = FontWeight.SemiBold)
                                }
                                Text("${groupTracks.size} tracks", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                } else {
                    val tracksToShow = if (groupedMap != null && selectedGroupFilter != null) {
                        groupedMap[selectedGroupFilter].orEmpty()
                    } else {
                        libraryState.filteredTracks
                    }
                    if (selectedGroupFilter != null) {
                        item {
                            TextButton(onClick = { selectedGroupFilter = null }) {
                                Text("← Back to ${libraryState.selectedTab.label} ($selectedGroupFilter)")
                            }
                        }
                    }
                    item {
                        Text(
                            stringResource(R.string.device_library_section_title, tracksToShow.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    items(tracksToShow, key = { it.id }) { track ->
                        Card(
                            onClick = { onPlayLibraryTrack(track) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(track.title, fontWeight = FontWeight.Medium)
                                    Text("${track.artist} • ${track.folderName}", style = MaterialTheme.typography.bodySmall)
                                }
                                Text(formatMs(track.durationMs), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            } else if (libraryState.hasAudioPermission && libraryState.hasScannedOnce && !libraryState.isScanning && libraryState.audioScanError == null) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val hasFilter = libraryState.searchQuery.isNotBlank() ||
                                libraryState.selectedCategory != AudioLibraryCategory.ALL_AUDIO
                            Text(
                                text = if (libraryState.searchQuery.isNotBlank()) {
                                    stringResource(R.string.no_search_matches, libraryState.searchQuery)
                                } else {
                                    stringResource(R.string.no_library_tracks_found)
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (hasFilter) {
                                OutlinedButton(onClick = onClearSearchAndFilters) {
                                    Text(stringResource(R.string.clear_search_and_filters))
                                }
                            }
                        }
                    }
                }
            }

            // Unified cross-library matches: show matching Videos when searching from Music tab
            if (libraryState.searchQuery.isNotBlank() && libraryState.filteredVideos.isNotEmpty()) {
                item {
                    Text(
                        stringResource(R.string.unified_matching_videos, libraryState.filteredVideos.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                items(libraryState.filteredVideos.take(8), key = { "uvideo_${it.id}" }) { vid ->
                    Card(
                        onClick = { onPlayMatchingVideo(Uri.parse(vid.uriString)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Movie, contentDescription = null)
                                Column {
                                    Text(vid.title, fontWeight = FontWeight.Medium, maxLines = 1)
                                    Text(
                                        "${vid.folderName} • ${MxGestureMath.formatDurationMs(vid.durationMs)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                    )
                                }
                            }
                            Icon(Icons.Default.PlayArrow, contentDescription = "Play ${vid.title}")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FindMyBudsScreen(
    locatorState: AcousticLocatorUiState,
    onSelectMode: (LocatorMode) -> Unit,
    onSelectChannel: (LocatorChannel) -> Unit,
    onRefreshRoute: () -> Unit,
    onStart: (Boolean) -> Unit,
    onStop: () -> Unit,
) {
    var consented by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.find_buds_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.find_buds_subtitle), style = MaterialTheme.typography.bodySmall)
                Text(
                    "State: ${locatorState.lifecycleState.name} • Official Buzzer: ${locatorState.officialDeviceBeepCapability.name}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(locatorState.routeDescription, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    IconButton(onClick = onRefreshRoute) { Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh_action)) }
                }
                Text(stringResource(R.string.find_buds_channel_caveat), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                LocatorMode.PLAY_THROUGH_EARBUDS to "Earbuds Tone",
                LocatorMode.OFFICIAL_DEVICE_BEEP to "Device Beep",
                LocatorMode.PHONE_ALERT to "Phone Alert",
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = locatorState.selectedMode == mode,
                    onClick = { onSelectMode(mode) },
                    label = { Text(label) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LocatorChannel.entries.forEach { ch ->
                FilterChip(
                    selected = locatorState.selectedChannel == ch,
                    onClick = { onSelectChannel(ch) },
                    label = { Text(ch.name) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = consented, onCheckedChange = { consented = it })
            Text(stringResource(R.string.find_buds_safety_consent), style = MaterialTheme.typography.bodySmall)
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { onStart(consented) },
                enabled = consented && !locatorState.isPlaying,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    if (locatorState.isPlaying) "${stringResource(R.string.locating_active)} (${locatorState.remainingSeconds}s)"
                    else stringResource(R.string.start_locating),
                )
            }
            OutlinedButton(
                onClick = onStop,
                enabled = locatorState.isPlaying,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.stop_locating))
            }
        }

        locatorState.lastStopReason?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

private fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60
    val sec = totalSec % 60
    return "%d:%02d".format(min, sec)
}
