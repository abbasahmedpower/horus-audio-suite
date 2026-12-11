package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.anc.AncFeatureClass
import com.horus.audiocompanion.audio.anc.DualMicCaptureSessionSnapshot
import com.horus.audiocompanion.audio.anc.HorusAncAcceptanceReportGenerator
import com.horus.audiocompanion.audio.anc.LatencyLabRecord
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

/**
 * Lab Tab Card for Deliverables 1–4 & 7:
 * - Separate engine status matrix (never labels host noise reduction or call ENC as "ANC").
 * - Live DualMicrophoneAcquisition probe (timestamps, drift PPM, missing frames, no stream duplication).
 * - Live Latency Lab loopback impulse measurement stored per device+route in JSON.
 * - Honest feasibility verdict & "digital-only, acoustic NOT measured" acceptance label.
 */
@Composable
fun AncLatencyLabCard(
    latencyRecords: Map<String, LatencyLabRecord>,
    dualMicSnapshot: DualMicCaptureSessionSnapshot?,
    isBusy: Boolean,
    onRunLatencyLab: () -> Unit,
    onRunDualMicProbe: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.anc_lab_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.anc_lab_physics_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Deliverable 4: Explicit 4-Engine Separation (zero ANC mislabeling)
            Column(verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                Text(stringResource(R.string.anc_engines_header), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Text("1. ${AncFeatureClass.EXPERIMENTAL_VIRTUAL_ANC.honestUiLabel}", style = MaterialTheme.typography.bodySmall)
                Text("2. ${AncFeatureClass.ADAPTIVE_NOISE_REDUCTION.honestUiLabel}", style = MaterialTheme.typography.bodySmall)
                Text("3. ${AncFeatureClass.CALL_NOISE_SUPPRESSION.honestUiLabel}", style = MaterialTheme.typography.bodySmall)
                Text("4. ${AncFeatureClass.AMBIENT_PASSTHROUGH.honestUiLabel}", style = MaterialTheme.typography.bodySmall)
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                Button(
                    onClick = onRunLatencyLab,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.anc_run_latency_lab))
                }
                OutlinedButton(
                    onClick = onRunDualMicProbe,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.anc_run_dual_mic_probe))
                }
            }

            dualMicSnapshot?.let { dm ->
                Text(
                    text = "${stringResource(R.string.anc_dual_mic_status_label)}: ${dm.status.name}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(dm.detail, style = MaterialTheme.typography.bodySmall)
            }

            if (latencyRecords.isEmpty()) {
                Text(
                    text = stringResource(R.string.anc_latency_unmeasured_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Text(
                    text = stringResource(R.string.anc_latency_saved_header, latencyRecords.size),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                latencyRecords.values.sortedByDescending { it.measuredAtEpochMs }.forEach { rec ->
                    val rtText = rec.measuredRoundTripMs?.let { "${"%.2f".format(it)} ms" } ?: "UNMEASURED"
                    Text(
                        text = "• ${rec.routeKind.displayName}: RT=$rtText • ${rec.verdict.name}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        text = "  ${rec.honestySummary}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = "${stringResource(R.string.anc_acceptance_label)}: ${HorusAncAcceptanceReportGenerator.DIGITAL_ONLY_LABEL}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
    }
}
