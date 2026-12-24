package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.audio.boost.HorusBoostPowerTier
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

/**
 * HORUS UNLEASHED — 3-Tier Power Overdrive Control Card (wired inside Tab 1 BOOST).
 * - CLEAN_STUDIO (Default, 1 effect)
 * - EXTREME_DIRECT (Single LoudnessEnhancer probing up to 6000 mB HAL ceiling)
 * - UNLEASHED_OVERDRIVE (Explicit user-responsibility opt-in: LE + EQ all-band +1500 mB + optional BassBoost)
 * Surfaces live LE_READBACK (mB), EQ all-band (+dB), active stack count, and hasControl truthfully.
 */
@Composable
fun HorusUnleashedOverdriveCard(
    sessionBrainState: SessionBrainUiState,
    bassOverdriveEnabled: Boolean,
    onSelectPowerTier: (HorusBoostPowerTier) -> Unit,
    onToggleBassOverdrive: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showDisclaimerDialog by remember { mutableStateOf(false) }
    val activeTier = sessionBrainState.boostPowerTier

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.unleashed_card_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                FilterChip(
                    selected = activeTier == HorusBoostPowerTier.CLEAN_STUDIO,
                    onClick = { onSelectPowerTier(HorusBoostPowerTier.CLEAN_STUDIO) },
                    label = { Text(stringResource(R.string.unleashed_tier_clean), maxLines = 1, softWrap = false) },
                )
                FilterChip(
                    selected = activeTier == HorusBoostPowerTier.EXTREME_DIRECT,
                    onClick = { onSelectPowerTier(HorusBoostPowerTier.EXTREME_DIRECT) },
                    label = { Text(stringResource(R.string.unleashed_tier_extreme), maxLines = 1, softWrap = false) },
                )
                FilterChip(
                    selected = activeTier == HorusBoostPowerTier.UNLEASHED_OVERDRIVE,
                    onClick = {
                        if (activeTier == HorusBoostPowerTier.UNLEASHED_OVERDRIVE) {
                            onSelectPowerTier(HorusBoostPowerTier.CLEAN_STUDIO)
                        } else {
                            showDisclaimerDialog = true
                        }
                    },
                    label = { Text(stringResource(R.string.unleashed_tier_overdrive), maxLines = 1, softWrap = false) },
                )
            }

            if (activeTier == HorusBoostPowerTier.UNLEASHED_OVERDRIVE) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.unleashed_bass_overdrive_label),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    HorusSwitch(
                        checked = bassOverdriveEnabled,
                        onCheckedChange = onToggleBassOverdrive,
                        contentDescriptionLabel = stringResource(R.string.unleashed_bass_overdrive_label),
                    )
                }
            }

            val leMb = sessionBrainState.lastReadBackGainMb ?: 0
            val eqDb = sessionBrainState.eqAllBandGainMb / 100.0f
            val halMaxText = sessionBrainState.halMaxGainMbProbed?.let { "${it} mB" } ?: "--"
            Text(
                text = stringResource(
                    R.string.unleashed_telemetry_fmt,
                    leMb,
                    eqDb,
                    sessionBrainState.activeEffectCount,
                    if (sessionBrainState.effectHasControl) "YES" else "NO",
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (activeTier == HorusBoostPowerTier.UNLEASHED_OVERDRIVE) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Text(
                text = stringResource(R.string.unleashed_hal_ceiling_fmt, halMaxText),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (showDisclaimerDialog) {
        AlertDialog(
            onDismissRequest = { showDisclaimerDialog = false },
            title = { Text(stringResource(R.string.unleashed_disclaimer_title)) },
            text = { Text(stringResource(R.string.unleashed_disclaimer_body)) },
            confirmButton = {
                Button(onClick = {
                    showDisclaimerDialog = false
                    onSelectPowerTier(HorusBoostPowerTier.UNLEASHED_OVERDRIVE)
                }) {
                    Text(stringResource(R.string.unleashed_disclaimer_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDisclaimerDialog = false }) {
                    Text(stringResource(R.string.unleashed_disclaimer_cancel))
                }
            },
        )
    }
}
