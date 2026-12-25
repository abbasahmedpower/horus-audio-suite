package com.horus.audiocompanion.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.multipoint.LanPeerInfo
import com.horus.audiocompanion.multipoint.MultipointUiState
import com.horus.audiocompanion.ui.components.HorusSwitch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MultipointScreen(
    state: MultipointUiState,
    hasConnectPermission: Boolean,
    onRefreshLink: (Boolean) -> Unit,
    onToggleCallPriority: (Boolean) -> Unit,
    onToggleLanDiscovery: () -> Unit = {},
    onRequestAudioHandoff: (LanPeerInfo) -> Unit = {},
    onToggleAutoHandoffOnCall: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(modifier = Modifier.fillMaxWidth().wrapContentHeight()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.mp_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                // Responsive observed topology (never collapses vertically on narrow screens)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AssistChip(
                        onClick = { onRefreshLink(hasConnectPermission) },
                        label = {
                            Text(
                                text = stringResource(R.string.mp_primary_host_fmt, state.currentCallSource),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                    AssistChip(
                        onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } },
                        label = {
                            Text(
                                text = state.connectedEarbuds,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                    AssistChip(
                        onClick = { onRefreshLink(hasConnectPermission) },
                        label = {
                            Text(
                                text = if (state.discoveredPeers.isEmpty()) {
                                    stringResource(R.string.mp_no_secondary_device)
                                } else {
                                    stringResource(R.string.mp_secondary_count_fmt, state.discoveredPeers.size)
                                },
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
                Text(
                    text = stringResource(R.string.mp_profile_mode_fmt, state.selectedProfile.name, state.mode.name),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = stringResource(
                        R.string.mp_fw_lan_status_fmt,
                        state.nativeMultipointStatus.name,
                        if (state.lanListening) stringResource(R.string.mp_lan_active_fmt, state.discoveredPeers.size) else stringResource(R.string.mp_lan_off),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = stringResource(
                        R.string.mp_active_profiles_fmt,
                        state.activeProfiles.joinToString("+").ifEmpty { stringResource(R.string.mp_none_label) },
                        state.currentAudioRoute,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onRefreshLink(hasConnectPermission) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.mp_refresh),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    OutlinedButton(
                        onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.mp_os_bt),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.mp_call_priority_label),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    HorusSwitch(
                        checked = state.callPriorityEnabled,
                        onCheckedChange = onToggleCallPriority,
                        contentDescriptionLabel = stringResource(R.string.mp_call_priority_label),
                    )
                }
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.lan_mp_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = if (state.lanListening) {
                        stringResource(R.string.lan_mp_listening_fmt, state.lanUdpPort, state.lanTcpPort)
                    } else {
                        stringResource(R.string.lan_mp_stopped)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.lanStatusMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Button(onClick = onToggleLanDiscovery) {
                    Text(
                        stringResource(
                            if (state.lanListening) R.string.lan_mp_stop_btn else R.string.lan_mp_start_btn,
                        ),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.lan_mp_auto_handoff_label),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    HorusSwitch(
                        checked = state.pauseOnCall,
                        onCheckedChange = onToggleAutoHandoffOnCall,
                        contentDescriptionLabel = stringResource(R.string.lan_mp_auto_handoff_label),
                    )
                }
                if (state.discoveredPeers.isEmpty()) {
                    Text(
                        text = stringResource(R.string.lan_mp_no_peers),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    state.discoveredPeers.forEach { peer ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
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
                                        text = stringResource(
                                            R.string.lan_mp_peer_status_fmt,
                                            peer.hostName,
                                            peer.platform,
                                            peer.ipAddress,
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = peer.activeHeadset,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Button(onClick = { onRequestAudioHandoff(peer) }) {
                                    Text(stringResource(R.string.lan_mp_handoff_to_peer_btn))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
