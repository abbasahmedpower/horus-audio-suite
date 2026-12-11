package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.EarbudsBatteryFormatter
import com.horus.audiocompanion.bluetooth.EarbudsCatalogEntry
import com.horus.audiocompanion.bluetooth.TelemetrySource
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

@Composable
fun BatterySlotCard(
    title: String,
    percent: Int?,
    charging: Boolean,
    source: TelemetrySource,
    modifier: Modifier = Modifier,
    unavailableHint: String? = null,
) {
    val unavailableText = stringResource(R.string.not_exposed_by_device)
    val validPercent = percent?.takeIf { it in 0..100 }
    Card(modifier = modifier, shape = RoundedCornerShape(HorusDesignTokens.RadiusTile)) {
        Column(modifier = Modifier.padding(HorusDesignTokens.SpaceLg), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(
                text = EarbudsBatteryFormatter.formatPercentOrUnavailable(validPercent, unavailableText),
                style = if (validPercent != null) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            if (validPercent != null) {
                LinearProgressIndicator(
                    progress = { validPercent / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = if (charging) stringResource(R.string.charging_label) else stringResource(R.string.discharging_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else if (unavailableHint != null) {
                Text(unavailableHint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                text = stringResource(R.string.source_tag_fmt, source.shortCode),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun EarbudsModelPickerDialog(
    catalogEntries: List<EarbudsCatalogEntry>,
    onSelectModel: (EarbudsCatalogEntry?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.select_earbuds_model_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                TextButton(
                    onClick = {
                        onSelectModel(null)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.auto_detect_option))
                }
                catalogEntries.forEach { entry ->
                    TextButton(
                        onClick = {
                            onSelectModel(entry)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text("${entry.displayName} (${entry.modelId})")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}
