package com.horus.audiocompanion.ui.components

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.data.LocalVideoItem
import com.horus.audiocompanion.media.video.HorusExternalPlayerLauncher
import com.horus.audiocompanion.media.video.MxGestureMath
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.OverlayColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object VideoRowMetadataHelper {
    private val thumbCache = LruCache<String, Bitmap>(48)

    fun formatDurationBadge(durationMs: Long): String =
        MxGestureMath.formatDurationMs(durationMs.coerceAtLeast(0L))

    fun detectFormatTag(title: String, mimeType: String? = null): String {
        val lower = title.lowercase()
        return when {
            lower.endsWith(".mkv") || mimeType?.contains("matroska", true) == true -> "MKV"
            lower.endsWith(".webm") || mimeType?.contains("webm", true) == true -> "WEBM"
            lower.endsWith(".m3u8") -> "HLS"
            lower.endsWith(".ts") -> "TS"
            lower.endsWith(".avi") -> "AVI"
            lower.endsWith(".mov") -> "MOV"
            else -> "MP4"
        }
    }

    suspend fun loadThumbnail(context: android.content.Context, uriString: String): Bitmap? {
        thumbCache.get(uriString)?.let { return it }
        return withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            runCatching {
                retriever.setDataSource(context, Uri.parse(uriString))
                val bmp = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
                if (bmp != null) thumbCache.put(uriString, bmp)
                bmp
            }.getOrNull().also { runCatching { retriever.release() } }
        }
    }
}

@Composable
fun MxVideoItemCard(
    vid: LocalVideoItem,
    onPlayLocalVideo: (Uri) -> Unit,
) {
    val context = LocalContext.current
    var thumb by remember(vid.uriString) { mutableStateOf<Bitmap?>(null) }
    var menuOpen by remember { mutableStateOf(false) }

    LaunchedEffect(vid.uriString) {
        thumb = VideoRowMetadataHelper.loadThumbnail(context, vid.uriString)
    }

    Card(
        onClick = { onPlayLocalVideo(Uri.parse(vid.uriString)) },
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(HorusDesignTokens.SpaceSm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
        ) {
            Box(
                modifier = Modifier
                    .width(116.dp)
                    .height(65.dp)
                    .clip(RoundedCornerShape(HorusDesignTokens.RadiusButton))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = thumb
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = vid.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Movie,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    color = OverlayColors.ScrimDark,
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp),
                ) {
                    Text(
                        text = VideoRowMetadataHelper.formatDurationBadge(vid.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = DarkColors.OnBackground,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = vid.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(4.dp),
                    ) {
                        Text(
                            text = VideoRowMetadataHelper.detectFormatTag(vid.title),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                    Text(
                        text = vid.folderName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.defaultMinSize(HorusDesignTokens.MinTouchTarget, HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(Icons.Default.MoreVert, contentDescription = vid.title)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.video_mode_internal)) },
                        onClick = { menuOpen = false; onPlayLocalVideo(Uri.parse(vid.uriString)) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.video_mode_external)) },
                        onClick = {
                            menuOpen = false
                            HorusExternalPlayerLauncher.launchExternalPlayer(context, Uri.parse(vid.uriString))
                        },
                    )
                }
            }
        }
    }
}
