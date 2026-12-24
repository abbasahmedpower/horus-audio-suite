package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ai.HorusAiBackendType
import com.horus.audiocompanion.ai.HorusAiTelemetryState
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

/**
 * HORUS OMNI Phase 3 — Truthful On-Device AI Runtime Card (wired inside Tab 4 LAB_SETTINGS).
 * - Toggle default OFF (`userRuntimeEnabled == false`).
 * - Never activates microphone capture or Desktop LAN Bridge.
 * - Shows exact separate Backend / Model / Inference lifecycle states per runtime.
 */
@Composable
fun HorusAiRuntimeCard(
    telemetry: HorusAiTelemetryState,
    onToggleRuntime: (Boolean) -> Unit,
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.phase3_ai_runtime_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(
                            if (telemetry.userRuntimeEnabled) R.string.phase3_ai_runtime_state_on
                            else R.string.phase3_ai_runtime_state_off,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorusSwitch(
                    checked = telemetry.userRuntimeEnabled,
                    onCheckedChange = onToggleRuntime,
                    contentDescriptionLabel = stringResource(R.string.phase3_ai_runtime_toggle_cd),
                )
            }

            Text(
                text = stringResource(
                    R.string.phase3_ai_input_source_fmt,
                    telemetry.inputSourceState.name,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider()

            val orderedBackends = listOf(HorusAiBackendType.SHERPA_ONNX, HorusAiBackendType.LITERT_TFLITE)
            orderedBackends.forEach { bType ->
                val diag = telemetry.backendDiagnostics[bType]
                val labelRes = if (bType == HorusAiBackendType.SHERPA_ONNX) {
                    R.string.phase3_ai_backend_onnx
                } else {
                    R.string.phase3_ai_backend_litert
                }
                val backendStateName = if (!telemetry.userRuntimeEnabled) {
                    "DISABLED_BY_USER"
                } else {
                    diag?.backendState?.name ?: "UNSUPPORTED_RUNTIME"
                }
                val modelStateName = diag?.modelState?.name ?: "MODEL_NOT_FOUND"
                val infStateName = diag?.inferenceState?.name ?: "INFERENCE_IDLE"
                Column(verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(
                            R.string.phase3_ai_backend_status_fmt,
                            backendStateName,
                            modelStateName,
                            infStateName,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val latency = diag?.lastLatencyMs
                    if (latency != null) {
                        Text(
                            text = stringResource(R.string.phase3_ai_latency_fmt, latency),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    val err = diag?.lastError
                    if (!err.isNullOrBlank() && telemetry.userRuntimeEnabled) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.phase3_ai_privacy_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
