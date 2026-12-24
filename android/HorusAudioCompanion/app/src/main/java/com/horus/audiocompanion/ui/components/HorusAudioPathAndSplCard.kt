package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.dsp.ExposureWarningDecision
import com.horus.audiocompanion.audio.dsp.ExposureWarningLevel
import com.horus.audiocompanion.audio.dsp.ListeningDoseSnapshot
import com.horus.audiocompanion.audio.dsp.OutputCeilingDecision
import com.horus.audiocompanion.audio.dsp.SplEstimate
import com.horus.audiocompanion.audio.inspector.AudioPathInspectionReport
import com.horus.audiocompanion.audio.inspector.OutputDeviceClass
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

/**
 * Unified UI state for [HorusSplAndExposureGuard] wired into BoostHeroScreen.
 */
data class HorusSplGuardUiState(
    val activeRouteLabel: String = "Phone Speaker",
    val activeDeviceName: String = "Phone Speaker",
    val activeDevicePinKey: String = "",
    val isDevicePinnedAsExternalPa: Boolean = false,
    val effectiveOutputClass: OutputDeviceClass = OutputDeviceClass.PERSONAL,
    val externalPaConfirmed: Boolean = false,
    val splEstimate: SplEstimate = SplEstimate.Unknown("No acoustic calibration data for active output route"),
    val ceilingDecision: OutputCeilingDecision = OutputCeilingDecision(
        effectiveClass = OutputDeviceClass.PERSONAL,
        effectiveCeilingDb = 100.0f,
        revertedToPersonal = false,
        outputLimiterAlwaysActive = true,
    ),
    val warning: ExposureWarningDecision = ExposureWarningDecision(
        level = ExposureWarningLevel.NONE,
        isHeuristic = false,
        ceilingGuaranteed = false,
        messageEn = "",
        messageAr = "",
    ),
    val doseState: ListeningDoseSnapshot? = null,
)

/**
 * HORUS OMNI Phase 3 — Read-only Audio Path Inspector + SPL & Exposure Guard Card.
 * - Never allocates a second AudioEffect (strictly read-only observer).
 * - Never fabricates SPL when uncalibrated (explicitly shows SPL UNKNOWN).
 * - Automatically reverts EXTERNAL_SPEAKER_PA -> PERSONAL on output route change.
 */
@Composable
fun HorusAudioPathAndSplCard(
    pathReport: AudioPathInspectionReport,
    splState: HorusSplGuardUiState,
    onSelectOutputClass: (OutputDeviceClass, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    stageBreakdown: String = "",
    onTogglePinExternalPa: (Boolean) -> Unit = {},
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val disc = pathReport.discovery
    val readBackDbText = disc.appliedOrReadbackGainDb?.let { "%.1f dB".format(it) } ?: "--"

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.phase3_path_inspector_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(
                    R.string.phase3_path_inspector_route_fmt,
                    disc.outputDeviceName,
                    disc.activeEffectImplementation,
                    disc.audioSessionId,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.phase3_path_inspector_gain_fmt,
                    disc.requestedGainDb,
                    readBackDbText,
                    if (disc.effectHasControl) "YES" else "NO",
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (stageBreakdown.isNotBlank()) {
                Text(
                    text = stageBreakdown,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (pathReport.findings.isNotEmpty()) {
                val topFinding = pathReport.findings.first()
                Text(
                    text = "${topFinding.code.name}: ${topFinding.summary}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            HorizontalDivider()

            Text(
                text = stringResource(R.string.phase3_spl_guard_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                FilterChip(
                    selected = splState.effectiveOutputClass == OutputDeviceClass.PERSONAL,
                    onClick = { onSelectOutputClass(OutputDeviceClass.PERSONAL, false) },
                    label = { Text(stringResource(R.string.phase3_output_class_personal)) },
                )
                FilterChip(
                    selected = splState.effectiveOutputClass == OutputDeviceClass.EXTERNAL_SPEAKER_PA,
                    onClick = { onSelectOutputClass(OutputDeviceClass.EXTERNAL_SPEAKER_PA, true) },
                    label = { Text(stringResource(R.string.phase3_output_class_external_pa)) },
                )
            }

            FilterChip(
                selected = splState.isDevicePinnedAsExternalPa,
                onClick = { onTogglePinExternalPa(!splState.isDevicePinnedAsExternalPa) },
                label = {
                    Text(
                        stringResource(
                            if (splState.isDevicePinnedAsExternalPa) {
                                R.string.phase3_pinned_device_pa_fmt
                            } else {
                                R.string.phase3_pin_device_pa_fmt
                            },
                            splState.activeDeviceName,
                        ),
                    )
                },
            )

            val splLabel = when (val est = splState.splEstimate) {
                is SplEstimate.Calibrated -> stringResource(R.string.phase3_spl_calibrated_fmt, est.dbSpl)
                is SplEstimate.Estimated -> stringResource(R.string.phase3_spl_estimated_fmt, est.dbSpl)
                is SplEstimate.Unknown -> stringResource(R.string.phase3_spl_unknown_label)
            }
            Text(
                text = splLabel,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )

            val warningText = if (isRtl) splState.warning.messageAr else splState.warning.messageEn
            if (warningText.isNotBlank()) {
                Text(
                    text = warningText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (splState.effectiveOutputClass == OutputDeviceClass.EXTERNAL_SPEAKER_PA) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }

            val doseText = splState.doseState?.let {
                stringResource(R.string.phase3_who_dose_fmt, it.cumulativeDosePercent)
            } ?: stringResource(R.string.phase3_who_dose_unavailable)
            Text(
                text = doseText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
