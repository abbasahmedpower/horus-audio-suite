package com.horus.audiocompanion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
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
import com.horus.audiocompanion.audio.HorusDspMath
import com.horus.audiocompanion.audio.MusicPlayerUiState
import com.horus.audiocompanion.audio.SoundProfile
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

/**
 * Sound Profiles & 10-Band Parametric EQ section (split from ProductScreens.kt).
 * Embedded cleanly inside BoostHeroScreen without requiring a separate bottom navigation tab.
 */
@Composable
fun SoundProductSectionCard(
    playerState: MusicPlayerUiState,
    onSelectProfile: (SoundProfile) -> Unit,
    onToggleAbOriginal: (Boolean) -> Unit,
    onUpdateCustomBand: (Int, Float) -> Unit,
    onResetToFlat: () -> Unit,
    onUndoEq: () -> Unit,
    onRestoreSaved: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showAdvancedEq by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
        ) {
            Column(
                modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
                verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                Text(
                    text = playerState.dspScopeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(R.string.sound_profiles_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.ab_compare_label), modifier = Modifier.weight(1f))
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
                    val activeLabel = if (playerState.abCompareOriginal) {
                        SoundProfile.ORIGINAL.displayName
                    } else {
                        playerState.activeProfile.displayName
                    }
                    Text(
                        text = "${stringResource(R.string.active_profile_label)}: $activeLabel",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = onResetToFlat,
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text(stringResource(R.string.eq_reset_flat))
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
            SoundProfile.entries.forEach { profile ->
                val selected = (!playerState.abCompareOriginal && playerState.activeProfile == profile) ||
                    (playerState.abCompareOriginal && profile == SoundProfile.ORIGINAL)
                Card(
                    onClick = { onSelectProfile(profile) },
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                            .padding(HorusDesignTokens.SpaceMd),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = profile.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(text = profile.calibrationStatus, style = MaterialTheme.typography.bodySmall)
                        }
                        if (selected) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null)
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.advanced_eq_label), style = MaterialTheme.typography.titleSmall)
            HorusSwitch(
                checked = showAdvancedEq,
                onCheckedChange = { showAdvancedEq = it },
                contentDescriptionLabel = stringResource(R.string.advanced_eq_label),
            )
        }

        if (showAdvancedEq) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                OutlinedButton(
                    onClick = onResetToFlat,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.eq_reset_flat))
                }
                OutlinedButton(
                    onClick = onUndoEq,
                    enabled = playerState.canUndoEq,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.eq_undo))
                }
                OutlinedButton(
                    onClick = onRestoreSaved,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.eq_restore_saved))
                }
            }
            HorusDspMath.BAND_FREQUENCIES_HZ.forEachIndexed { idx, freq ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "${freq.toInt()} Hz: ${"%.1f".format(playerState.customBandsDb[idx])} dB",
                        style = MaterialTheme.typography.bodySmall,
                    )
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
