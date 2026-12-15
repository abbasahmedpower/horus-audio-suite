package com.horus.audiocompanion

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horus.audiocompanion.audio.AudioSessionCoordinator
import com.horus.audiocompanion.audio.HorusAudioStreamType
import com.horus.audiocompanion.audio.HorusMusicPlayer
import com.horus.audiocompanion.audio.HorusSessionBrain
import com.horus.audiocompanion.audio.MaxBoostController
import com.horus.audiocompanion.ui.theme.HorusAudioTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * Transparent, edge-to-edge external audio player bottom-sheet Activity (Phase 8 / D6).
 * - Handles ACTION_VIEW for audio MIME types with `content://` and `file://` schemes.
 * - Uses OS-granted per-URI read permission (`FLAG_GRANT_READ_URI_PERMISSION`); requires NO storage permission.
 * - Drag-to-dismiss bottom sheet + tap outside to close + mini artwork + seek + play/pause + boost shortcut.
 */
@AndroidEntryPoint
class ExternalPlayerActivity : ComponentActivity() {

    @Inject
    lateinit var musicPlayer: HorusMusicPlayer

    @Inject
    lateinit var maxBoostController: MaxBoostController

    @Inject
    lateinit var sessionCoordinator: AudioSessionCoordinator

    @Inject
    lateinit var sessionBrain: HorusSessionBrain

    private var activeUriString by mutableStateOf<String?>(null)
    private var rejectMessage by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        handleExternalAudioIntent(intent)

        setContent {
            HorusAudioTheme {
                val playerState by musicPlayer.state.collectAsStateWithLifecycle()
                val boostState by maxBoostController.state.collectAsStateWithLifecycle()
                val currentTrack = playerState.playlist.getOrNull(playerState.currentIndex)
                var dragOffsetPx by remember { mutableFloatStateOf(0f) }
                var showBoostSlider by remember { mutableStateOf(false) }
                val dismissThresholdPx = with(LocalDensity.current) { 120.dp.toPx() }

                var artworkBitmap by remember(currentTrack?.uriString) {
                    mutableStateOf<ImageBitmap?>(null)
                }
                LaunchedEffect(currentTrack?.uriString) {
                    val uri = currentTrack?.uriString
                    artworkBitmap = if (uri == null) {
                        null
                    } else {
                        withContext(Dispatchers.IO) {
                            val bytes = HorusMusicPlayer.extractEmbeddedArtworkBytes(this@ExternalPlayerActivity, uri)
                            if (bytes == null) {
                                null
                            } else {
                                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
                            }
                        }
                    }
                }

                // Transparent root: tap outside sheet dismisses immediately
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Transparent)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { finish() },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 520.dp)
                            .navigationBarsPadding()
                            .offset { IntOffset(0, dragOffsetPx.roundToInt().coerceAtLeast(0)) }
                            .pointerInput(dismissThresholdPx) {
                                detectVerticalDragGestures(
                                    onDragEnd = {
                                        if (ExternalAudioIntentResolver.shouldDismissSheet(dragOffsetPx, dismissThresholdPx)) {
                                            finish()
                                        } else {
                                            dragOffsetPx = 0f
                                        }
                                    },
                                    onDragCancel = { dragOffsetPx = 0f },
                                    onVerticalDrag = { _, dragAmount ->
                                        dragOffsetPx = (dragOffsetPx + dragAmount).coerceAtLeast(0f)
                                    },
                                )
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { /* consume taps inside sheet */ },
                        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0xF2101B2D),
                            contentColor = Color(0xFFECE7DA),
                        ),
                        border = BorderStroke(1.dp, Color(0xFFD8A93B).copy(alpha = 0.45f)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            // Drag handle
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .width(42.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFFECE7DA).copy(alpha = 0.35f)),
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xFF1F2330)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val art = artworkBitmap
                                    if (art != null) {
                                        Image(
                                            bitmap = art,
                                            contentDescription = stringResource(R.string.ext_player_art_cd),
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_music_album_default),
                                            contentDescription = stringResource(R.string.ext_player_default_art_cd),
                                            tint = Color(0xFFE0B94A),
                                            modifier = Modifier.size(30.dp),
                                        )
                                    }
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = currentTrack?.title ?: stringResource(R.string.ext_player_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = rejectMessage ?: currentTrack?.artist ?: (activeUriString ?: ""),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (rejectMessage != null) MaterialTheme.colorScheme.error else Color(0xFFA9A59A),
                                        maxLines = 1,
                                    )
                                }

                                IconButton(onClick = { finish() }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.action_close),
                                        tint = Color(0xFFA9A59A),
                                    )
                                }
                            }

                            val dur = playerState.durationMs.coerceAtLeast(1L).toFloat()
                            Slider(
                                value = playerState.positionMs.coerceIn(0L, playerState.durationMs.coerceAtLeast(1L)).toFloat(),
                                onValueChange = { musicPlayer.seekTo(it.toLong()) },
                                valueRange = 0f..dur,
                                enabled = currentTrack != null,
                                colors = SliderDefaults.colors(
                                    thumbColor = Color(0xFFD8A93B),
                                    activeTrackColor = Color(0xFFD8A93B),
                                ),
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(formatTimeMs(playerState.positionMs), style = MaterialTheme.typography.labelSmall)
                                Text(formatTimeMs(playerState.durationMs), style = MaterialTheme.typography.labelSmall)
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FilledIconButton(onClick = { musicPlayer.togglePlayPause() }) {
                                    Icon(
                                        painter = painterResource(
                                            if (playerState.isPlaying && !playerState.isPaused) {
                                                R.drawable.ic_player_pause
                                            } else {
                                                R.drawable.ic_player_play
                                            },
                                        ),
                                        contentDescription = stringResource(R.string.play_pause_label),
                                    )
                                }

                                FilledTonalButton(
                                    onClick = {
                                        val nextEnabled = !boostState.volumeBoostEnabled
                                        maxBoostController.setVolumeBoostEnabled(nextEnabled)
                                        sessionBrain.syncBoostParameters(
                                            nextEnabled,
                                            boostState.volumeBoostPercent,
                                            boostState.policyTier,
                                        )
                                        showBoostSlider = true
                                    },
                                ) {
                                    Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (boostState.volumeBoostEnabled) {
                                            stringResource(R.string.ext_player_boost_on_fmt, boostState.appliedGainDb)
                                        } else {
                                            stringResource(R.string.ext_player_boost_shortcut)
                                        },
                                    )
                                }
                            }

                            if (showBoostSlider || boostState.volumeBoostEnabled) {
                                Slider(
                                    value = boostState.volumeBoostPercent.toFloat(),
                                    onValueChange = { value ->
                                        val pct = value.toInt().coerceIn(0, 100)
                                        if (!boostState.volumeBoostEnabled && pct > 0) {
                                            maxBoostController.setVolumeBoostEnabled(true)
                                        }
                                        maxBoostController.setVolumeBoostPercent(pct)
                                        sessionBrain.syncBoostParameters(true, pct, boostState.policyTier)
                                    },
                                    valueRange = 0f..100f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color(0xFF2FB5A8),
                                        activeTrackColor = Color(0xFF2FB5A8),
                                    ),
                                )
                            }

                            playerState.errorMessage?.let { err ->
                                Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExternalAudioIntent(intent)
    }

    private fun handleExternalAudioIntent(incoming: Intent?) {
        val dataUri: Uri? = incoming?.data
        val resolution = ExternalAudioIntentResolver.resolve(
            action = incoming?.action,
            uriString = dataUri?.toString(),
            mimeType = incoming?.type,
        )
        when (resolution) {
            is ExternalAudioUriResolution.Allowed -> {
                activeUriString = resolution.uriString
                rejectMessage = null
                val uri = dataUri ?: Uri.parse(resolution.uriString)
                // Acquire HORUS music session and play directly via ContentResolver (no storage permission required)
                sessionCoordinator.acquireSession(HorusAudioStreamType.HORUS_MUSIC)
                musicPlayer.playExternalUri(uri, fallbackTitle = resolution.displayFallbackTitle)
            }
            is ExternalAudioUriResolution.Rejected -> {
                activeUriString = null
                rejectMessage = resolution.reason
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            musicPlayer.stop()
        }
        super.onDestroy()
    }

    private fun formatTimeMs(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(Locale.US, sec / 60L, sec % 60L)
    }
}
