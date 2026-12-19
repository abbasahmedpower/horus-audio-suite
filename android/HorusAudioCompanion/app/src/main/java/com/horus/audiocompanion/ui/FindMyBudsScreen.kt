package com.horus.audiocompanion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.AcousticLocatorUiState
import com.horus.audiocompanion.audio.FindMyCapabilityGate
import com.horus.audiocompanion.audio.LocatorChannel
import com.horus.audiocompanion.audio.LocatorMode
import com.horus.audiocompanion.audio.WhistleDiagnosticEngine
import com.horus.audiocompanion.audio.WhistleIsolationState
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

/**
 * Find My Buds Acoustic Locator card (split from ProductScreens.kt).
 */
@Composable
fun FindMyBudsCard(
    locatorState: AcousticLocatorUiState,
    onSelectMode: (LocatorMode) -> Unit,
    onSelectChannel: (LocatorChannel) -> Unit,
    onRefreshRoute: () -> Unit,
    onStart: (Boolean) -> Unit,
    onStop: () -> Unit,
    onEmergencyWhistleMute: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var consented by remember { mutableStateOf(false) }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.find_buds_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.find_buds_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = locatorState.routeDescription,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                IconButton(
                    onClick = onRefreshRoute,
                    modifier = Modifier.defaultMinSize(
                        minWidth = HorusDesignTokens.MinTouchTarget,
                        minHeight = HorusDesignTokens.MinTouchTarget,
                    ),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.refresh_action))
                }
            }
            Text(
                text = stringResource(R.string.find_buds_channel_caveat),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                LocatorMode.entries.chunked(2).forEach { rowModes ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
                    ) {
                        rowModes.forEach { mode ->
                            FilterChip(
                                selected = locatorState.selectedMode == mode,
                                onClick = { onSelectMode(mode) },
                                label = { Text(mode.name.replace('_', ' '), maxLines = 2, softWrap = true) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                LocatorChannel.entries.forEach { ch ->
                    FilterChip(
                        selected = locatorState.selectedChannel == ch,
                        onClick = { onSelectChannel(ch) },
                        label = { Text(ch.name) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
            ) {
                Checkbox(checked = consented, onCheckedChange = { consented = it })
                Text(stringResource(R.string.find_buds_safety_consent), style = MaterialTheme.typography.bodySmall)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                Button(
                    onClick = { onStart(consented) },
                    enabled = consented && !locatorState.isPlaying,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(
                        if (locatorState.isPlaying) {
                            "${stringResource(R.string.locating_active)} (${locatorState.remainingSeconds}s)"
                        } else {
                            stringResource(R.string.start_locating)
                        },
                    )
                }
                OutlinedButton(
                    onClick = onStop,
                    enabled = locatorState.isPlaying,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.stop_locating))
                }
            }
            locatorState.lastStopReason?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            HorizontalDivider()
            val caseGate = remember { FindMyCapabilityGate.evaluateCaseSounder(hasVerifiedCaseCommand = false) }
            var whistleState by remember { mutableStateOf(WhistleIsolationState()) }
            Text(stringResource(R.string.find_case_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(caseGate.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                OutlinedButton(
                    onClick = {},
                    enabled = caseGate.buttonEnabled,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.find_case_ring))
                }
                OutlinedButton(
                    onClick = {
                        onStop()
                        onEmergencyWhistleMute()
                        whistleState = WhistleDiagnosticEngine.isolateAll(whistleState)
                    },
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.whistle_emergency_mute))
                }
            }
            if (whistleState.emergencyMuted) {
                Text(
                    text = stringResource(R.string.whistle_isolated_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
