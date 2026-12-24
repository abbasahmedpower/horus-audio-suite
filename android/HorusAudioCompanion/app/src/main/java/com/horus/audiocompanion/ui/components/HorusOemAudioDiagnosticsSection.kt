package com.horus.audiocompanion.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.boost.ExperimentalLimiterProfile
import com.horus.audiocompanion.audio.boost.HorusOemAudioStatus
import com.horus.audiocompanion.audio.boost.OemEngineTelemetry
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

/**
 * Isolated OEM Audio Diagnostics & Experimental Limiter A/B Settings section (WP-02.01B).
 * Hosts BOTH the Copy/Share Audio Diagnostics actions and the experimentalDynamicsLimiterEnabled toggle.
 * Contains zero AudioEffect business logic; dispatches user actions to the ViewModel/coordinator.
 */
@Composable
fun HorusOemAudioDiagnosticsSection(
    telemetry: OemEngineTelemetry,
    onLimiterExperimentChanged: (Boolean) -> Unit,
    onBuildDiagnosticsReport: () -> String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var actionFeedback by remember { mutableStateOf<String?>(null) }

    val statusText = when (telemetry.status) {
        HorusOemAudioStatus.ACTIVE_INTERNAL_PCM -> stringResource(R.string.oem_diag_status_internal_pcm)
        HorusOemAudioStatus.ACTIVE_EXTERNAL_PER_SESSION -> stringResource(R.string.oem_diag_status_external_session)
        HorusOemAudioStatus.ACTIVE_LEGACY_GLOBAL -> stringResource(R.string.oem_diag_status_legacy_global)
        HorusOemAudioStatus.EFFECT_AVAILABLE_NOT_ACTIVE -> stringResource(R.string.oem_diag_status_available_inactive)
        HorusOemAudioStatus.CONTROL_NOT_HELD -> stringResource(R.string.oem_diag_status_control_not_held)
        HorusOemAudioStatus.INITIALIZATION_FAILED -> stringResource(R.string.oem_diag_status_init_failed)
        HorusOemAudioStatus.SESSION_NOT_DISCOVERED -> stringResource(R.string.oem_diag_status_not_discovered)
        HorusOemAudioStatus.SESSION_UNSUPPORTED -> stringResource(R.string.oem_diag_status_unsupported)
        HorusOemAudioStatus.ROUTE_CHANGED -> stringResource(R.string.oem_diag_status_route_changed)
        HorusOemAudioStatus.WAITING_FOR_VALID_SESSION -> stringResource(R.string.oem_diag_status_waiting)
        HorusOemAudioStatus.UNKNOWN -> stringResource(R.string.oem_diag_status_unknown)
    }

    val profileText = when (telemetry.activeProfile) {
        ExperimentalLimiterProfile.PROFILE_A_BASELINE -> stringResource(R.string.oem_diag_profile_a)
        ExperimentalLimiterProfile.PROFILE_B_EXPERIMENTAL_LIMITER -> stringResource(R.string.oem_diag_profile_b)
    }

    val sessionText = if (telemetry.selectedDiagnosticSessionId != null) {
        stringResource(
            R.string.oem_diag_session_selected_fmt,
            telemetry.selectedDiagnosticSessionId,
            telemetry.selectedDiagnosticPackage ?: stringResource(R.string.oem_diag_status_unknown),
        )
    } else {
        stringResource(R.string.oem_diag_session_none)
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.oem_diag_section_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.oem_diag_status_fmt, statusText),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(R.string.oem_diag_profile_fmt, profileText),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = sessionText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.oem_diag_limiter_toggle_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.oem_diag_limiter_toggle_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorusSwitch(
                    checked = telemetry.experimentalLimiterEnabled,
                    onCheckedChange = onLimiterExperimentChanged,
                    contentDescriptionLabel = stringResource(R.string.oem_diag_limiter_toggle_title),
                )
            }

            telemetry.diagnosticSessionNotice?.let { notice ->
                Text(
                    text = notice,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                Button(
                    onClick = {
                        val result = runCatching {
                            val report = onBuildDiagnosticsReport()
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(
                                ClipData.newPlainText(
                                    context.getString(R.string.oem_diag_clip_label),
                                    report,
                                ),
                            )
                            report.length
                        }
                        actionFeedback = result.fold(
                            onSuccess = { len -> context.getString(R.string.oem_diag_copy_ok_fmt, len) },
                            onFailure = { context.getString(R.string.oem_diag_copy_failed) },
                        )
                    },
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.oem_diag_copy_btn))
                }
                OutlinedButton(
                    onClick = {
                        val result = runCatching {
                            val report = onBuildDiagnosticsReport()
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.oem_diag_share_subject))
                                putExtra(Intent.EXTRA_TEXT, report)
                            }
                            context.startActivity(
                                Intent.createChooser(
                                    shareIntent,
                                    context.getString(R.string.oem_diag_share_btn),
                                ),
                            )
                        }
                        actionFeedback = result.fold(
                            onSuccess = { context.getString(R.string.oem_diag_share_opened) },
                            onFailure = { context.getString(R.string.oem_diag_share_failed) },
                        )
                    },
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.oem_diag_share_btn))
                }
            }

            actionFeedback?.let { feedback ->
                Text(
                    text = feedback,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
