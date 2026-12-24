package com.horus.audiocompanion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ui.components.HorusSwitch

@Composable
internal fun BassBoostControl(
    strength: Int,
    onStrengthChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    session0Locked: Boolean = false,
    session0GlobalActive: Boolean = true,
) {
    val safeStrength = strength.coerceIn(0, 1000)
    val enabled = safeStrength > 0
    val gainDb = safeStrength / 1000f * 15.8f
    val status = when {
        session0Locked -> stringResource(R.string.studio_dsp_status_session0_locked)
        enabled && session0GlobalActive -> stringResource(R.string.studio_dsp_status_global_and_pcm_active)
        enabled -> stringResource(R.string.studio_dsp_status_internal_active)
        else -> stringResource(R.string.studio_dsp_status_bypassed)
    }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.studio_bass_boost_title), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.studio_bass_boost_status_fmt, status),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorusSwitch(
                checked = enabled,
                onCheckedChange = { onStrengthChange(if (it) safeStrength.coerceAtLeast(100) else 0) },
                contentDescriptionLabel = stringResource(R.string.studio_bass_boost_title),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Slider(
                value = safeStrength.toFloat(),
                onValueChange = { onStrengthChange(it.toInt().coerceIn(0, 1000)) },
                valueRange = 0f..1000f,
                modifier = Modifier.weight(1f),
            )
            Text(stringResource(R.string.studio_bass_boost_db_fmt, gainDb))
        }
        OutlinedButton(onClick = { onStrengthChange(0) }) {
            Text(stringResource(R.string.studio_bass_boost_reset))
        }
    }
}
