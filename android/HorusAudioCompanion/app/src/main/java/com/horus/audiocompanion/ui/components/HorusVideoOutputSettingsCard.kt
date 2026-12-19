package com.horus.audiocompanion.ui.components

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.data.HorusPreferencesRepository
import com.horus.audiocompanion.media.video.HdmiAudioOutputMode
import com.horus.audiocompanion.media.video.HorusHdmiProbe
import com.horus.audiocompanion.media.video.VideoDecoderPreference
import com.horus.audiocompanion.media.video.VideoOutputSettings
import kotlinx.coroutines.launch

@Composable
fun HorusVideoOutputSettingsCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember(context) { HorusPreferencesRepository(context) }
    val settings by repo.videoOutputSettings.collectAsState(initial = VideoOutputSettings())
    val hdmiStatus = remember(context) { HorusHdmiProbe.inspect(context) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.settings_decoder_hdmi_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.settings_default_decoder_label),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(VideoDecoderPreference.entries) { pref ->
                    val label = if (pref == VideoDecoderPreference.HW_PLUS) "HW+" else pref.name
                    FilterChip(
                        selected = settings.defaultDecoderMode == pref,
                        onClick = { scope.launch { repo.setVideoOutputSettings(settings.copy(defaultDecoderMode = pref)) } },
                        label = { Text(label) },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_seamless_fallback_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.settings_seamless_fallback_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorusSwitch(
                    checked = settings.seamlessAutoFallback,
                    onCheckedChange = { enabled -> scope.launch { repo.setVideoOutputSettings(settings.copy(seamlessAutoFallback = enabled)) } },
                    contentDescriptionLabel = stringResource(R.string.settings_seamless_fallback_title),
                )
            }
            Text(
                text = if (hdmiStatus.hasExternalDisplay || hdmiStatus.hasHdmiAudioSink) {
                    stringResource(
                        R.string.settings_hdmi_status_connected,
                        hdmiStatus.presentationDisplayCount,
                        hdmiStatus.hdmiAudioSinkCount,
                    )
                } else {
                    stringResource(R.string.settings_hdmi_status_none)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_hdmi_external_display), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.settings_hdmi_external_display_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorusSwitch(
                    checked = settings.hdmiExternalDisplayEnabled,
                    onCheckedChange = { enabled -> scope.launch { repo.setVideoOutputSettings(settings.copy(hdmiExternalDisplayEnabled = enabled)) } },
                    contentDescriptionLabel = stringResource(R.string.settings_hdmi_external_display),
                )
            }
            Text(
                text = stringResource(R.string.settings_hdmi_audio_mode_label),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(HdmiAudioOutputMode.entries) { mode ->
                    val label = when (mode) {
                        HdmiAudioOutputMode.PROCESSED_PCM -> stringResource(R.string.settings_hdmi_audio_pcm)
                        HdmiAudioOutputMode.HDMI_PASSTHROUGH -> stringResource(R.string.settings_hdmi_audio_passthrough)
                    }
                    FilterChip(
                        selected = settings.hdmiAudioMode == mode,
                        onClick = { scope.launch { repo.setVideoOutputSettings(settings.copy(hdmiAudioMode = mode)) } },
                        label = { Text(label) },
                    )
                }
            }
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_CAST_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure {
                        Toast.makeText(context, context.getString(R.string.settings_cast_unavailable), Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.settings_cast_shortcut))
            }
        }
    }
}
