package com.horus.audiocompanion.ui

import android.content.Context
import android.media.AudioManager
import android.media.MediaCodecList
import android.os.Build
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ai.HorusAiTelemetryState
import com.horus.audiocompanion.audio.BoostPocResult
import com.horus.audiocompanion.audio.HorusBoostPoc
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.audio.anc.DualMicCaptureSessionSnapshot
import com.horus.audiocompanion.audio.anc.LatencyLabRecord
import com.horus.audiocompanion.audio.guards.GuardSeverity
import com.horus.audiocompanion.audio.guards.GuardStatus
import com.horus.audiocompanion.engine.HorusLog
import com.horus.audiocompanion.service.OemBatteryGuidance
import com.horus.audiocompanion.ui.components.AncLatencyLabCard
import com.horus.audiocompanion.ui.components.HorusAiRuntimeCard
import com.horus.audiocompanion.ui.components.HorusScreenStateCard
import com.horus.audiocompanion.ui.components.HorusScreenStateKind
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.ui.components.LibraryDiagnosticsCard
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.viewmodel.LibraryDiagnosticsSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DiagnosticsScreen(
    sessionBrainState: SessionBrainUiState,
    libraryDiagnostics: LibraryDiagnosticsSnapshot = LibraryDiagnosticsSnapshot(),
    guardStatuses: List<GuardStatus> = emptyList(),
    onRequestMicPermission: () -> Unit = {},
    onRunTruthProbe: () -> Unit = {},
    onToggleMeasuredSessionZero: (Boolean) -> Unit = {},
    onToggleShizukuDiscovery: (Boolean) -> Unit = {},
    onPollShizuku: () -> Unit = {},
    onToggleExperimentalCapture: (Boolean) -> Unit = {},
    latencyLabRecords: Map<String, LatencyLabRecord> = emptyMap(),
    dualMicSnapshot: DualMicCaptureSessionSnapshot? = null,
    ancLabBusy: Boolean = false,
    onRunLatencyLab: () -> Unit = {},
    onRunDualMicProbe: () -> Unit = {},
    aiRuntimeTelemetry: HorusAiTelemetryState = HorusAiTelemetryState(),
    onToggleAiRuntime: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scope = rememberCoroutineScope()
    var logs by remember { mutableStateOf(HorusLog.dump()) }
    var pocResult by remember { mutableStateOf(BoostPocResult()) }
    var pocRunning by remember { mutableStateOf(false) }
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val outputs = remember(logs) { runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty() }
    val playbacks = remember(logs) { runCatching { audioManager.activePlaybackConfigurations }.getOrNull().orEmpty() }
    val sampleRate = remember { audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) ?: "--" }
    val framesPerBuf = remember { audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER) ?: "--" }
    val codecs = remember {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder }
                .flatMap { it.supportedTypes.toList() }
                .filter { it.startsWith("audio/") || it.startsWith("video/") }
                .distinct().sorted().take(8)
        }.getOrDefault(emptyList())
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(HorusDesignTokens.RadiusCard)) {
                Column(modifier = Modifier.padding(HorusDesignTokens.SpaceLg), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                    Text(stringResource(R.string.diag_device_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) • ${Build.MANUFACTURER} ${Build.MODEL}", style = MaterialTheme.typography.bodySmall)
                    Text("$sampleRate Hz • $framesPerBuf frames • Streams: ${playbacks.size}", style = MaterialTheme.typography.bodySmall)
                    Text(outputs.joinToString { "${it.productName}(${it.type})" }, style = MaterialTheme.typography.bodySmall)
                    Text(codecs.joinToString(), style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        item {
            HorusAiRuntimeCard(
                telemetry = aiRuntimeTelemetry,
                onToggleRuntime = onToggleAiRuntime,
            )
        }

        item {
            LibraryDiagnosticsCard(diagnostics = libraryDiagnostics)
        }

        item {
            AncLatencyLabCard(
                latencyRecords = latencyLabRecords,
                dualMicSnapshot = dualMicSnapshot,
                isBusy = ancLabBusy,
                onRunLatencyLab = onRunLatencyLab,
                onRunDualMicProbe = onRunDualMicProbe,
            )
        }

        item {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(HorusDesignTokens.RadiusCard)) {
                Column(modifier = Modifier.padding(HorusDesignTokens.SpaceLg), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                    Text(stringResource(R.string.diag_backends_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(sessionBrainState.activeRouteKey.storageKey, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                    Text(sessionBrainState.tier1Status, style = MaterialTheme.typography.bodySmall)
                    Text(sessionBrainState.tier3ProbeStatus, style = MaterialTheme.typography.bodySmall)
                    val probe = sessionBrainState.currentRouteProbe
                    if (probe == null) {
                        Text(stringResource(R.string.diag_truth_probe_not_run), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Text("Own: ${probe.ownSessionLoudness.verdict.name} (${probe.ownSessionLoudness.measuredDeltaDb?.let { "%.2f dB".format(it) } ?: "N/A"})", style = MaterialTheme.typography.bodySmall)
                        Text("Session-0: ${probe.globalSessionZeroLoudness.verdict.name} (${probe.globalSessionZeroLoudness.measuredDeltaDb?.let { "%.2f dB".format(it) } ?: "N/A"})", style = MaterialTheme.typography.bodySmall)
                        Text("Dynamics: ${probe.dynamicsProcessing.verdict.name} (${probe.dynamicsProcessing.measuredDeltaDb?.let { "%.2f dB".format(it) } ?: "N/A"})", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(
                        onClick = onRunTruthProbe,
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text(stringResource(R.string.diag_run_truth_probe))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.diag_session_zero_title), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                stringResource(if (probe?.sessionZeroVerified == true) R.string.diag_session_zero_verified else R.string.diag_session_zero_locked),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        HorusSwitch(
                            checked = sessionBrainState.tier3GlobalMixEnabled,
                            enabled = probe?.sessionZeroVerified == true || sessionBrainState.tier3GlobalMixEnabled,
                            onCheckedChange = onToggleMeasuredSessionZero,
                            contentDescriptionLabel = stringResource(R.string.diag_session_zero_title),
                        )
                    }
                }
            }
        }

        item {
            if (sessionBrainState.perAppResults.isEmpty()) {
                HorusScreenStateCard(
                    kind = HorusScreenStateKind.EMPTY,
                    title = stringResource(R.string.diag_per_app_title, 0),
                    description = stringResource(R.string.boost_external_apps_empty),
                )
            } else {
                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(HorusDesignTokens.RadiusCard)) {
                    Column(modifier = Modifier.padding(HorusDesignTokens.SpaceLg), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                        Text(stringResource(R.string.diag_per_app_title, sessionBrainState.perAppResults.size), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        sessionBrainState.perAppResults.forEach { app ->
                            Text("• ${app.formatSummaryLine()}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        item {
            val shizuku = sessionBrainState.shizukuState
            val capture = sessionBrainState.playbackCaptureState
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(HorusDesignTokens.RadiusCard)) {
                Column(modifier = Modifier.padding(HorusDesignTokens.SpaceLg), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                    Text(stringResource(R.string.diag_optional_tiers_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.diag_shizuku_title), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            Text("${shizuku.status.name}: ${shizuku.detail}", style = MaterialTheme.typography.bodySmall)
                        }
                        HorusSwitch(checked = shizuku.optedIn, onCheckedChange = onToggleShizukuDiscovery, contentDescriptionLabel = stringResource(R.string.diag_shizuku_title))
                    }
                    if (shizuku.optedIn) {
                        OutlinedButton(
                            onClick = onPollShizuku,
                            shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                        ) { Text(stringResource(R.string.diag_shizuku_poll)) }
                    }
                    HorizontalDivider()
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.diag_capture_title), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            Text("${capture.status.name}: ${capture.detail}", style = MaterialTheme.typography.bodySmall)
                        }
                        HorusSwitch(checked = capture.optedIn, onCheckedChange = onToggleExperimentalCapture, contentDescriptionLabel = stringResource(R.string.diag_capture_title))
                    }
                }
            }
        }

        item {
            val checklist = remember { OemBatteryGuidance.buildChecklistForContext(context) }
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(HorusDesignTokens.RadiusCard)) {
                Column(modifier = Modifier.padding(HorusDesignTokens.SpaceLg), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                    Text(if (isRtl) checklist.titleAr else checklist.titleEn, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    val steps = if (isRtl) checklist.stepsAr else checklist.stepsEn
                    steps.forEachIndexed { idx, step -> Text("${idx + 1}. $step", style = MaterialTheme.typography.bodySmall) }
                    OutlinedButton(
                        onClick = { OemBatteryGuidance.openOemBatterySettings(context) },
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) { Text(stringResource(R.string.diag_oem_battery_btn)) }
                }
            }
        }

        if (guardStatuses.isNotEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(HorusDesignTokens.RadiusCard)) {
                    Column(modifier = Modifier.padding(HorusDesignTokens.SpaceLg), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                        guardStatuses.forEach { guard ->
                            val badgeColor = when (guard.severity) {
                                GuardSeverity.OK -> MaterialTheme.colorScheme.primary
                                GuardSeverity.WARNING -> MaterialTheme.colorScheme.tertiary
                                GuardSeverity.INTERVENING -> MaterialTheme.colorScheme.secondary
                                GuardSeverity.BLOCKED -> MaterialTheme.colorScheme.error
                            }
                            Text("${guard.title} • ${guard.severity.name}", style = MaterialTheme.typography.labelMedium, color = badgeColor, fontWeight = FontWeight.SemiBold)
                            Text(guard.summary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(HorusDesignTokens.RadiusCard)) {
                Column(modifier = Modifier.padding(HorusDesignTokens.SpaceLg), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                    Text(stringResource(R.string.diag_poc_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text("${pocResult.verdict.name} • ${pocResult.details}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                        Button(
                            enabled = !pocRunning,
                            onClick = {
                                pocRunning = true
                                scope.launch {
                                    pocResult = withContext(Dispatchers.IO) { HorusBoostPoc.runGlobalSessionZeroPoc(context, playInternalTestTone = true) }
                                    logs = HorusLog.dump(); pocRunning = false
                                }
                            },
                            shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                        ) { Text(stringResource(R.string.diag_poc_tone)) }
                        OutlinedButton(
                            enabled = !pocRunning,
                            onClick = {
                                pocRunning = true
                                scope.launch {
                                    pocResult = withContext(Dispatchers.IO) { HorusBoostPoc.runGlobalSessionZeroPoc(context, playInternalTestTone = false) }
                                    logs = HorusLog.dump(); pocRunning = false
                                }
                            },
                            shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                        ) { Text(stringResource(R.string.diag_poc_third_party)) }
                    }
                    TextButton(onClick = onRequestMicPermission) { Text(stringResource(R.string.diag_grant_mic)) }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("HorusLog (${logs.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                TextButton(onClick = { logs = HorusLog.dump() }) { Text(stringResource(R.string.diag_refresh_log)) }
            }
        }
        items(logs.asReversed()) { line ->
            Text(line, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
        }
    }
}
