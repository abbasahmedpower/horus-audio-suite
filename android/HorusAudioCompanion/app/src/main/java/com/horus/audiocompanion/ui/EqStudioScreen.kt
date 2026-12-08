package com.horus.audiocompanion.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.DspSelectionMode
import com.horus.audiocompanion.audio.HorusDspMath
import com.horus.audiocompanion.audio.HorusDspPreset
import com.horus.audiocompanion.ui.theme.SemanticColors
import com.horus.audiocompanion.viewmodel.DspUiState
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
fun EqStudioScreen(
    state: DspUiState,
    onSelectMode: (DspSelectionMode) -> Unit,
    onSelectPreset: (HorusDspPreset) -> Unit,
    onUpdateBand: (Int, Float) -> Unit,
    onSetDigitalGain: (Float) -> Unit,
    onSetAdaptive: (Boolean) -> Unit,
    onPlayStop: () -> Unit,
    onConfirmHighGain: () -> Unit,
    onDismissWarning: () -> Unit,
    onExportBenchmarkSaf: () -> Unit,
    onResetEq: () -> Unit = {
        HorusDspMath.BAND_FREQUENCIES_HZ.indices.forEach { idx -> onUpdateBand(idx, 0f) }
    },
) {
    val haptic = LocalHapticFeedback.current
    if (state.showHighGainWarning) {
        AlertDialog(
            onDismissRequest = onDismissWarning,
            title = { Text(stringResource(R.string.high_gain_warn_title)) },
            text = { Text(stringResource(R.string.high_gain_warn_body)) },
            confirmButton = { Button(onClick = onConfirmHighGain) { Text(stringResource(R.string.confirm_play)) } },
            dismissButton = { OutlinedButton(onClick = onDismissWarning) { Text(stringResource(R.string.cancel)) } },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.eq_studio_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.eq_scope_note), style = MaterialTheme.typography.bodySmall)
                FrequencyResponseCanvas(state.bandsDb)
                Text("Safe Preamp: ${"%.2f".format(state.appliedConfig.effectivePreampDb)} dB | Summed Peak: ${"%.2f".format(state.appliedConfig.summedEqPeakDb)} dB", style = MaterialTheme.typography.bodySmall)

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DspSelectionMode.entries.forEach { mode ->
                        FilterChip(
                            selected = state.selectionMode == mode,
                            onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelectMode(mode) },
                            label = { Text(mode.name) },
                        )
                    }
                }
                Text("Digital Gain: +${(state.digitalGainDb * 10f).roundToInt() / 10f} dB (0..+64 dB, -1.0 dBTP limiter)")
                Slider(value = state.digitalGainDb, onValueChange = onSetDigitalGain, valueRange = 0f..64f)

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("Adaptive DSP Rules (Non-AI)")
                    Switch(checked = state.adaptiveRules, onCheckedChange = onSetAdaptive)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorusDspPreset.entries.take(3).forEach { p ->
                        FilterChip(selected = state.selectedPreset == p, onClick = { onSelectPreset(p) }, label = { Text(p.displayName) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onPlayStop) {
                        Text(stringResource(if (state.metering.isPlaying) R.string.eq_stop_btn else R.string.eq_play_btn))
                    }
                    OutlinedButton(onClick = onExportBenchmarkSaf) { Text(stringResource(R.string.eq_export_btn)) }
                }
                Text(
                    "Requested Gain: +${"%.1f".format(state.digitalGainDb)} dB | " +
                        "Actual Applied: ${"%+.1f".format(state.appliedConfig.appliedInputGainDb)} dB | " +
                        "Limiter Reduction: -${"%.2f".format(state.metering.gainReductionDb)} dB",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Session ${state.metering.audioSessionId} | Out Peak: ${"%.1f".format(state.metering.outputPeakDbfs)} dBFS (Ceiling -1.0 dBTP)",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("10-Band Parametric EQ", style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(onClick = onResetEq) {
                        Text("Reset 0 dB")
                    }
                }
                HorusDspMath.BAND_FREQUENCIES_HZ.forEachIndexed { idx, hz ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("${hz.toInt()}Hz", modifier = Modifier.width(56.dp), style = MaterialTheme.typography.labelSmall)
                        Slider(
                            value = state.bandsDb[idx],
                            onValueChange = { onUpdateBand(idx, it) },
                            valueRange = -12f..12f,
                            modifier = Modifier.weight(1f),
                        )
                        Text("${"%.1f".format(state.bandsDb[idx])}dB", modifier = Modifier.width(48.dp), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun FrequencyResponseCanvas(bandsDb: FloatArray) {
    // Keep 20 Hz -> 20 kHz frequency axis strictly Left-to-Right even in Arabic RTL locales
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp)
                .semantics { contentDescription = "10-band parametric EQ frequency response curve" },
        ) {
            val filters = bandsDb.indices.map { i ->
                HorusDspMath.peakingBiquad(HorusDspMath.BAND_FREQUENCIES_HZ[i].toDouble(), bandsDb[i].toDouble())
            }
            val path = Path()
            val points = 80
            val logMin = log10(20.0)
            val logMax = log10(20000.0)
            for (i in 0 until points) {
                val f = 10.0.pow(logMin + (logMax - logMin) * i / (points - 1))
                val db = filters.sumOf { HorusDspMath.evalMagnitudeDb(it, f) }.toFloat().coerceIn(-12f, 12f)
                val x = size.width * i / (points - 1)
                val y = size.height * (0.5f - (db / 24f))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path = path, color = SemanticColors.CyberCyan, style = Stroke(width = 3f, cap = StrokeCap.Round))
        }
    }
}
