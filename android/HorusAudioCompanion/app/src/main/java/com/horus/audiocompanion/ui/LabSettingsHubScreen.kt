package com.horus.audiocompanion.ui

import androidx.activity.compose.BackHandler
import com.horus.audiocompanion.media.video.HorusVideoPlayerMode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ai.HorusAiTelemetryState
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.audio.anc.DualMicCaptureSessionSnapshot
import com.horus.audiocompanion.audio.anc.LatencyLabRecord
import com.horus.audiocompanion.audio.guards.GuardId
import com.horus.audiocompanion.audio.guards.GuardStatus
import com.horus.audiocompanion.data.HorusSettingsSnapshot
import com.horus.audiocompanion.ui.theme.AppLanguage
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.ThemeMode
import com.horus.audiocompanion.viewmodel.LibraryDiagnosticsSnapshot

enum class LabSettingsSegment(val labelRes: Int) {
    DIAGNOSTICS(R.string.lab_seg_diagnostics),
    SETTINGS(R.string.lab_seg_settings),
    ABOUT(R.string.lab_seg_about),
}

/**
 * Tab 4 — Lab & Settings Hub unifying Audio Lab / Truth Probe, Settings, and About
 * without cluttering bottom navigation or adding nested tab bars.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabSettingsHubScreen(
    initialSegment: LabSettingsSegment = LabSettingsSegment.DIAGNOSTICS,
    sessionBrainState: SessionBrainUiState,
    libraryDiagnostics: LibraryDiagnosticsSnapshot = LibraryDiagnosticsSnapshot(),
    guardStatuses: List<GuardStatus>,
    settingsSnapshot: HorusSettingsSnapshot,
    backgroundMonitoring: Boolean,
    crashReportingOptIn: Boolean,
    selectedDeviceAddress: String?,
    updateStatusText: String,
    onRequestMicPermission: () -> Unit,
    onRunTruthProbe: () -> Unit,
    onToggleMeasuredSessionZero: (Boolean) -> Unit,
    onToggleShizukuDiscovery: (Boolean) -> Unit,
    onPollShizuku: () -> Unit,
    onToggleExperimentalCapture: (Boolean) -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onSelectAppLanguage: (AppLanguage) -> Unit,
    videoPlayerMode: HorusVideoPlayerMode = HorusVideoPlayerMode.INTERNAL,
    onSelectVideoPlayerMode: (HorusVideoPlayerMode) -> Unit = {},
    onUpdateBoostLimits: (Float, Float) -> Unit,
    onToggleGuard: (GuardId, Boolean) -> Unit,
    onRestoreBackupSettings: (HorusSettingsSnapshot) -> Unit,
    onDismissRatingPrompt: () -> Unit,
    onToggleBackgroundMonitoring: (Boolean) -> Unit,
    onToggleCrashReporting: (Boolean) -> Unit,
    onResetHighGainConfirmation: () -> Unit,
    onCheckUpdates: () -> Unit,
    onExportBenchmark: () -> Unit,
    latencyLabRecords: Map<String, LatencyLabRecord> = emptyMap(),
    dualMicSnapshot: DualMicCaptureSessionSnapshot? = null,
    ancLabBusy: Boolean = false,
    onRunLatencyLab: () -> Unit = {},
    onRunDualMicProbe: () -> Unit = {},
    onLimiterExperimentChanged: (Boolean) -> Unit = {},
    onBuildOemDiagnosticsReport: () -> String = { "" },
    onToggleEnhancedTracking: (Boolean) -> Unit = {},
    onReconcileEnhancedSessions: () -> Unit = {},
    aiRuntimeTelemetry: HorusAiTelemetryState = HorusAiTelemetryState(),
    onToggleAiRuntime: (Boolean) -> Unit = {},
) {
    var activeSegment by remember(initialSegment) { mutableStateOf(initialSegment) }
    BackHandler(enabled = activeSegment != LabSettingsSegment.DIAGNOSTICS) {
        activeSegment = LabSettingsSegment.DIAGNOSTICS
    }
    val segments = LabSettingsSegment.entries

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            segments.forEachIndexed { idx, seg ->
                SegmentedButton(
                    selected = activeSegment == seg,
                    onClick = { activeSegment = seg },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = segments.size),
                    modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(
                        text = stringResource(seg.labelRes),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        when (activeSegment) {
            LabSettingsSegment.DIAGNOSTICS -> DiagnosticsScreen(
                sessionBrainState = sessionBrainState,
                libraryDiagnostics = libraryDiagnostics,
                guardStatuses = guardStatuses,
                onRequestMicPermission = onRequestMicPermission,
                onRunTruthProbe = onRunTruthProbe,
                onToggleMeasuredSessionZero = onToggleMeasuredSessionZero,
                onToggleShizukuDiscovery = onToggleShizukuDiscovery,
                onPollShizuku = onPollShizuku,
                onToggleExperimentalCapture = onToggleExperimentalCapture,
                latencyLabRecords = latencyLabRecords,
                dualMicSnapshot = dualMicSnapshot,
                ancLabBusy = ancLabBusy,
                onRunLatencyLab = onRunLatencyLab,
                onRunDualMicProbe = onRunDualMicProbe,
                aiRuntimeTelemetry = aiRuntimeTelemetry,
                onToggleAiRuntime = onToggleAiRuntime,
            )
            LabSettingsSegment.SETTINGS -> HorusSettingsScreen(
                settingsSnapshot = settingsSnapshot,
                backgroundMonitoring = backgroundMonitoring,
                crashReportingOptIn = crashReportingOptIn,
                onSelectThemeMode = onSelectThemeMode,
                onSelectAppLanguage = onSelectAppLanguage,
                videoPlayerMode = videoPlayerMode,
                onSelectVideoPlayerMode = onSelectVideoPlayerMode,
                onUpdateBoostLimits = onUpdateBoostLimits,
                onToggleGuard = onToggleGuard,
                onRestoreBackupSettings = onRestoreBackupSettings,
                onDismissRatingPrompt = onDismissRatingPrompt,
                onToggleBackgroundMonitoring = onToggleBackgroundMonitoring,
                onToggleCrashReporting = onToggleCrashReporting,
                onResetHighGainConfirmation = onResetHighGainConfirmation,
                onCheckUpdates = onCheckUpdates,
                updateStatusText = updateStatusText,
                selectedDeviceAddress = selectedDeviceAddress,
                oemTelemetry = sessionBrainState.oemTelemetry,
                onLimiterExperimentChanged = onLimiterExperimentChanged,
                onBuildOemDiagnosticsReport = onBuildOemDiagnosticsReport,
                enhancedTrackingState = sessionBrainState.enhancedTrackingState,
                onToggleEnhancedTracking = onToggleEnhancedTracking,
                onReconcileEnhancedSessions = onReconcileEnhancedSessions,
                onBack = { activeSegment = LabSettingsSegment.DIAGNOSTICS },
            )
            LabSettingsSegment.ABOUT -> Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
            ) {
                Button(
                    onClick = onExportBenchmark,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.eq_export_btn))
                }
                InfoScreen()
            }
        }
    }
}
