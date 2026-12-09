package com.horus.audiocompanion.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.multipoint.MultipointUiState
import com.horus.audiocompanion.ui.components.HorusSwitch

@Composable
fun MultipointScreen(
    state: MultipointUiState,
    hasConnectPermission: Boolean,
    onRefreshLink: (Boolean) -> Unit,
    onToggleCallPriority: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                        label = { Text("PC (${state.nativeMultipointStatus.name})") },
                    )
                }
                Text("Profile: ${state.selectedProfile.name} | Mode: ${state.mode.name}", style = MaterialTheme.typography.bodySmall)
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
    }
}
