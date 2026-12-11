package com.horus.audiocompanion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.TransparencyUiState
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import java.util.Locale

enum class HorusNoiseControlMode {
    NORMAL,
    HARDWARE_ANC,
    AMBIENT_PASSTHROUGH,
}

/**
 * Deliverable 4 Honest Noise & Ambient Passthrough Control Card:
 * - Strictly separates Hardware ANC from Ambient Passthrough (TransparencyMonitorEngine).
 * - NEVER labels host noise reduction, call ENC, or ambient passthrough as "ANC".
 */
@Composable
fun HorusNoiseControlCard(
    hardwareAncSupported: Boolean = false,
    hardwareTransparencySupported: Boolean = false,
    callNoiseReductionSupported: Boolean = true,
    transparencyState: TransparencyUiState = TransparencyUiState(),
    onStartTransparency: () -> Unit = {},
    onStopTransparency: () -> Unit = {},
    onRequestMicPermission: () -> Unit = {},
) {
    var ancNoticeRes by remember { mutableStateOf<Int?>(null) }
    val activeMode = when {
        transparencyState.isEnabled -> HorusNoiseControlMode.AMBIENT_PASSTHROUGH
        else -> HorusNoiseControlMode.NORMAL
    }

    val statusText = when {
        ancNoticeRes != null -> stringResource(ancNoticeRes!!)
        transparencyState.isEnabled -> buildString {
            append(transparencyState.statusMessage)
            if (transparencyState.softwarePipelineMedianMs > 0.0) {
                append(
                    String.format(
                        Locale.US,
                        " · Cycle p50=%.1fms (Underruns=%d)",
                        transparencyState.softwarePipelineMedianMs,
                        transparencyState.underruns,
                    ),
                )
            }
        }
        transparencyState.statusMessage.startsWith("Blocked:") ||
            transparencyState.statusMessage.startsWith("Failed") -> transparencyState.statusMessage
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
                        ancNoticeRes = null
                        onStopTransparency()
                    },
                    label = { Text(stringResource(R.string.noise_ctrl_normal)) },
                    modifier = Modifier.weight(1f),
                )
                if (hardwareAncSupported || callNoiseReductionSupported) {
                    FilterChip(
                        selected = activeMode == HorusNoiseControlMode.HARDWARE_ANC,
                        onClick = {
                            onStopTransparency()
                            ancNoticeRes = if (hardwareAncSupported) {
                                R.string.noise_ctrl_hw_anc_supported
                            } else {
                                R.string.noise_ctrl_reduction_call_only
                            }
                        },
                        label = {
                            Text(
                                stringResource(
                                    if (hardwareAncSupported) R.string.noise_ctrl_hw_anc
                                    else R.string.noise_ctrl_reduction,
                                ),
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                FilterChip(
                    selected = activeMode == HorusNoiseControlMode.AMBIENT_PASSTHROUGH,
                    onClick = {
                        ancNoticeRes = null
                        if (transparencyState.isEnabled) {
                            onStopTransparency()
                        } else if (!transparencyState.hasMicPermission && !hardwareTransparencySupported) {
                            onRequestMicPermission()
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
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
