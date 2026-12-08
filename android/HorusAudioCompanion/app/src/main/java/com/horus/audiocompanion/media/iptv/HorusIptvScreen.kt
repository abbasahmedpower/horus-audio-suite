package com.horus.audiocompanion.media.iptv

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * HORUS 9.0.0 IPTV Live Screen (M5):
 * - Zero default/pirate channel lists.
 * - Loads user-provided M3U/M3U8 URL or pasted playlist on Dispatchers.IO with progress & cancel.
 * - Categories, search, favorites; plays through HORUS video path so Path A DSP applies.
 */
@Composable
fun HorusIptvScreen(
    onPlayStreamUri: (Uri) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val repoState by HorusIptvRepository.state.collectAsState()
    var playlistUrl by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("All") }
    var favoritesOnly by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var parsedCount by remember { mutableIntStateOf(0) }
    var statusMessage by remember { mutableStateOf("أدخل رابط قائمة M3U/M3U8 الخاصة بك — لا توجد قنوات افتراضية.") }
    var loadJob by remember { mutableStateOf<Job?>(null) }

    val channels = repoState.channels
    val categories = remember(channels) { repoState.categories }
    val enriched = remember(channels, repoState.favoriteIds) { repoState.enrichedChannels }
    val visible = remember(enriched, selectedCategory, searchQuery, favoritesOnly) {
        HorusIptvParser.filterChannels(enriched, selectedCategory, searchQuery, favoritesOnly)
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.LiveTv, contentDescription = null)
                    Text("IPTV Live / مباشر (Path A DSP)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                OutlinedTextField(
                    value = playlistUrl,
                    onValueChange = { playlistUrl = it },
                    label = { Text("User M3U / M3U8 URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !isLoading && playlistUrl.isNotBlank(),
                        onClick = {
                            loadJob?.cancel()
                            isLoading = true
                            parsedCount = 0
                            statusMessage = "Loading playlist..."
                            loadJob = scope.launch {
                                val res = runCatching {
                                    val text = withContext(Dispatchers.IO) {
                                        val conn = (URL(playlistUrl.trim()).openConnection() as HttpURLConnection).apply {
                                            connectTimeout = 10_000
                                            readTimeout = 15_000
                                        }
                                        conn.inputStream.bufferedReader().use { it.readText() }
                                    }
                                    withContext(Dispatchers.Default) {
                                        HorusIptvParser.parseM3uCancellable(text) { cnt ->
                                            parsedCount = cnt
                                        }
                                    }
                                }
                                isLoading = false
                                res.onSuccess { list ->
                                    HorusIptvRepository.setChannels(list)
                                    selectedCategory = "All"
                                    statusMessage = "Loaded ${list.size} channels."
                                }.onFailure { err ->
                                    statusMessage = "Failed to load playlist: ${err.message ?: err.javaClass.simpleName}"
                                }
                            }
                        },
                    ) {
                        Text("Load M3U")
                    }
                    if (isLoading) {
                        OutlinedButton(onClick = {
                            loadJob?.cancel()
                            isLoading = false
                            statusMessage = "Cancelled."
                        }) {
                            Text("Cancel")
                        }
                    }
                }
                if (isLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("Parsed $parsedCount channels...", style = MaterialTheme.typography.labelSmall)
                }
                Text(statusMessage, style = MaterialTheme.typography.bodySmall)
            }
        }

        if (channels.isNotEmpty()) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Search channels...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    FilterChip(
                        selected = favoritesOnly,
                        onClick = { favoritesOnly = !favoritesOnly },
                        label = { Text("Favorites") },
                    )
                }
                items(categories) { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat) },
                    )
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visible, key = { it.id }) { ch ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(ch.name, fontWeight = FontWeight.SemiBold)
                                Text(ch.groupTitle, style = MaterialTheme.typography.labelSmall)
                            }
                            Row {
                                IconButton(onClick = {
                                    HorusIptvRepository.toggleFavorite(ch.id)
                                }) {
                                    Icon(
                                        if (ch.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = "Favorite",
                                    )
                                }
                                IconButton(onClick = {
                                    HorusIptvRepository.selectActiveChannel(ch)
                                    onPlayStreamUri(Uri.parse(ch.streamUrl))
                                }) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = "Play ${ch.name}")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
