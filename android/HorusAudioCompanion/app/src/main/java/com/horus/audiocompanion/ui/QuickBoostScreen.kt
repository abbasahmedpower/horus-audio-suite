package com.horus.audiocompanion.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.MaxBoostDspState
import com.horus.audiocompanion.audio.MaxBoostUiState
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.ui.components.HorusGainHeadroomGauge
import com.horus.audiocompanion.ui.components.HorusSwitch
import java.util.Locale

@Composable
fun QuickBoostScreen(
    state: MaxBoostUiState,
    sessionBrainState: SessionBrainUiState,
    onToggleVolumeBoost: (Boolean) -> Unit,
    onVolumeBoostPercentChange: (Int) -> Unit,
    onSystemSoundPercentChange: (Int) -> Unit,
    onProbeTier3: () -> Unit,
    onOpenFullApp: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onDismissPanel: () -> Unit,
) {
    var showQuickSettings by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header: Settings gear | MaxBoost title | Close X
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { showQuickSettings = !showQuickSettings }) {
                    Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.quickboost_settings_cd))
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Image(
                        painter = painterResource(R.drawable.horus_logo),
                        contentDescription = stringResource(R.string.app_title),
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Column(horizontalAlignment = Alignment.Start) {
                        Text(
                            text = stringResource(R.string.quickboost_title),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(R.string.quickboost_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                IconButton(onClick = onDismissPanel) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.quickboost_close_cd))
                }
            }

            if (showQuickSettings) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Layers, contentDescription = null)
                                Column {
                                    Text(stringResource(R.string.overlay_toggle_title), fontWeight = FontWeight.SemiBold)
                                    Text(
                                        stringResource(R.string.overlay_toggle_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                            HorusSwitch(
                                checked = state.overlayEnabled,
                                onCheckedChange = { wantEnable ->
                                    if (wantEnable && !state.canDrawOverlays) {
                                        onRequestOverlayPermission()
                                    } else {
                                        onToggleOverlay(wantEnable)
                                    }
                                },
                                contentDescriptionLabel = stringResource(R.string.overlay_toggle_title),
                            )
                        }
                        if (!state.canDrawOverlays) {
                            OutlinedButton(
                                onClick = onRequestOverlayPermission,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.overlay_grant_permission))
                            }
                        }
                        TextButton(
                            onClick = onOpenSettings,
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text(stringResource(R.string.quickboost_more_settings))
                        }
                    }
                }
            }

            // Card 1: HORUS Player DSP Volume Boost
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                Icons.Default.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Column {
                                Text(
                                    stringResource(R.string.volume_boost_label),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    stringResource(R.string.volume_boost_scope_tag),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        HorusSwitch(
                            checked = state.volumeBoostEnabled,
                            onCheckedChange = onToggleVolumeBoost,
                            contentDescriptionLabel = stringResource(R.string.volume_boost_label),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Column {
                            Text(
                                text = "${state.volumeBoostPercent}%",
                                style = MaterialTheme.typography.displaySmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = if (state.volumeBoostEnabled) "Effective: +${"%.1f".format(Locale.US, state.appliedGainDb)} dB"
                                else "Configured (OFF • Effective: +0.0 dB)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = String.format(
                                Locale.US,
                                "Limiter %.1f dBFS",
                                state.limiterCeilingDb,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    HorusGainHeadroomGauge(
                        requestedGainDb = if (state.volumeBoostEnabled) state.appliedGainDb else 0f,
                        appliedGainDb = if (state.volumeBoostEnabled) state.appliedGainDb else 0f,
                        limiterReductionDb = 0f,
                        limiterCeilingDbtp = state.limiterCeilingDb,
                    )

                    Slider(
                        value = state.volumeBoostPercent.toFloat(),
                        onValueChange = { onVolumeBoostPercentChange(it.toInt()) },
                        valueRange = 0f..100f,
                        enabled = state.volumeBoostEnabled,
                    )

                    val statusText = when (state.dspState) {
                        MaxBoostDspState.HORUS_DSP_ACTIVE -> stringResource(R.string.dsp_state_active)
                        MaxBoostDspState.HORUS_DSP_READY_IDLE -> stringResource(R.string.dsp_state_ready_idle)
                        MaxBoostDspState.HORUS_DSP_DISABLED -> stringResource(R.string.dsp_state_disabled)
                        MaxBoostDspState.NOT_APPLIED_TO_EXTERNAL_APP -> stringResource(R.string.dsp_state_external_blocked)
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            // Card 2: System Media Volume (AudioManager.STREAM_MUSIC)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null)
                            Column {
                                Text(
                                    stringResource(R.string.system_sound_label),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    state.activeRouteLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            text = "${state.systemSoundPercent}%",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    Slider(
                        value = state.systemSoundPercent.toFloat(),
                        onValueChange = { onSystemSoundPercentChange(it.toInt()) },
                        valueRange = 0f..100f,
                        enabled = !state.systemVolumeFixed,
                    )

                    Text(
                        text = if (state.systemVolumeFixed) {
                            stringResource(R.string.system_volume_fixed_notice)
                        } else {
                            stringResource(
                                R.string.system_volume_step_notice,
                                state.systemVolumeStep,
                                state.systemVolumeMaxStep,
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Card 3: Truthful Session Brain (Tier 1..4)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "Session Brain (Active OS Streams: ${sessionBrainState.activePlaybackCount} • Route: ${sessionBrainState.activeRouteKey.outputRoute})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(sessionBrainState.tier1Status, style = MaterialTheme.typography.bodySmall)
                    Text(sessionBrainState.tier3ProbeStatus, style = MaterialTheme.typography.bodySmall)
                    Text(sessionBrainState.tier4RootStatus, style = MaterialTheme.typography.bodySmall)
                    sessionBrainState.lastSafetyReleaseNotice?.let { notice ->
                        Text(
                            notice,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                    if (sessionBrainState.perAppResults.isEmpty()) {
                        Text(
                            "External Apps: NOT_ANNOUNCED — No external app is currently detected or announcing OPEN_AUDIO_EFFECT_CONTROL_SESSION.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        sessionBrainState.perAppResults.forEach { app ->
                            Text(
                                "• ${app.formatSummaryLine()}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    OutlinedButton(onClick = onProbeTier3, modifier = Modifier.fillMaxWidth()) {
                        Text("Probe Tier 3 (Session-0 Global Mix)")
                    }
                }
            }

            // Action buttons
            Button(
                onClick = onOpenFullApp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Icon(Icons.Default.Headphones, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.open_full_horus_app), fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = onOpenPlayer,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Icon(Icons.Default.MusicNote, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.open_horus_player))
            }
        }
    }
}
