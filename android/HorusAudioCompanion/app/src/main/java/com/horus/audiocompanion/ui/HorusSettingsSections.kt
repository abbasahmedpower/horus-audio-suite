package com.horus.audiocompanion.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import com.horus.audiocompanion.BuildConfig
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.BluetoothMacMasker
import com.horus.audiocompanion.data.HorusSettingsBackupCodec
import com.horus.audiocompanion.data.HorusSettingsSnapshot
import com.horus.audiocompanion.data.HorusUpdateChecker
import com.horus.audiocompanion.earbuds.SupportBundleRecorder
import com.horus.audiocompanion.earbuds.TroubleshooterEngine
import com.horus.audiocompanion.ui.components.HorusSwitch
import kotlinx.coroutines.launch

@Composable
internal fun HorusSettingsBackupCard(
    settingsSnapshot: HorusSettingsSnapshot,
    backupStatus: String?,
    onBackupStatusChange: (String) -> Unit,
    onOpenImportDialog: () -> Unit,
) {
    val context = LocalContext.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.settings_sec5_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val json = HorusSettingsBackupCodec.exportToJson(settingsSnapshot)
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("HORUS Settings Backup", json))
                        onBackupStatusChange("Exported JSON (${json.length} bytes) copied to clipboard.")
                    },
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.settings_export_json_btn)) }
                OutlinedButton(
                    onClick = onOpenImportDialog,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.settings_import_json_btn)) }
            }
            backupStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
    }
}

@Composable
internal fun HorusSettingsPermissionsCard(
    audioPermGranted: Boolean,
    videoPermStateName: String,
    overlayGranted: Boolean,
) {
    val context = LocalContext.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.settings_sec4_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Audio Library: ${if (audioPermGranted) "GRANTED" else "NOT GRANTED"}", style = MaterialTheme.typography.bodySmall)
            Text("Video Library: $videoPermStateName", style = MaterialTheme.typography.bodySmall)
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
}

@Composable
internal fun HorusSettingsTroubleshooterCard(
    selectedDeviceAddress: String?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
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
}

@Composable
internal fun HorusSettingsPrivacyUpdatesSection(
    settingsSnapshot: HorusSettingsSnapshot,
    backgroundMonitoring: Boolean,
    crashReportingOptIn: Boolean,
    updateStatusText: String,
    maskedDeviceAddress: String?,
    onDismissRatingPrompt: () -> Unit,
    onToggleBackgroundMonitoring: (Boolean) -> Unit,
    onToggleCrashReporting: (Boolean) -> Unit,
    onCheckUpdates: () -> Unit,
    onShowAbout: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var includeAddressInFeedback by remember { mutableStateOf(false) }
    var feedbackNotice by remember { mutableStateOf<String?>(null) }
    var liveUpdateStatus by remember(updateStatusText) { mutableStateOf(updateStatusText) }
    var latestReleaseUrl by remember { mutableStateOf<String?>(null) }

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
                        if (includeAddressInFeedback && !maskedDeviceAddress.isNullOrBlank()) {
                            appendLine("Selected Bluetooth Address (masked, user opt-in): $maskedDeviceAddress")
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
                onClick = onShowAbout,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.settings_about_btn)) }
        }
    }
}
