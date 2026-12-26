package com.horus.audiocompanion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import com.horus.audiocompanion.audio.boost.BoostPolicyTier
import com.horus.audiocompanion.audio.boost.HorusBoostPolicy
import com.horus.audiocompanion.audio.boost.TruthProbeFailureReason
import com.horus.audiocompanion.service.OemBatteryGuidance
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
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
import com.horus.audiocompanion.audio.boost.HorusBoostPowerTier
import com.horus.audiocompanion.audio.boost.HorusBoostStatusMapper
import com.horus.audiocompanion.audio.boost.PerAppBoostOutcome
import com.horus.audiocompanion.audio.boost.PerAppExternalBoostUiModel
import com.horus.audiocompanion.ai.AiEnhancementUiState
import com.horus.audiocompanion.ai.HorusAudioEnhancementMode
import com.horus.audiocompanion.audio.dsp.AutoEqUiState
import com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig
import com.horus.audiocompanion.audio.inspector.AudioPathInspectionReport
import com.horus.audiocompanion.audio.inspector.OutputDeviceClass
import com.horus.audiocompanion.bluetooth.BluetoothCodecHubState
import com.horus.audiocompanion.bluetooth.BluetoothCodecStabilityMode
import com.horus.audiocompanion.bluetooth.HorusBluetoothCodec
import com.horus.audiocompanion.ui.components.HorusAiEnhancementCard
import com.horus.audiocompanion.ui.components.HorusAudioPathAndSplCard
import com.horus.audiocompanion.ui.components.HorusGainHeadroomGauge
import com.horus.audiocompanion.ui.components.HorusGenesisMasteringCard
import com.horus.audiocompanion.ui.components.HorusScreenStateCard
import com.horus.audiocompanion.ui.components.HorusScreenStateKind
import com.horus.audiocompanion.ui.components.HorusSplGuardUiState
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
    onBassStrengthChange: (Int) -> Unit = {},
    onPreampDbChange: (Float) -> Unit = {},
    onToggleNightMode: (Boolean) -> Unit = {},
    onToggleSystemMute: (Boolean) -> Unit = {},
    onAcceptCalibrationConsent: () -> Unit = {},
    onDeclineCalibrationConsent: () -> Unit = {},
    onRequestMicPermission: () -> Unit = {},
    onSelectPolicyTier: (BoostPolicyTier) -> Unit = {},
    onUnlockExtremeBoost: (Boolean) -> Unit = {},
    autoEqState: AutoEqUiState? = null,
    onImportAutoEqText: ((rawText: String, fileName: String) -> Boolean)? = null,
    audioPathReport: AudioPathInspectionReport? = null,
    splGuardState: HorusSplGuardUiState? = null,
    onSelectOutputClass: (OutputDeviceClass, Boolean) -> Unit = { _, _ -> },
    onTogglePinExternalPa: (Boolean) -> Unit = {},
    aiEnhancementState: AiEnhancementUiState? = null,
    onSelectEnhancementMode: (HorusAudioEnhancementMode) -> Unit = {},
    unleashedBassOverdrive: Boolean = false,
    onSelectBoostPowerTier: (HorusBoostPowerTier) -> Unit = {},
    onToggleUnleashedBassOverdrive: (Boolean) -> Unit = {},
    genesisMasteringConfig: HorusGenesisMasteringConfig = HorusGenesisMasteringConfig(),
    bluetoothCodecHubState: BluetoothCodecHubState = BluetoothCodecHubState(),
    onUpdateGenesisMasteringConfig: (HorusGenesisMasteringConfig) -> Unit = {},
    onSelectPreferredBluetoothCodec: (HorusBluetoothCodec) -> Unit = {},
    onSelectCodecStabilityMode: (BluetoothCodecStabilityMode) -> Unit = {},
    onRefreshBluetoothCodec: () -> Unit = {},
) {
    var showExtremeConfirmDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val oemChecklist = remember(context) { OemBatteryGuidance.buildChecklistForContext(context) }
    val hasActiveThirdParty = sessionBrainState.perAppResults.any {
        it.outcome == PerAppBoostOutcome.APPLIED ||
            it.outcome == PerAppBoostOutcome.PENDING ||
            it.outcome == PerAppBoostOutcome.REFUSED ||
            it.outcome == PerAppBoostOutcome.UNSUPPORTED
    }
    val derivedEffectStatus = HorusBoostStatusMapper.deriveEffectStatus(sessionBrainState)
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
    val targetLabel = when (displayStatus.primaryPath) {
        com.horus.audiocompanion.audio.boost.BoostPrimaryPath.HORUS_PCM -> stringResource(R.string.boost_target_horus_pcm)
        com.horus.audiocompanion.audio.boost.BoostPrimaryPath.GLOBAL_PROBE -> stringResource(R.string.boost_target_session_zero)
        com.horus.audiocompanion.audio.boost.BoostPrimaryPath.SESSION_EFFECT -> stringResource(R.string.boost_target_external_session)
        else -> stringResource(R.string.boost_target_none)
    }
    val isGenesisDpActive = genesisMasteringConfig.engineMode == com.horus.audiocompanion.audio.dsp.HorusMasteringEngineMode.GENESIS_DP
    val extremeOptIn = com.horus.audiocompanion.audio.boost.ExtremeBoostOptIn(
        enabled = boostState.extremeBoostUnlocked || boostState.policyTier == BoostPolicyTier.LAB,
    )
    val curveRequestedDb = com.horus.audiocompanion.audio.boost.HorusExtremeBoostCurve
        .indexToRequestedGainDb(boostState.boostIndex, extremeOptIn).db
    val boostTelemetry = com.horus.audiocompanion.audio.dsp.HorusBoostTelemetrySeparator.separate(
        boostEnabled = boostState.volumeBoostEnabled,
        requestedCurveGainDb = curveRequestedDb,
        horusPcmActive = boostState.dspState == MaxBoostDspState.HORUS_DSP_ACTIVE,
        horusPcmAppliedDb = boostState.appliedGainDb,
        sessionReadBackGainMb = sessionBrainState.lastReadBackGainMb,
        fallbackEffectiveDb = if (sessionBrainState.engineActiveStatus == AudioEffectStatus.ENABLED) {
            sessionBrainState.engineConfiguredGainDb
        } else {
            displayStatus.effectiveDb
        },
        isGenesisDpActive = isGenesisDpActive,
        genesisCumulativeDriveDb = sessionBrainState.genesisTotalCumulativeDb,
        genesisInGainReadbackDb = sessionBrainState.genesisInGainReadbackDb,
    )
    val configuredGainDb = boostTelemetry.appliedGainDb
    val preLimiterCumulativeDriveDb = boostTelemetry.preLimiterCumulativeDriveDb
    val effectiveFailureDetail = sessionBrainState.engineFailureReason ?: if (sessionBrainState.vendorGainClamped) {
        stringResource(
            R.string.boost_meta_req_cfg_fmt,
            if (boostState.volumeBoostEnabled) boostState.requestedGainDb else 0.0f,
            (sessionBrainState.lastReadBackGainMb ?: 0) / 100.0f,
        )
    } else {
        null
    }
    val lastVerifiedLabel = remember(sessionBrainState.lastSuccessfulInitAtMs) {
        sessionBrainState.lastSuccessfulInitAtMs?.let { ts ->
            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(ts))
        }
    }
    val needsMicPermission = sessionBrainState.calibrationFailureReason == TruthProbeFailureReason.PERMISSION_RECORD_AUDIO_MISSING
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
                        configuredGainDb = configuredGainDb,
                        preLimiterCumulativeDriveDb = preLimiterCumulativeDriveDb,
                        targetLabel = targetLabel,
                        routeLabel = sessionBrainState.activeRouteKey.outputRoute,
                        lastVerifiedTime = lastVerifiedLabel,
                        failureDetail = effectiveFailureDetail,
                        showRecalibrateAction = sessionBrainState.calibrationFailureReason != TruthProbeFailureReason.NONE && !sessionBrainState.isCalibrating,
                        recalibrateButtonLabel = stringResource(if (needsMicPermission) R.string.diag_grant_mic else R.string.calibration_recalibrate_btn),
                        onRecalibrate = if (needsMicPermission) onRequestMicPermission else onAcceptCalibrationConsent,
                        onToggleBoost = onToggleBoost,
                        onBoostPercentChange = onBoostPercentChange,
                        onSelectPolicyTier = onSelectPolicyTier,
                        onRequestExtremeUnlock = {
                            if (boostState.extremeBoostUnlocked) {
                                onSelectPolicyTier(BoostPolicyTier.LAB)
                            } else {
                                showExtremeConfirmDialog = true
                            }
                        },
                    )
                }
                item {
                    BoostSystemVolumeCard(
                        boostState = boostState,
                        onSystemVolumePercentChange = onSystemVolumePercentChange,
                    )
                }
                item {
                    HorusGenesisMasteringCard(
                        config = genesisMasteringConfig,
                        sessionBrainState = sessionBrainState,
                        codecHubState = bluetoothCodecHubState,
                        onUpdateConfig = onUpdateGenesisMasteringConfig,
                        onSelectPreferredCodec = onSelectPreferredBluetoothCodec,
                        onSelectStabilityMode = onSelectCodecStabilityMode,
                        onRefreshCodec = onRefreshBluetoothCodec,
                    )
                }
                if (audioPathReport != null && splGuardState != null) {
                    item {
                        HorusAudioPathAndSplCard(
                            pathReport = audioPathReport,
                            splState = splGuardState,
                            onSelectOutputClass = onSelectOutputClass,
                            stageBreakdown = sessionBrainState.genesisStageBreakdown,
                            onTogglePinExternalPa = onTogglePinExternalPa,
                        )
                    }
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
                        onBassStrengthChange = onBassStrengthChange,
                        onPreampDbChange = onPreampDbChange,
                        onToggleNightMode = onToggleNightMode,
                        onToggleSystemMute = onToggleSystemMute,
                        autoEqState = autoEqState,
                        onImportAutoEqText = onImportAutoEqText,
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
                configuredGainDb = configuredGainDb,
                preLimiterCumulativeDriveDb = preLimiterCumulativeDriveDb,
                targetLabel = targetLabel,
                routeLabel = sessionBrainState.activeRouteKey.outputRoute,
                lastVerifiedTime = lastVerifiedLabel,
                failureDetail = effectiveFailureDetail,
                showRecalibrateAction = sessionBrainState.calibrationFailureReason != TruthProbeFailureReason.NONE && !sessionBrainState.isCalibrating,
                recalibrateButtonLabel = stringResource(if (needsMicPermission) R.string.diag_grant_mic else R.string.calibration_recalibrate_btn),
                onRecalibrate = if (needsMicPermission) onRequestMicPermission else onAcceptCalibrationConsent,
                onToggleBoost = onToggleBoost,
                onBoostPercentChange = onBoostPercentChange,
                onSelectPolicyTier = onSelectPolicyTier,
                onRequestExtremeUnlock = {
                    if (boostState.extremeBoostUnlocked) {
                        onSelectPolicyTier(BoostPolicyTier.LAB)
                    } else {
                        showExtremeConfirmDialog = true
                    }
                },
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
            HorusGenesisMasteringCard(
                config = genesisMasteringConfig,
                sessionBrainState = sessionBrainState,
                codecHubState = bluetoothCodecHubState,
                onUpdateConfig = onUpdateGenesisMasteringConfig,
                onSelectPreferredCodec = onSelectPreferredBluetoothCodec,
                onSelectStabilityMode = onSelectCodecStabilityMode,
                onRefreshCodec = onRefreshBluetoothCodec,
            )
        }
        if (audioPathReport != null && splGuardState != null) {
            item {
                HorusAudioPathAndSplCard(
                    pathReport = audioPathReport,
                    splState = splGuardState,
                    onSelectOutputClass = onSelectOutputClass,
                    stageBreakdown = sessionBrainState.genesisStageBreakdown,
                    onTogglePinExternalPa = onTogglePinExternalPa,
                )
            }
        }
        if (aiEnhancementState != null) {
            item {
                HorusAiEnhancementCard(
                    enhancementState = aiEnhancementState,
                    onSelectMode = onSelectEnhancementMode,
                )
            }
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
                onBassStrengthChange = onBassStrengthChange,
                onPreampDbChange = onPreampDbChange,
                onToggleNightMode = onToggleNightMode,
                onToggleSystemMute = onToggleSystemMute,
                autoEqState = autoEqState,
                onImportAutoEqText = onImportAutoEqText,
            )
        }
    }
    if (showExtremeConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showExtremeConfirmDialog = false },
            title = { Text(stringResource(R.string.boost_extreme_dialog_title)) },
            text = { Text(stringResource(R.string.boost_extreme_dialog_body)) },
            confirmButton = {
                Button(onClick = {
                    showExtremeConfirmDialog = false
                    onUnlockExtremeBoost(true)
                }) {
                    Text(stringResource(R.string.boost_extreme_dialog_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showExtremeConfirmDialog = false }) {
                    Text(stringResource(R.string.boost_extreme_dialog_cancel))
                }
            },
        )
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
    configuredGainDb: Float,
    preLimiterCumulativeDriveDb: Float?,
    targetLabel: String,
    routeLabel: String,
    lastVerifiedTime: String?,
    failureDetail: String?,
    showRecalibrateAction: Boolean,
    recalibrateButtonLabel: String,
    onRecalibrate: () -> Unit,
    onToggleBoost: (Boolean) -> Unit,
    onBoostPercentChange: (Int) -> Unit,
    onSelectPolicyTier: (BoostPolicyTier) -> Unit = {},
    onRequestExtremeUnlock: () -> Unit = {},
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

            val extremeOptIn = com.horus.audiocompanion.audio.boost.ExtremeBoostOptIn(
                enabled = boostState.extremeBoostUnlocked || boostState.policyTier == BoostPolicyTier.LAB,
            )
            val sliderMaxIndex = com.horus.audiocompanion.audio.boost.HorusExtremeBoostCurve
                .maxAllowedIndex(extremeOptIn).toFloat()
            val boostIndex = com.horus.audiocompanion.audio.boost.HorusExtremeBoostCurve.clampIndex(
                rawIndex = boostState.boostIndex,
                optIn = extremeOptIn,
            ).value
            val requestedDspDb = if (boostState.volumeBoostEnabled) {
                com.horus.audiocompanion.audio.boost.HorusExtremeBoostCurve
                    .indexToRequestedGainDb(boostIndex, extremeOptIn).db
            } else {
                0.0f
            }

            HorusGainHeadroomGauge(
                requestedGainDb = requestedDspDb,
                appliedGainDb = configuredGainDb,
                limiterReductionDb = playerState.limiterGainReductionDb,
                maxGainDb = com.horus.audiocompanion.audio.boost.HorusExtremeBoostCurve.MAX_REQUESTED_GAIN_DB,
                limiterCeilingDbtp = boostState.limiterCeilingDb,
                audioSessionId = playerState.activeAudioSessionId,
                measuredDeltaDb = measuredDeltaDb,
            )

            if (preLimiterCumulativeDriveDb != null && preLimiterCumulativeDriveDb > 0.05f) {
                Text(
                    text = stringResource(R.string.boost_pre_limiter_drive_fmt, preLimiterCumulativeDriveDb),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val boostZone = com.horus.audiocompanion.audio.boost.HorusExtremeBoostCurve.zoneForIndex(boostIndex)
            val zoneLabel = when (boostZone) {
                com.horus.audiocompanion.audio.boost.BoostZone.NEUTRAL -> stringResource(R.string.r12_boost_zone_neutral)
                com.horus.audiocompanion.audio.boost.BoostZone.CLEAN -> stringResource(R.string.r12_boost_zone_clean)
                com.horus.audiocompanion.audio.boost.BoostZone.PRO_TURBO -> stringResource(R.string.r12_boost_zone_pro_turbo)
                com.horus.audiocompanion.audio.boost.BoostZone.EXTREME -> stringResource(R.string.r12_boost_zone_extreme)
            }
            Text(
                text = stringResource(R.string.r12_boost_index_readout_fmt, boostIndex, zoneLabel, requestedDspDb),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (boostZone == com.horus.audiocompanion.audio.boost.BoostZone.EXTREME) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
            Text(
                text = stringResource(R.string.r12_boost_scale_disclaimer),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                FilterChip(
                    selected = boostState.policyTier == BoostPolicyTier.DEFAULT_SAFE,
                    onClick = { onSelectPolicyTier(BoostPolicyTier.DEFAULT_SAFE) },
                    label = { Text(stringResource(R.string.boost_tier_standard), style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) },
                )
                FilterChip(
                    selected = boostState.policyTier == BoostPolicyTier.EXTENDED,
                    onClick = { onSelectPolicyTier(BoostPolicyTier.EXTENDED) },
                    label = { Text(stringResource(R.string.boost_tier_pro), style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) },
                )
                FilterChip(
                    selected = boostState.policyTier == BoostPolicyTier.LAB,
                    onClick = onRequestExtremeUnlock,
                    label = { Text(stringResource(R.string.boost_tier_extreme), style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) },
                )
            }

            HorusSlimHorizontalSlider(
                value = boostIndex.toFloat(),
                onValueChange = { onBoostPercentChange(it.toInt()) },
                valueRange = 0f..sliderMaxIndex,
                activeColor = MaterialTheme.colorScheme.primary,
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
                    Text(
                        text = stringResource(
                            R.string.boost_meta_req_cfg_fmt,
                            if (boostState.volumeBoostEnabled) boostState.requestedGainDb else 0.0f,
                            configuredGainDb,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.boost_meta_target_route_fmt, targetLabel, routeLabel),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!lastVerifiedTime.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.boost_meta_last_init_fmt, lastVerifiedTime),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (!failureDetail.isNullOrBlank()) {
                        Text(
                            text = failureDetail,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (showRecalibrateAction) {
                        OutlinedButton(
                            onClick = onRecalibrate,
                            shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                        ) {
                            Text(recalibrateButtonLabel)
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
            HorusSlimHorizontalSlider(
                value = boostState.systemSoundPercent.toFloat(),
                onValueChange = { onSystemVolumePercentChange(it.toInt()) },
                enabled = !boostState.systemVolumeFixed,
                activeColor = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.fillMaxWidth(),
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
    onBassStrengthChange: (Int) -> Unit,
    onPreampDbChange: (Float) -> Unit,
    onToggleNightMode: (Boolean) -> Unit,
    onToggleSystemMute: (Boolean) -> Unit,
    autoEqState: AutoEqUiState? = null,
    onImportAutoEqText: ((rawText: String, fileName: String) -> Boolean)? = null,
    audioPathReport: AudioPathInspectionReport? = null,
    splGuardState: HorusSplGuardUiState? = null,
    onSelectOutputClass: (OutputDeviceClass, Boolean) -> Unit = { _, _ -> },
    onTogglePinExternalPa: (Boolean) -> Unit = {},
    aiEnhancementState: AiEnhancementUiState? = null,
    onSelectEnhancementMode: (HorusAudioEnhancementMode) -> Unit = {},
    unleashedBassOverdrive: Boolean = false,
    onSelectBoostPowerTier: (HorusBoostPowerTier) -> Unit = {},
    onToggleUnleashedBassOverdrive: (Boolean) -> Unit = {},
    genesisMasteringConfig: HorusGenesisMasteringConfig = HorusGenesisMasteringConfig(),
    bluetoothCodecHubState: BluetoothCodecHubState = BluetoothCodecHubState(),
    onUpdateGenesisMasteringConfig: (HorusGenesisMasteringConfig) -> Unit = {},
    onSelectPreferredBluetoothCodec: (HorusBluetoothCodec) -> Unit = {},
    onSelectCodecStabilityMode: (BluetoothCodecStabilityMode) -> Unit = {},
    onRefreshBluetoothCodec: () -> Unit = {},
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
                onBassStrengthChange = onBassStrengthChange,
                onPreampDbChange = onPreampDbChange,
                onToggleNightMode = onToggleNightMode,
                onToggleSystemMute = onToggleSystemMute,
                autoEqState = autoEqState,
                onImportAutoEqText = onImportAutoEqText,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HorusSlimHorizontalSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    activeColor: Color,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..100f,
    enabled: Boolean = true,
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1f)
    Slider(
        value = value.coerceIn(valueRange.start, valueRange.endInclusive),
        onValueChange = onValueChange,
        valueRange = valueRange,
        enabled = enabled,
        modifier = modifier,
        thumb = {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(if (enabled) activeColor else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)),
            )
        },
        track = { sliderState ->
            val fraction = ((sliderState.value - valueRange.start) / span).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (enabled) activeColor else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)),
                )
            }
        },
    )
}
