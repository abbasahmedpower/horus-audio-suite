package com.horus.audiocompanion.ui

import com.horus.audiocompanion.media.video.HorusVideoPlayerMode
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.boost.EnhancedTrackingUiState
import com.horus.audiocompanion.audio.boost.OemEngineTelemetry
import com.horus.audiocompanion.audio.guards.GuardId
import com.horus.audiocompanion.bluetooth.BluetoothMacMasker
import com.horus.audiocompanion.data.HorusSettingsBackupCodec
import com.horus.audiocompanion.data.HorusSettingsSnapshot
import com.horus.audiocompanion.data.LocalAudioLibraryFilter
import com.horus.audiocompanion.data.LocalAudioLibraryRepository
import com.horus.audiocompanion.ui.components.HorusEnhancedSessionTrackingSection
import com.horus.audiocompanion.ui.components.HorusOemAudioDiagnosticsSection
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.ui.components.HorusVideoOutputSettingsCard
import com.horus.audiocompanion.ui.theme.AppLanguage
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.ThemeMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HorusSettingsScreen(
    settingsSnapshot: HorusSettingsSnapshot = HorusSettingsSnapshot(),
    backgroundMonitoring: Boolean,
    crashReportingOptIn: Boolean,
    onSelectThemeMode: (ThemeMode) -> Unit = {},
    onSelectAppLanguage: (AppLanguage) -> Unit = {},
    videoPlayerMode: HorusVideoPlayerMode = HorusVideoPlayerMode.INTERNAL,
    onSelectVideoPlayerMode: (HorusVideoPlayerMode) -> Unit = {},
    onUpdateBoostLimits: (maxDb: Float, warnDb: Float) -> Unit = { _, _ -> },
    onToggleGuard: (GuardId, Boolean) -> Unit = { _, _ -> },
    onRestoreBackupSettings: (HorusSettingsSnapshot) -> Unit = {},
    onDismissRatingPrompt: () -> Unit = {},
    onToggleBackgroundMonitoring: (Boolean) -> Unit,
    onToggleCrashReporting: (Boolean) -> Unit,
    onResetHighGainConfirmation: () -> Unit,
    onCheckUpdates: () -> Unit,
    updateStatusText: String,
    selectedDeviceAddress: String? = null,
    oemTelemetry: OemEngineTelemetry = OemEngineTelemetry(),
    onLimiterExperimentChanged: (Boolean) -> Unit = {},
    onBuildOemDiagnosticsReport: () -> String = { "" },
    enhancedTrackingState: EnhancedTrackingUiState = EnhancedTrackingUiState(),
    onToggleEnhancedTracking: (Boolean) -> Unit = {},
    onReconcileEnhancedSessions: () -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var showAboutScreen by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importJsonText by remember { mutableStateOf("") }
    var backupStatus by remember { mutableStateOf<String?>(null) }

    if (showAboutScreen) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.settings_about_title), fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        IconButton(onClick = { showAboutScreen = false }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_close))
                        }
                    },
                )
            },
        ) { pad ->
            Column(modifier = Modifier.fillMaxSize().padding(pad)) {
                InfoScreen()
            }
        }
        return
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text(stringResource(R.string.settings_restore_title)) },
            text = {
                OutlinedTextField(
                    value = importJsonText,
                    onValueChange = { importJsonText = it },
                    label = { Text(stringResource(R.string.settings_restore_label)) },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        HorusSettingsBackupCodec.importFromJson(importJsonText)
                            .onSuccess { restored ->
                                onRestoreBackupSettings(restored)
                                backupStatus = context.getString(R.string.settings_restore_ok)
                                showImportDialog = false
                            }
                            .onFailure { err ->
                                backupStatus = context.getString(R.string.settings_restore_failed_fmt, err.message ?: err.javaClass.simpleName)
                            }
                    },
                ) { Text(stringResource(R.string.settings_restore_btn)) }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) { Text(stringResource(R.string.action_close)) }
            },
        )
    }

    val audioPermGranted = remember(context) {
        ContextCompat.checkSelfPermission(context, LocalAudioLibraryFilter.requiredAudioPermission()) ==
            PackageManager.PERMISSION_GRANTED
    }
    val videoPermState = remember(context) {
        LocalAudioLibraryRepository(context).getVideoPermissionState()
    }
    val overlayGranted = remember(context) { Settings.canDrawOverlays(context) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_close),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(HorusDesignTokens.SpaceLg)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
        ) {
            // Section 1: Theme & Language (AR/EN with RTL)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.settings_sec1_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ThemeMode.entries) { mode ->
                            FilterChip(
                                selected = settingsSnapshot.themeMode == mode,
                                onClick = { onSelectThemeMode(mode) },
                                label = { Text(mode.name) },
                            )
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(AppLanguage.entries) { lang ->
                            FilterChip(
                                selected = settingsSnapshot.appLanguage == lang,
                                onClick = { onSelectAppLanguage(lang) },
                                label = { Text(lang.label) },
                            )
                        }
                    }
                    Text(stringResource(R.string.settings_video_player_mode), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(HorusVideoPlayerMode.entries) { mode ->
                            val modeLabel = when (mode) {
                                HorusVideoPlayerMode.INTERNAL -> stringResource(R.string.video_mode_internal)
                                HorusVideoPlayerMode.EXTERNAL -> stringResource(R.string.video_mode_external)
                                HorusVideoPlayerMode.ASK -> stringResource(R.string.video_mode_ask)
                            }
                            FilterChip(
                                selected = videoPlayerMode == mode,
                                onClick = { onSelectVideoPlayerMode(mode) },
                                label = { Text(modeLabel) },
                            )
                        }
                    }
                }
            }

            HorusVideoOutputSettingsCard()

            // Section 2: Boost Limits & Safety
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.settings_sec2_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.settings_limiter_note), style = MaterialTheme.typography.bodySmall)
                    Text(
                        stringResource(R.string.settings_max_boost_cap_fmt, settingsSnapshot.maxBoostLimitDb),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Slider(
                        value = settingsSnapshot.maxBoostLimitDb.coerceIn(6f, 120f),
                        onValueChange = { onUpdateBoostLimits(it, settingsSnapshot.boostWarningThresholdDb) },
                        valueRange = 6f..120f,
                    )
                    Text(
                        stringResource(R.string.settings_warn_threshold_fmt, settingsSnapshot.boostWarningThresholdDb),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Slider(
                        value = settingsSnapshot.boostWarningThresholdDb.coerceIn(6f, 64f),
                        onValueChange = { onUpdateBoostLimits(settingsSnapshot.maxBoostLimitDb, it) },
                        valueRange = 6f..64f,
                    )
                    OutlinedButton(onClick = onResetHighGainConfirmation) {
                        Text(stringResource(R.string.settings_reset_warn_btn))
                    }
                }
            }

            // Section 3: HORUS Safety Guards (8 Toggles using HorusSwitch D7)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.settings_sec3_title_fmt, settingsSnapshot.enabledGuards.size), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    GuardId.entries.forEach { guardId ->
                        val isOn = guardId in settingsSnapshot.enabledGuards
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${guardId.name.lowercase().replaceFirstChar { it.uppercase() }}Guard", modifier = Modifier.weight(1f))
                            HorusSwitch(
                                checked = isOn,
                                onCheckedChange = { onToggleGuard(guardId, it) },
                                contentDescriptionLabel = "Toggle ${guardId.name} guard",
                            )
                        }
                    }
                }
            }

            HorusSettingsPermissionsCard(
                audioPermGranted = audioPermGranted,
                videoPermStateName = videoPermState.name,
                overlayGranted = overlayGranted,
            )

            HorusSettingsBackupCard(
                settingsSnapshot = settingsSnapshot,
                backupStatus = backupStatus,
                onBackupStatusChange = { backupStatus = it },
                onOpenImportDialog = { showImportDialog = true },
            )

            HorusOemAudioDiagnosticsSection(
                telemetry = oemTelemetry,
                onLimiterExperimentChanged = onLimiterExperimentChanged,
                onBuildDiagnosticsReport = onBuildOemDiagnosticsReport,
            )

            HorusEnhancedSessionTrackingSection(
                state = enhancedTrackingState,
                onToggleEnhancedTracking = onToggleEnhancedTracking,
                onReconcileNow = onReconcileEnhancedSessions,
            )

            HorusSettingsTroubleshooterCard(selectedDeviceAddress = selectedDeviceAddress)

            val maskedDeviceAddress = selectedDeviceAddress?.takeIf { it.isNotBlank() }?.let {
                BluetoothMacMasker.mask(selectedDeviceAddress)
            }
            HorusSettingsPrivacyUpdatesSection(
                settingsSnapshot = settingsSnapshot,
                backgroundMonitoring = backgroundMonitoring,
                crashReportingOptIn = crashReportingOptIn,
                updateStatusText = updateStatusText,
                maskedDeviceAddress = maskedDeviceAddress,
                onDismissRatingPrompt = onDismissRatingPrompt,
                onToggleBackgroundMonitoring = onToggleBackgroundMonitoring,
                onToggleCrashReporting = onToggleCrashReporting,
                onCheckUpdates = onCheckUpdates,
                onShowAbout = { showAboutScreen = true },
            )
        }
    }
}
