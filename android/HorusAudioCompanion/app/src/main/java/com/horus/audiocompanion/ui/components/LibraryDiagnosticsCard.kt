package com.horus.audiocompanion.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.viewmodel.LibraryDiagnosticsSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Self-explaining Library & MediaStore Diagnostics panel (Task 1).
 * Shown in the Lab tab and optionally in Debug mode on the Music screen.
 */
@Composable
fun LibraryDiagnosticsCard(
    diagnostics: LibraryDiagnosticsSnapshot,
    modifier: Modifier = Modifier,
) {
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val lastScanTime = diagnostics.lastAudioScanEpochMs?.let { timeFmt.format(Date(it)) } ?: "--"

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
        ) {
            Text(
                text = stringResource(R.string.library_diag_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            DiagLine(stringResource(R.string.library_diag_audio_perm), diagnostics.audioPermissionLabel)
            DiagLine(stringResource(R.string.library_diag_video_perm), diagnostics.videoPermissionState.name)
            DiagLine(
                stringResource(R.string.library_diag_rows),
                "${diagnostics.mediaStoreAudioRows} / ${diagnostics.mediaStoreVideoRows}",
            )
            DiagLine(
                stringResource(R.string.library_diag_last_scan),
                "$lastScanTime (${diagnostics.lastAudioScanDurationMs} ms)" +
                    (diagnostics.lastAudioScanError?.let { " • ERR: $it" } ?: ""),
            )
            DiagLine(
                stringResource(R.string.library_diag_observers),
                "${diagnostics.audioObserverEventCount} / ${diagnostics.videoObserverEventCount}",
            )
            DiagLine(
                stringResource(R.string.library_diag_query),
                "'${diagnostics.currentQuery}' -> norm='${diagnostics.normalizedQuery}' • " +
                    "audio=${diagnostics.filteredAudioCount} video=${diagnostics.filteredVideoCount} (${diagnostics.lastFilterDurationMs} ms)",
            )
        }
    }
}

@Composable
private fun DiagLine(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
}

/**
 * Android 13/14 Partial Media Access banner (Task 2) with clear explanation and
 * "Grant Full Access" action launching Android App Settings / permission picker.
 */
@Composable
fun PartialMediaAccessBanner(
    onSelectMore: () -> Unit,
    onGrantFullAccess: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.library_partial_access_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.library_partial_access_desc),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                Button(
                    onClick = onGrantFullAccess,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.library_grant_full_access))
                }
                OutlinedButton(
                    onClick = onSelectMore,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.video_select_more))
                }
            }
        }
    }
}

fun openAppPermissionsSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * Fast-scroll vertical index rail for large local music libraries (Task 5).
 */
@Composable
fun MusicFastScrollRail(
    buckets: List<Pair<String, Int>>,
    onJumpToIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (buckets.size < 2) return
    Surface(
        modifier = modifier
            .fillMaxHeight()
            .widthIn(min = 32.dp),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusPill),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(vertical = HorusDesignTokens.SpaceXs, horizontal = HorusDesignTokens.SpaceXs),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            buckets.forEach { (label, idx) ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { onJumpToIndex(idx) }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
    }
}
