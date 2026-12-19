package com.horus.audiocompanion.ui

import com.horus.audiocompanion.media.video.HorusVideoPlayerMode
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.BuildConfig
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.BluetoothMacMasker
import com.horus.audiocompanion.audio.guards.GuardId
import com.horus.audiocompanion.data.HorusSettingsBackupCodec
import com.horus.audiocompanion.data.HorusSettingsSnapshot
import com.horus.audiocompanion.data.HorusUpdateChecker
import com.horus.audiocompanion.earbuds.SupportBundleRecorder
import com.horus.audiocompanion.earbuds.TroubleshooterEngine
import com.horus.audiocompanion.data.LocalAudioLibraryFilter
import com.horus.audiocompanion.data.LocalAudioLibraryRepository
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.ui.components.HorusVideoOutputSettingsCard
import com.horus.audiocompanion.ui.theme.AppLanguage
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.ThemeMode
import kotlinx.coroutines.launch
import java.util.Locale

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
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAboutScreen by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importJsonText by remember { mutableStateOf("") }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var includeAddressInFeedback by remember { mutableStateOf(false) }
    var feedbackNotice by remember { mutableStateOf<String?>(null) }
    var liveUpdateStatus by remember(updateStatusText) { mutableStateOf(updateStatusText) }
    var latestReleaseUrl by remember { mutableStateOf<String?>(null) }
    var troubleshooting by remember { mutableStateOf<List<TroubleshooterEngine.Check>>(emptyList()) }
    var supportBundleBytes by remember { mutableStateOf<ByteArray?>(null) }
    var supportBundleStatus by remember { mutableStateOf<String?>(null) }
    val supportBundleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val bytes = supportBundleBytes
        if (uri != null && bytes != null) {
            runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } }
                .onSuccess { supportBundleStatus = context.getString(R.string.support_bundle_saved) }
                .onFailure { supportBundleStatus = context.getString(R.string.support_bundle_failed) }
        }
    }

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

            // Section 4: Permissions Status
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.settings_sec4_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Audio Library: ${if (audioPermGranted) "GRANTED" else "NOT GRANTED"}", style = MaterialTheme.typography.bodySmall)
                    Text("Video Library: ${videoPermState.name}", style = MaterialTheme.typography.bodySmall)
                    Text("Floating Overlay: ${if (overlayGranted) "GRANTED" else "NOT GRANTED"}", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            runCatching { context.startActivity(intent) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.settings_open_app_perms_btn))
                    }
                }
            }

            // Section 5: Backup & Restore Settings (JSON)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.settings_sec5_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val json = HorusSettingsBackupCodec.exportToJson(settingsSnapshot)
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("HORUS Settings Backup", json))
                                backupStatus = "Exported JSON (${json.length} bytes) copied to clipboard."
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.settings_export_json_btn)) }
                        OutlinedButton(
                            onClick = { showImportDialog = true },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.settings_import_json_btn)) }
                    }
                    backupStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.troubleshooter_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { troubleshooting = TroubleshooterEngine(context).inspect() }, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.troubleshooter_run))
                        }
                        Button(onClick = {
                            scope.launch {
                                supportBundleStatus = context.getString(R.string.support_bundle_capturing)
                                val recorder = SupportBundleRecorder()
                                supportBundleBytes = recorder.capture(
                                    input = {
                                        val checks = TroubleshooterEngine(context).inspect()
                                        SupportBundleRecorder.CaptureInput(
                                            macAddress = selectedDeviceAddress,
                                            activeRoute = checks.firstOrNull { it.id == TroubleshooterEngine.CheckId.AUDIO_ROUTE }?.value,
                                        )
                                    },
                                )
                                supportBundleLauncher.launch("horus_support_bundle.zip")
                                supportBundleStatus = context.getString(R.string.support_bundle_ready)
                            }
                        }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.support_bundle_record)) }
                    }
                    troubleshooting.forEach { check ->
                        val title = when (check.id) {
                            TroubleshooterEngine.CheckId.BLUETOOTH_PERMISSIONS -> R.string.troubleshooter_check_bluetooth
                            TroubleshooterEngine.CheckId.BATTERY_EXEMPTION -> R.string.troubleshooter_check_battery
                            TroubleshooterEngine.CheckId.AUDIO_ROUTE -> R.string.troubleshooter_check_route
                            TroubleshooterEngine.CheckId.MIC_EXCLUSIVITY -> R.string.troubleshooter_check_mic
                            TroubleshooterEngine.CheckId.BOOST_CALIBRATION -> R.string.troubleshooter_check_calibration
                            TroubleshooterEngine.CheckId.BLUETOOTH_CODEC -> R.string.troubleshooter_check_codec
                        }
                        Text(
                            text = "${stringResource(title)}: ${stringResource(if (check.passed) R.string.troubleshooter_ok else R.string.troubleshooter_action_needed)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (check.passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                    }
                    supportBundleStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }

            // Conditional Rating Prompt (ONLY after 5 sessions)
            if (settingsSnapshot.shouldShowRatingPrompt) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.settings_rating_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.settings_rating_desc_fmt, settingsSnapshot.sessionLaunchCount), style = MaterialTheme.typography.bodySmall)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    onDismissRatingPrompt()
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/abbasahmedpower/horus-audio-suite")))
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text(stringResource(R.string.settings_rating_star_btn)) }
                            OutlinedButton(
                                onClick = onDismissRatingPrompt,
                                modifier = Modifier.weight(1f),
                            ) { Text(stringResource(R.string.settings_rating_dismiss_btn)) }
                        }
                    }
                }
            }

            // Section 6: Devices, Privacy, Updates, Feedback & About
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.settings_sec6_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val bgLabel = stringResource(R.string.settings_bg_scan)
                        Text(bgLabel, modifier = Modifier.weight(1f))
                        HorusSwitch(
                            checked = backgroundMonitoring,
                            onCheckedChange = onToggleBackgroundMonitoring,
                            contentDescriptionLabel = bgLabel,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val crashLabel = stringResource(R.string.settings_crash_logs)
                        Text(crashLabel, modifier = Modifier.weight(1f))
                        HorusSwitch(
                            checked = crashReportingOptIn,
                            onCheckedChange = onToggleCrashReporting,
                            contentDescriptionLabel = crashLabel,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val addrLabel = stringResource(R.string.settings_include_addr)
                        Text(addrLabel, modifier = Modifier.weight(1f))
                        HorusSwitch(
                            checked = includeAddressInFeedback,
                            onCheckedChange = { includeAddressInFeedback = it },
                            contentDescriptionLabel = addrLabel,
                        )
                    }
                    Text(liveUpdateStatus, style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = {
                            onCheckUpdates()
                            liveUpdateStatus = "Checking GitHub Releases..."
                            scope.launch {
                                val res = HorusUpdateChecker.checkLatestRelease()
                                liveUpdateStatus = res.statusMessage
                                latestReleaseUrl = res.htmlUrl
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.check_updates_btn)) }
                    if (latestReleaseUrl != null) {
                        OutlinedButton(
                            onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(latestReleaseUrl))) } },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.settings_open_release)) }
                    }
                    Button(
                        onClick = {
                            val body = buildString {
                                appendLine("App: HORUS Audio Suite ${BuildConfig.VERSION_NAME}")
                                appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                                if (includeAddressInFeedback && !selectedDeviceAddress.isNullOrBlank()) {
                                    appendLine("Selected Bluetooth Address (masked, user opt-in): ${BluetoothMacMasker.mask(selectedDeviceAddress)}")
                                }
                            }
                            val intent = Intent(Intent.ACTION_SENDTO).apply {
                                data = Uri.parse("mailto:abbasahmedower@gmail.com")
                                putExtra(Intent.EXTRA_SUBJECT, "HORUS ${BuildConfig.VERSION_NAME} feedback")
                                putExtra(Intent.EXTRA_TEXT, body)
                            }
                            val launched = runCatching { context.startActivity(intent); true }.getOrDefault(false)
                            if (!launched) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("HORUS Feedback", "abbasahmedower@gmail.com\n\n$body"))
                                feedbackNotice = "No email app found; copied address and diagnostics to clipboard."
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.feedback_btn)) }
                    feedbackNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    OutlinedButton(
                        onClick = { showAboutScreen = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.settings_about_btn)) }
                }
            }
        }
    }
}
