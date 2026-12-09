package com.horus.audiocompanion.ui

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaCodecList
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.audio.BoostPocResult
import com.horus.audiocompanion.audio.HorusBoostPoc
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.audio.guards.GuardSeverity
import com.horus.audiocompanion.audio.guards.GuardStatus
import com.horus.audiocompanion.engine.HorusLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DiagnosticsScreen(
    sessionBrainState: SessionBrainUiState,
    guardStatuses: List<GuardStatus> = emptyList(),
    onRequestMicPermission: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var logs by remember { mutableStateOf(HorusLog.dump()) }
    var pocResult by remember { mutableStateOf(BoostPocResult()) }
    var pocRunning by remember { mutableStateOf(false) }
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val outputs = remember(logs) {
        runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
    }
    val playbacks = remember(logs) {
        runCatching { audioManager.activePlaybackConfigurations }.getOrNull().orEmpty()
    }
    val sampleRate = remember { audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) ?: "Unknown" }
    val framesPerBuf = remember { audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER) ?: "Unknown" }
    val codecs = remember {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder }
                .flatMap { it.supportedTypes.toList() }
                .filter { it.startsWith("audio/") || it.startsWith("video/") }
                .distinct()
                .sorted()
                .take(8)
        }.getOrDefault(emptyList())
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Device & Audio Diagnostics", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) • ${Build.MANUFACTURER} ${Build.MODEL}", style = MaterialTheme.typography.bodySmall)
                    Text("Output SR: $sampleRate Hz • Frames/Buf: $framesPerBuf", style = MaterialTheme.typography.bodySmall)
                    Text("Active Playback Configs: ${playbacks.size}", style = MaterialTheme.typography.bodySmall)
                    Text("Outputs (${outputs.size}): ${outputs.joinToString { "${it.productName}(${it.type})" }}", style = MaterialTheme.typography.bodySmall)
                    Text("Codecs sample: ${codecs.joinToString()}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Effect Backends", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(sessionBrainState.tier1Status, style = MaterialTheme.typography.bodySmall)
                    Text(sessionBrainState.tier3ProbeStatus, style = MaterialTheme.typography.bodySmall)
                    Text(sessionBrainState.tier4RootStatus, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        if (guardStatuses.isNotEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "HORUS Safety Guards (${guardStatuses.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        guardStatuses.forEach { guard ->
                            val badgeColor = when (guard.severity) {
                                GuardSeverity.OK -> MaterialTheme.colorScheme.primary
                                GuardSeverity.WARNING -> MaterialTheme.colorScheme.tertiary
                                GuardSeverity.INTERVENING -> MaterialTheme.colorScheme.secondary
                                GuardSeverity.BLOCKED -> MaterialTheme.colorScheme.error
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${guard.title} • ${guard.severity.name}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = badgeColor,
                                    )
                                    Text(guard.summary, style = MaterialTheme.typography.bodySmall)
                                }
                                if (guard.metric.isNotEmpty()) {
                                    Text(
                                        guard.metric,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("STEP 1: Global Session-0 Boost POC", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Verdict: ${pocResult.verdict.name} • ${pocResult.details}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (pocResult.matrixRowTemplate.isNotEmpty()) {
                        Text(pocResult.matrixRowTemplate, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            enabled = !pocRunning,
                            onClick = {
                                pocRunning = true
                                scope.launch {
                                    pocResult = withContext(Dispatchers.IO) {
                                        HorusBoostPoc.runGlobalSessionZeroPoc(context, playInternalTestTone = true)
                                    }
                                    logs = HorusLog.dump()
                                    pocRunning = false
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("POC (Tone)") }
                        OutlinedButton(
                            enabled = !pocRunning,
                            onClick = {
                                pocRunning = true
                                scope.launch {
                                    pocResult = withContext(Dispatchers.IO) {
                                        HorusBoostPoc.runGlobalSessionZeroPoc(context, playInternalTestTone = false)
                                    }
                                    logs = HorusLog.dump()
                                    pocRunning = false
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("POC (3rd-Party)") }
                    }
                    TextButton(onClick = onRequestMicPermission) {
                        Text("Grant RECORD_AUDIO for Visualizer(0) RMS check")
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("HorusLog (${logs.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                TextButton(onClick = { logs = HorusLog.dump() }) { Text("Refresh Log") }
            }
        }

        items(logs.asReversed()) { line ->
            Text(line, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
        }
    }
}
