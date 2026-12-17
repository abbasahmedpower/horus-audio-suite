package com.horus.audiocompanion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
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
import com.horus.audiocompanion.audio.MaskingSoundKind
import com.horus.audiocompanion.audio.NoiseCompensationUiState
import com.horus.audiocompanion.audio.TransparencyUiState
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import kotlin.math.roundToInt

enum class HorusNoiseControlMode {
    NORMAL,
    HARDWARE_ANC,
    VIRTUAL_ANC,
    AMBIENT_PASSTHROUGH,
}

/**
 * Deliverable 4 Honest Noise & Ambient Passthrough Control Card:
 * - Strictly separates Hardware ANC from HORUS Virtual Noise Control & Ambient Passthrough.
 * - Shows explicit choice sheet when hardware ANC is supported, or 1-tap Virtual ANC fallback notice when unsupported.
 */
@Composable
fun HorusNoiseControlCard(
    hardwareAncSupported: Boolean = false,
    hardwareTransparencySupported: Boolean = false,
    isLowLatencyWiredRoute: Boolean = false,
    transparencyState: TransparencyUiState = TransparencyUiState(),
    noiseCompensationState: NoiseCompensationUiState = NoiseCompensationUiState(),
    onStartTransparency: () -> Unit = {},
    onStopTransparency: () -> Unit = {},
    onStartVirtualAnc: () -> Unit = {},
    onStopVirtualAnc: () -> Unit = {},
    onMaskingChange: (MaskingSoundKind, Float) -> Unit = { _, _ -> },
    onVoiceClarityChange: (Boolean) -> Unit = {},
    onRequestMicPermission: () -> Unit = {},
    onRequestTransparencyMicPermission: () -> Unit = onRequestMicPermission,
    onTransparencyGainChange: (Float) -> Unit = {},
    onTransparencyWindFilterChange: (Boolean) -> Unit = {},
    onTransparencyMuteChange: (Boolean) -> Unit = {},
) {
    var showAncChoiceDialog by remember { mutableStateOf(false) }
    var showUnsupportedAncNotice by remember { mutableStateOf(false) }
    var hardwareAncActive by remember { mutableStateOf(false) }

    val activeMode = when {
        transparencyState.isEnabled -> HorusNoiseControlMode.AMBIENT_PASSTHROUGH
        noiseCompensationState.isEnabled -> HorusNoiseControlMode.VIRTUAL_ANC
        hardwareAncActive && hardwareAncSupported -> HorusNoiseControlMode.HARDWARE_ANC
        else -> HorusNoiseControlMode.NORMAL
    }

    if (showAncChoiceDialog) {
        AlertDialog(
            onDismissRequest = { showAncChoiceDialog = false },
            title = { Text(stringResource(R.string.anc_choice_title)) },
            text = { Text(stringResource(R.string.noise_ctrl_hw_anc_supported)) },
            confirmButton = {
                Button(
                    onClick = {
                        showAncChoiceDialog = false
                        onStopTransparency()
                        onStopVirtualAnc()
                        hardwareAncActive = true
                    },
                ) {
                    Text(stringResource(R.string.anc_choice_hw_btn))
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        showAncChoiceDialog = false
                        hardwareAncActive = false
                        onStopTransparency()
                        if (!noiseCompensationState.hasMicPermission) {
                            onRequestMicPermission()
                        } else {
                            onStartVirtualAnc()
                        }
                    },
                ) {
                    Text(stringResource(R.string.anc_choice_virtual_btn))
                }
            },
        )
    }

    // Always surface real refusal reasons (mic denied / speaker-only / AudioRecord init) — never fail silently.
    val refusalError = transparencyState.refusalReason?.takeIf { !transparencyState.isEnabled }
    val statusText = when {
        noiseCompensationState.isEnabled && refusalError == null -> stringResource(
            R.string.anc_virtual_active_fmt,
            noiseCompensationState.ambientAWeightedDbfs,
            noiseCompensationState.smoothedLiftDb,
        )
        transparencyState.isEnabled -> if (transparencyState.softwarePipelineMedianMs > 0.0) {
            stringResource(
                R.string.transparency_cycle_stats_fmt,
                transparencyState.statusMessage,
                transparencyState.softwarePipelineMedianMs,
                transparencyState.underruns,
            )
        } else {
            transparencyState.statusMessage
        }
        transparencyState.isSuspendedForInterruption -> transparencyState.statusMessage
        refusalError != null -> refusalError
        noiseCompensationState.isEnabled -> stringResource(
            R.string.anc_virtual_active_fmt,
            noiseCompensationState.ambientAWeightedDbfs,
            noiseCompensationState.smoothedLiftDb,
        )
        hardwareAncActive && hardwareAncSupported -> stringResource(R.string.noise_ctrl_hw_anc_supported)
        hardwareAncSupported -> stringResource(R.string.noise_ctrl_hw_anc_supported)
        else -> stringResource(R.string.noise_ctrl_default_honest)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.noise_ctrl_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                FilterChip(
                    selected = activeMode == HorusNoiseControlMode.NORMAL,
                    onClick = {
                        showUnsupportedAncNotice = false
                        hardwareAncActive = false
                        onStopTransparency()
                        onStopVirtualAnc()
                    },
                    label = { Text(stringResource(R.string.noise_ctrl_normal)) },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = activeMode == HorusNoiseControlMode.HARDWARE_ANC || activeMode == HorusNoiseControlMode.VIRTUAL_ANC,
                    onClick = {
                        if (hardwareAncSupported) {
                            showAncChoiceDialog = true
                        } else if (noiseCompensationState.isEnabled) {
                            showUnsupportedAncNotice = false
                            onStopVirtualAnc()
                        } else {
                            showUnsupportedAncNotice = true
                            onStopTransparency()
                            if (!noiseCompensationState.hasMicPermission) {
                                onRequestMicPermission()
                            } else {
                                onStartVirtualAnc()
                            }
                        }
                    },
                    label = { Text(stringResource(R.string.anc_chip_label)) },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = activeMode == HorusNoiseControlMode.AMBIENT_PASSTHROUGH,
                    // Always selectable — software Transparency is NOT gated on hardware ambient support.
                    enabled = true,
                    onClick = {
                        showUnsupportedAncNotice = false
                        hardwareAncActive = false
                        // Do NOT fire a separate stop-virtual service intent here: ExclusiveMicOwner /
                        // ActiveMicCoordinator stop Virtual Noise Shield before starting Transparency.
                        // A parallel ACTION_STOP_VIRTUAL_ANC can race and tear down a just-started session.
                        if (transparencyState.isEnabled || transparencyState.isSuspendedForInterruption) {
                            onStopTransparency()
                        } else if (!transparencyState.hasMicPermission) {
                            onRequestTransparencyMicPermission()
                        } else {
                            onStartTransparency()
                        }
                    },
                    label = {
                        Text(
                            stringResource(
                                if (transparencyState.isEnabled) R.string.noise_ctrl_passthrough_on
                                else R.string.noise_ctrl_passthrough,
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            if (showUnsupportedAncNotice && !hardwareAncSupported && !noiseCompensationState.isEnabled) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
                ) {
                    Column(
                        modifier = Modifier.padding(HorusDesignTokens.SpaceMd),
                        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
                    ) {
                        Text(
                            text = stringResource(R.string.anc_unsupported_notice),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(
                            onClick = {
                                onStopTransparency()
                                if (!noiseCompensationState.hasMicPermission) {
                                    onRequestMicPermission()
                                } else {
                                    showUnsupportedAncNotice = false
                                    onStartVirtualAnc()
                                }
                            },
                        ) {
                            Text(stringResource(R.string.anc_activate_virtual_btn))
                        }
                    }
                }
            }

            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (refusalError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (noiseCompensationState.isEnabled) {
                if (isLowLatencyWiredRoute) {
                    Text(
                        text = stringResource(R.string.anc_virtual_usb_lms_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = stringResource(R.string.anc_masking_title),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
                ) {
                    FilterChip(
                        selected = noiseCompensationState.maskingKind == MaskingSoundKind.OFF,
                        onClick = { onMaskingChange(MaskingSoundKind.OFF, 0f) },
                        label = { Text(stringResource(R.string.anc_masking_off)) },
                        modifier = Modifier.weight(1f),
                    )
                    FilterChip(
                        selected = noiseCompensationState.maskingKind == MaskingSoundKind.BROWN,
                        onClick = {
                            val lvl = if (noiseCompensationState.maskingLevel > 0.01f) noiseCompensationState.maskingLevel else 0.12f
                            onMaskingChange(MaskingSoundKind.BROWN, lvl)
                        },
                        label = { Text(stringResource(R.string.anc_masking_brown)) },
                        modifier = Modifier.weight(1f),
                    )
                    FilterChip(
                        selected = noiseCompensationState.maskingKind == MaskingSoundKind.PINK,
                        onClick = {
                            val lvl = if (noiseCompensationState.maskingLevel > 0.01f) noiseCompensationState.maskingLevel else 0.12f
                            onMaskingChange(MaskingSoundKind.PINK, lvl)
                        },
                        label = { Text(stringResource(R.string.anc_masking_pink)) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (noiseCompensationState.maskingKind != MaskingSoundKind.OFF) {
                    Text(
                        text = stringResource(
                            R.string.anc_masking_level_fmt,
                            (noiseCompensationState.maskingLevel * 100f / 0.35f).roundToInt().coerceIn(0, 100),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Slider(
                        value = noiseCompensationState.maskingLevel.coerceIn(0f, 0.35f),
                        onValueChange = { onMaskingChange(noiseCompensationState.maskingKind, it) },
                        valueRange = 0f..0.35f,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.anc_voice_clarity_label),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    HorusSwitch(
                        checked = noiseCompensationState.voiceClarityCallMode,
                        onCheckedChange = onVoiceClarityChange,
                        contentDescriptionLabel = stringResource(R.string.anc_voice_clarity_label),
                    )
                }
                TextButton(onClick = onStopVirtualAnc) {
                    Text(stringResource(R.string.anc_virtual_stop_btn))
                }
            }
            if (transparencyState.isEnabled || transparencyState.isSuspendedForInterruption) {
                Text(
                    text = stringResource(R.string.transparency_preamp_fmt, transparencyState.gainDb),
                    style = MaterialTheme.typography.bodySmall,
                )
                Slider(
                    value = transparencyState.gainDb.coerceIn(0f, 20f),
                    onValueChange = onTransparencyGainChange,
                    valueRange = 0f..20f,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.transparency_wind_filter_label),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    HorusSwitch(
                        checked = transparencyState.windFilterEnabled,
                        onCheckedChange = onTransparencyWindFilterChange,
                        contentDescriptionLabel = stringResource(R.string.transparency_wind_filter_label),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.transparency_mute_label),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    HorusSwitch(
                        checked = transparencyState.isMuted,
                        onCheckedChange = onTransparencyMuteChange,
                        contentDescriptionLabel = stringResource(R.string.transparency_mute_label),
                    )
                }
            }
            if (!hardwareAncSupported) {
                Text(
                    text = stringResource(R.string.why_no_anc_title),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(R.string.why_no_anc_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
