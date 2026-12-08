package com.horus.audiocompanion.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.horus.audiocompanion.data.HorusUpdateChecker
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.BuildConfig
import com.horus.audiocompanion.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HorusSettingsScreen(
    backgroundMonitoring: Boolean,
    crashReportingOptIn: Boolean,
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
    var includeAddressInFeedback by remember { mutableStateOf(false) }
    var feedbackNotice by remember { mutableStateOf<String?>(null) }
    var liveUpdateStatus by remember(updateStatusText) { mutableStateOf(updateStatusText) }
    var latestReleaseUrl by remember { mutableStateOf<String?>(null) }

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
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Audio & Safety", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Limiter ceiling: -1.0 dBTP (always active in HORUS PCM chain)")
                    OutlinedButton(onClick = onResetHighGainConfirmation) {
                        Text("Reset High-Gain (> +20 dB) Confirmation")
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Devices & Privacy", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Background passive BLE scan", modifier = Modifier.weight(1f))
                        Switch(checked = backgroundMonitoring, onCheckedChange = onToggleBackgroundMonitoring)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Opt-in local crash/diagnostics logs", modifier = Modifier.weight(1f))
                        Switch(checked = crashReportingOptIn, onCheckedChange = onToggleCrashReporting)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Include device address in feedback", modifier = Modifier.weight(1f))
                        Switch(checked = includeAddressInFeedback, onCheckedChange = { includeAddressInFeedback = it })
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Updates & Feedback", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
                    ) {
                        Text(stringResource(R.string.check_updates_btn))
                    }
                    if (latestReleaseUrl != null) {
                        OutlinedButton(
                            onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(latestReleaseUrl))) } },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Open Release Page")
                        }
                    }
                    Button(
                        onClick = {
                            val body = buildString {
                                appendLine("App: HORUS Audio Suite ${BuildConfig.VERSION_NAME}")
                                appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                                if (includeAddressInFeedback && !selectedDeviceAddress.isNullOrBlank()) {
                                    appendLine("Selected Bluetooth Address (user opt-in): $selectedDeviceAddress")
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
                    ) {
                        Text(stringResource(R.string.feedback_btn))
                    }
                    if (feedbackNotice != null) {
                        Text(feedbackNotice!!, style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(
                        onClick = {
                            val shareText = "HORUS Audio Suite ${BuildConfig.VERSION_NAME} — Eng/Abbas AboAlatta / CyberHorus Tech\nhttps://github.com/abbasahmedpower/horus-audio-suite"
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, shareText)
                            }
                            context.startActivity(Intent.createChooser(shareIntent, "Share HORUS"))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.share_app_btn))
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("About", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("HORUS Audio Suite ${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE})")
                    Text("Owner: Eng/Abbas AboAlatta — CyberHorus Tech")
                    Text("Path A: HORUS PCM DSP (0..+64 dB request, -1.0 dBTP limiter always ON). Path B: External AudioEffect is OEM-dependent and not guaranteed for every app (Spotify/YouTube).")
                    Text("BLE policy: Read-only · ENC is software noise reduction, not hardware ANC · No default IPTV playlists.")
                    OutlinedButton(
                        onClick = {
                            val uri = Uri.parse("https://github.com/abbasahmedpower/horus-audio-suite")
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.about_github_btn))
                    }
                }
            }
        }
    }
}
