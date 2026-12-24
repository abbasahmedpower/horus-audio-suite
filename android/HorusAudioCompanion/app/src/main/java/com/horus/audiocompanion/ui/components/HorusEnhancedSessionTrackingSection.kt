package com.horus.audiocompanion.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.boost.EnhancedTrackingUiState
import com.horus.audiocompanion.audio.boost.HorusEnhancedSessionTracker
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

/**
 * Isolated WP-02.01D Enhanced External Session Tracking & Android 14-16 Setup Guidance section.
 * Contains zero AudioEffect or dumpsys business logic; delegates all actions to ViewModel/coordinator.
 */
@Composable
fun HorusEnhancedSessionTrackingSection(
    state: EnhancedTrackingUiState,
    onToggleEnhancedTracking: (Boolean) -> Unit,
    onReconcileNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var copyFeedback by remember { mutableStateOf<String?>(null) }

    val dumpLabel = stringResource(
        if (state.dumpPermissionGranted) R.string.enhanced_track_perm_granted else R.string.enhanced_track_perm_missing,
    )
    val notifLabel = stringResource(
        if (state.notificationAccessGranted) R.string.enhanced_track_perm_granted else R.string.enhanced_track_perm_missing,
    )

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.enhanced_track_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.enhanced_track_toggle_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.enhanced_track_toggle_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorusSwitch(
                    checked = state.enabled,
                    onCheckedChange = onToggleEnhancedTracking,
                    contentDescriptionLabel = stringResource(R.string.enhanced_track_toggle_title),
                )
            }

            Text(
                text = stringResource(R.string.enhanced_track_dump_status_fmt, dumpLabel),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(R.string.enhanced_track_notif_status_fmt, notifLabel),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(
                    R.string.enhanced_track_discovered_fmt,
                    state.discoveredSessions.size,
                    state.lastStatus.name,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                Button(
                    enabled = state.enabled,
                    onClick = onReconcileNow,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.enhanced_track_reconcile_btn))
                }
                OutlinedButton(
                    onClick = {
                        val cmd = HorusEnhancedSessionTracker.ADB_GRANT_DUMP_CMD
                        val copied = runCatching {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("HORUS DUMP ADB", cmd))
                            true
                        }.getOrDefault(false)
                        copyFeedback = context.getString(
                            if (copied) R.string.enhanced_track_adb_copied else R.string.oem_diag_copy_failed,
                        )
                    },
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.enhanced_track_copy_adb_btn))
                }
            }

            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                },
                shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
            ) {
                Text(stringResource(R.string.enhanced_track_open_notif_btn))
            }

            Text(
                text = stringResource(R.string.enhanced_track_oem_setup_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            copyFeedback?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
