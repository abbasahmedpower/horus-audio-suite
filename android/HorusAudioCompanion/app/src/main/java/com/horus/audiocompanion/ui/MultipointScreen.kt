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
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.multipoint.LanPeerInfo
import com.horus.audiocompanion.multipoint.MultipointUiState
import com.horus.audiocompanion.ui.components.HorusSwitch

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
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.mp_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                // Visual Host Topology (Phone <-> Earbuds <-> PC)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AssistChip(
                        onClick = { onRefreshLink(hasConnectPermission) },
                        label = { Text("Phone (${state.currentCallSource})") },
                    )
                    Text("↔", fontWeight = FontWeight.Bold)
                    AssistChip(
                        onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } },
                        label = { Text(state.connectedEarbuds) },
                    )
                    Text("↔", fontWeight = FontWeight.Bold)
                    AssistChip(
                        onClick = { onRefreshLink(hasConnectPermission) },
                        label = { Text("FW Multipoint (${state.nativeMultipointStatus.name})") },
                    )
                }
                Text("Profile: ${state.selectedProfile.name} | Mode: ${state.mode.name}", style = MaterialTheme.typography.bodySmall)
                Text(
                    "Native FW Multipoint: ${state.nativeMultipointStatus.name} | Software LAN Routing: ${if (state.lanListening) "ACTIVE (${state.discoveredPeers.size} peers)" else "OFF"}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("Active Profiles: ${state.activeProfiles.joinToString("+").ifEmpty { "None" }} | Route: ${state.currentAudioRoute}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onRefreshLink(hasConnectPermission) }) { Text(stringResource(R.string.mp_refresh)) }
                    OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) {
                        Text(stringResource(R.string.mp_os_bt))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("Call Priority (Mode B)")
                    HorusSwitch(
                        checked = state.callPriorityEnabled,
                        onCheckedChange = onToggleCallPriority,
                        contentDescriptionLabel = "Call Priority (Mode B)",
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
