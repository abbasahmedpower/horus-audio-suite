package com.horus.audiocompanion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import com.horus.audiocompanion.audio.boost.TruthProbeFailureReason
import com.horus.audiocompanion.service.OemBatteryGuidance
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.MaxBoostDspState
import com.horus.audiocompanion.audio.MaxBoostUiState
import com.horus.audiocompanion.audio.MusicPlayerUiState
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.audio.SoundProfile
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.HorusBoostStatusMapper
import com.horus.audiocompanion.audio.boost.PerAppBoostOutcome
import com.horus.audiocompanion.audio.boost.PerAppExternalBoostUiModel
import com.horus.audiocompanion.ui.components.HorusGainHeadroomGauge
import com.horus.audiocompanion.ui.components.HorusScreenStateCard
import com.horus.audiocompanion.ui.components.HorusScreenStateKind
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

/**
 * Tab 1 — Boost Hero Screen (primary product surface).
 * Features one dominant boost control, an honest status card mapped by [HorusBoostStatusMapper],
 * a truthful per-app external sessions list with measured dB, and an optional expandable EQ section.
 */
@Composable
fun BoostHeroScreen(
    boostState: MaxBoostUiState,
    sessionBrainState: SessionBrainUiState,
    playerState: MusicPlayerUiState,
    showDualPane: Boolean,
    onToggleBoost: (Boolean) -> Unit,
    onBoostPercentChange: (Int) -> Unit,
    onSystemVolumePercentChange: (Int) -> Unit,
    onSelectSoundProfile: (SoundProfile) -> Unit,
    onToggleAbOriginal: (Boolean) -> Unit,
    onUpdateCustomBand: (Int, Float) -> Unit,
    onResetEqFlat: () -> Unit,
    onUndoEq: () -> Unit,
    onRestoreSavedEq: () -> Unit,
    onAcceptCalibrationConsent: () -> Unit = {},
    onDeclineCalibrationConsent: () -> Unit = {},
) {
    val context = LocalContext.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val oemChecklist = remember(context) { OemBatteryGuidance.buildChecklistForContext(context) }
    val hasActiveThirdParty = sessionBrainState.perAppResults.any {
        it.outcome == PerAppBoostOutcome.APPLIED ||
            it.outcome == PerAppBoostOutcome.PENDING ||
            it.outcome == PerAppBoostOutcome.REFUSED ||
            it.outcome == PerAppBoostOutcome.UNSUPPORTED
    }
    val derivedEffectStatus = when {
        sessionBrainState.perAppResults.any { it.outcome == PerAppBoostOutcome.APPLIED } -> AudioEffectStatus.ENABLED
        sessionBrainState.tier3GlobalMixEnabled -> AudioEffectStatus.ENABLED
        sessionBrainState.perAppResults.any { it.outcome == PerAppBoostOutcome.REFUSED } -> AudioEffectStatus.CONTROL_NOT_GRANTED
        sessionBrainState.perAppResults.any { it.outcome == PerAppBoostOutcome.UNSUPPORTED } -> AudioEffectStatus.UNSUPPORTED
        else -> AudioEffectStatus.DISABLED
    }
    val displayStatus = HorusBoostStatusMapper.map(
        boostEnabled = boostState.volumeBoostEnabled,
        requestedGainDb = boostState.requestedGainDb,
        horusPcmActive = boostState.dspState == MaxBoostDspState.HORUS_DSP_ACTIVE,
        effectStatus = derivedEffectStatus,
        hasActiveThirdPartySession = hasActiveThirdParty,
        globalProbeActive = sessionBrainState.tier3GlobalMixEnabled,
        probeFailureReason = sessionBrainState.calibrationFailureReason,
        isCalibrating = sessionBrainState.isCalibrating,
        measuredGlobalDeltaDb = sessionBrainState.currentRouteProbe?.globalSessionZeroLoudness?.measuredDeltaDb,
    )
    val measuredGlobalDelta = sessionBrainState.currentRouteProbe?.globalSessionZeroLoudness?.measuredDeltaDb
    val statusHeadline = displayStatus.headlineFor(isRtl)
    val statusDetailLocalized = displayStatus.detailFor(isRtl)
    val primaryBoostReadout = HorusBoostStatusMapper.formatPrimaryBoostLabel(
        boostEnabled = boostState.volumeBoostEnabled,
        requestedDb = boostState.requestedGainDb,
        effectiveDb = displayStatus.effectiveDb,
        measuredDeltaDb = measuredGlobalDelta,
        isRtl = isRtl,
    )
    var showEqStudio by remember { mutableStateOf(false) }

    if (sessionBrainState.calibrationConsentState == "UNSET") {
        AlertDialog(
            onDismissRequest = onDeclineCalibrationConsent,
            title = { Text(stringResource(R.string.calibration_consent_title)) },
            text = { Text(stringResource(R.string.calibration_consent_body)) },
            confirmButton = {
                Button(onClick = onAcceptCalibrationConsent) {
                    Text(stringResource(R.string.calibration_consent_accept))
                }
            },
            dismissButton = {
                TextButton(onClick = onDeclineCalibrationConsent) {
                    Text(stringResource(R.string.calibration_consent_decline))
                }
            },
        )
    }

    if (showDualPane) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceLg),
        ) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
            ) {
                item {
                    BoostPrimaryControlCard(
                        boostState = boostState,
                        playerState = playerState,
                        measuredDeltaDb = measuredGlobalDelta,
                        primaryBoostReadout = primaryBoostReadout,
                        statusHeadline = statusHeadline,
                        statusDetail = statusDetailLocalized,
                        showRecalibrateAction = sessionBrainState.calibrationFailureReason != TruthProbeFailureReason.NONE && !sessionBrainState.isCalibrating,
                        onRecalibrate = onAcceptCalibrationConsent,
                        onToggleBoost = onToggleBoost,
                        onBoostPercentChange = onBoostPercentChange,
                    )
                }
                item {
                    BoostSystemVolumeCard(
                        boostState = boostState,
                        onSystemVolumePercentChange = onSystemVolumePercentChange,
                    )
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
            ) {
                item {
                    ExternalAppsSectionHeader(count = sessionBrainState.perAppResults.size)
                }
                if (sessionBrainState.perAppResults.isEmpty()) {
                    item {
                        HorusScreenStateCard(
                            kind = HorusScreenStateKind.EMPTY,
                            title = stringResource(R.string.boost_external_apps_title, 0),
                            description = stringResource(R.string.boost_external_apps_empty),
                        )
                    }
                } else {
                    items(sessionBrainState.perAppResults, key = { "${it.packageName}:${it.audioSessionId}" }) { app ->
                        ExternalAppStatusRow(app = app)
                    }
                }
                item {
                    BoostEqAccordion(
                        expanded = showEqStudio,
                        onToggleExpand = { showEqStudio = !showEqStudio },
                        playerState = playerState,
                        onSelectSoundProfile = onSelectSoundProfile,
                        onToggleAbOriginal = onToggleAbOriginal,
                        onUpdateCustomBand = onUpdateCustomBand,
                        onResetEqFlat = onResetEqFlat,
                        onUndoEq = onUndoEq,
                        onRestoreSavedEq = onRestoreSavedEq,
                    )
                }
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
    ) {
        item {
            BoostPrimaryControlCard(
                boostState = boostState,
                playerState = playerState,
                measuredDeltaDb = measuredGlobalDelta,
                primaryBoostReadout = primaryBoostReadout,
                statusHeadline = statusHeadline,
                statusDetail = statusDetailLocalized,
                showRecalibrateAction = sessionBrainState.calibrationFailureReason != TruthProbeFailureReason.NONE && !sessionBrainState.isCalibrating,
                onRecalibrate = onAcceptCalibrationConsent,
                onToggleBoost = onToggleBoost,
                onBoostPercentChange = onBoostPercentChange,
            )
        }
        if (!oemChecklist.ignoringBatteryOptimizations) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
                ) {
                    Column(
                        modifier = Modifier.padding(HorusDesignTokens.SpaceMd),
                        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
                    ) {
                        Text(
                            text = if (isRtl) oemChecklist.titleAr else oemChecklist.titleEn,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val firstStep = if (isRtl) oemChecklist.stepsAr.firstOrNull() else oemChecklist.stepsEn.firstOrNull()
                        if (!firstStep.isNullOrBlank()) {
                            Text(
                                text = firstStep,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            onClick = { OemBatteryGuidance.openOemBatterySettings(context) },
                            shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                        ) {
                            Text(stringResource(R.string.boost_oem_battery_action))
                        }
                    }
                }
            }
        }
        item {
            BoostSystemVolumeCard(
                boostState = boostState,
                onSystemVolumePercentChange = onSystemVolumePercentChange,
            )
        }
        item {
            ExternalAppsSectionHeader(count = sessionBrainState.perAppResults.size)
        }
        if (sessionBrainState.perAppResults.isEmpty()) {
            item {
                HorusScreenStateCard(
                    kind = HorusScreenStateKind.EMPTY,
                    title = stringResource(R.string.boost_external_apps_title, 0),
                    description = stringResource(R.string.boost_external_apps_empty),
                )
            }
        } else {
            items(sessionBrainState.perAppResults, key = { "${it.packageName}:${it.audioSessionId}" }) { app ->
                ExternalAppStatusRow(app = app)
            }
        }
        item {
            BoostEqAccordion(
                expanded = showEqStudio,
                onToggleExpand = { showEqStudio = !showEqStudio },
                playerState = playerState,
                onSelectSoundProfile = onSelectSoundProfile,
                onToggleAbOriginal = onToggleAbOriginal,
                onUpdateCustomBand = onUpdateCustomBand,
                onResetEqFlat = onResetEqFlat,
                onUndoEq = onUndoEq,
                onRestoreSavedEq = onRestoreSavedEq,
            )
        }
    }
}

@Composable
private fun BoostPrimaryControlCard(
    boostState: MaxBoostUiState,
    playerState: MusicPlayerUiState,
    measuredDeltaDb: Float?,
    primaryBoostReadout: String,
    statusHeadline: String,
    statusDetail: String,
    showRecalibrateAction: Boolean,
    onRecalibrate: () -> Unit,
    onToggleBoost: (Boolean) -> Unit,
    onBoostPercentChange: (Int) -> Unit,
) {
    val sliderCd = stringResource(R.string.boost_slider_cd)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = HorusDesignTokens.ElevationCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceXl),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.boost_hero_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(R.string.boost_hero_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorusSwitch(
                    checked = boostState.volumeBoostEnabled,
                    onCheckedChange = onToggleBoost,
                    contentDescriptionLabel = stringResource(R.string.boost_master_toggle_cd),
                )
            }

            HorusGainHeadroomGauge(
                requestedGainDb = boostState.requestedGainDb,
                appliedGainDb = boostState.appliedGainDb,
                limiterReductionDb = playerState.limiterGainReductionDb,
                maxGainDb = boostState.policyTier.maxGainDb,
                limiterCeilingDbtp = boostState.limiterCeilingDb,
                audioSessionId = playerState.activeAudioSessionId,
                measuredDeltaDb = measuredDeltaDb,
            )

            Text(
                text = primaryBoostReadout,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )

            Slider(
                value = boostState.volumeBoostPercent.toFloat(),
                onValueChange = { onBoostPercentChange(it.toInt()) },
                valueRange = 0f..100f,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = sliderCd },
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Column(
                    modifier = Modifier.padding(HorusDesignTokens.SpaceMd),
                    verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
                ) {
                    Text(
                        text = statusHeadline,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = statusDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (showRecalibrateAction) {
                        OutlinedButton(
                            onClick = onRecalibrate,
                            shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                        ) {
                            Text(stringResource(R.string.calibration_recalibrate_btn))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoostSystemVolumeCard(
    boostState: MaxBoostUiState,
    onSystemVolumePercentChange: (Int) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null)
                    Column {
                        Text(
                            text = stringResource(R.string.system_sound_label),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = boostState.activeRouteLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = "${boostState.systemSoundPercent}%",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            Slider(
                value = boostState.systemSoundPercent.toFloat(),
                onValueChange = { onSystemVolumePercentChange(it.toInt()) },
                valueRange = 0f..100f,
                enabled = !boostState.systemVolumeFixed,
            )
            Text(
                text = if (boostState.systemVolumeFixed) {
                    stringResource(R.string.system_volume_fixed_notice)
                } else {
                    stringResource(
                        R.string.system_volume_step_notice,
                        boostState.systemVolumeStep,
                        boostState.systemVolumeMaxStep,
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ExternalAppsSectionHeader(count: Int) {
    Text(
        text = stringResource(R.string.boost_external_apps_title, count),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun ExternalAppStatusRow(app: PerAppExternalBoostUiModel) {
    val badgeColor = when (app.outcome) {
        PerAppBoostOutcome.APPLIED -> MaterialTheme.colorScheme.tertiary
        PerAppBoostOutcome.PENDING -> MaterialTheme.colorScheme.secondary
        PerAppBoostOutcome.REFUSED, PerAppBoostOutcome.UNSUPPORTED -> MaterialTheme.colorScheme.error
        PerAppBoostOutcome.NOT_ANNOUNCED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceMd),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
        ) {
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = app.formatBadgeText(),
                style = MaterialTheme.typography.labelMedium,
                color = badgeColor,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = app.reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BoostEqAccordion(
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    playerState: MusicPlayerUiState,
    onSelectSoundProfile: (SoundProfile) -> Unit,
    onToggleAbOriginal: (Boolean) -> Unit,
    onUpdateCustomBand: (Int, Float) -> Unit,
    onResetEqFlat: () -> Unit,
    onUndoEq: () -> Unit,
    onRestoreSavedEq: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
        OutlinedButton(
            onClick = onToggleExpand,
            shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
        ) {
            Text(
                text = stringResource(if (expanded) R.string.boost_eq_collapse else R.string.boost_eq_expand),
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
            )
        }
        if (expanded) {
            SoundProductSectionCard(
                playerState = playerState,
                onSelectProfile = onSelectSoundProfile,
                onToggleAbOriginal = onToggleAbOriginal,
                onUpdateCustomBand = onUpdateCustomBand,
                onResetToFlat = onResetEqFlat,
                onUndoEq = onUndoEq,
                onRestoreSaved = onRestoreSavedEq,
            )
        }
    }
}
