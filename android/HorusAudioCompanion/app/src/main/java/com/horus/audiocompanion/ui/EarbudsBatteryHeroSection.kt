package com.horus.audiocompanion.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.ActiveBluetoothCodecSnapshot
import com.horus.audiocompanion.bluetooth.BatteryFreshnessStatus
import com.horus.audiocompanion.bluetooth.EarbudsCatalogEntry
import com.horus.audiocompanion.bluetooth.EarbudsCatalogParser
import com.horus.audiocompanion.bluetooth.EarbudsFormFactor
import com.horus.audiocompanion.bluetooth.EarbudsIdentityResolver
import com.horus.audiocompanion.bluetooth.EarbudsImageResolver
import com.horus.audiocompanion.bluetooth.HorusConnectionState
import com.horus.audiocompanion.bluetooth.LidEventState
import com.horus.audiocompanion.bluetooth.TelemetrySource
import com.horus.audiocompanion.bluetooth.UniversalCompanionUiState
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.audiocompanion.ui.components.BatterySlotCard
import com.horus.audiocompanion.ui.components.EarbudsFourViewGallery
import com.horus.audiocompanion.ui.components.EarbudsModelPickerDialog
import com.horus.audiocompanion.ui.components.UniversalDeviceHeroStrip
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Earbuds Identity + Truthful Source-Tagged L/R/Case Battery Hero Section (<= 305 lines).
 * Every displayed field carries its provenance [TelemetrySource] and never fabricates unread values.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EarbudsBatteryHeroSection(
    snap: AuthoritativeBatterySnapshot,
    isScanning: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    activeCodec: ActiveBluetoothCodecSnapshot? = null,
    onSelectManualModel: (EarbudsCatalogEntry?) -> Unit = {},
    universalState: UniversalCompanionUiState? = null,
    onPickCustomPhoto: (Uri) -> Unit = {},
    onClearCustomPhoto: () -> Unit = {},
) {
    val context = LocalContext.current
    val catalogEntries = remember(context) {
        EarbudsCatalogParser.loadFromAssets(context).entries
    }
    val identityResolver = remember(catalogEntries) {
        EarbudsIdentityResolver(catalogEntries)
    }
    val manualEntry = remember(snap.manualCatalogOverrideModelId, catalogEntries) {
        snap.manualCatalogOverrideModelId?.let { overrideId ->
            catalogEntries.firstOrNull { it.modelId.equals(overrideId, ignoreCase = true) }
        }
    }
    val resolvedIdentity = remember(
        snap.deviceName,
        snap.fastPairModelIdHex,
        snap.deviceAddress,
        manualEntry,
        identityResolver,
    ) {
        if (manualEntry != null) {
            EarbudsIdentityResolver(listOf(manualEntry)).resolve(
                bluetoothName = manualEntry.displayName,
                fastPairModelIdHex = manualEntry.fastPairModelId,
                macAddress = snap.deviceAddress,
            )
        } else {
            identityResolver.resolve(
                bluetoothName = snap.deviceName,
                fastPairModelIdHex = snap.fastPairModelIdHex,
                macAddress = snap.deviceAddress,
            )
        }
    }
    var showModelPicker by remember { mutableStateOf(false) }
    val resolvedImage = remember(resolvedIdentity) { EarbudsImageResolver.resolveOffline(resolvedIdentity) }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val updatedText = snap.lastUpdatedEpochMs?.let { timeFmt.format(Date(it)) }
        ?: stringResource(R.string.never_updated)
    val notExposed = stringResource(R.string.not_exposed_by_device)

    val connectionLabel = when (snap.connectionState) {
        HorusConnectionState.DISCONNECTED -> stringResource(R.string.conn_disconnected)
        HorusConnectionState.SCANNING -> stringResource(R.string.scanning_label)
        HorusConnectionState.DISCOVERED -> stringResource(R.string.conn_discovered)
        HorusConnectionState.IDENTIFIED -> stringResource(R.string.conn_identified)
        HorusConnectionState.CONNECTING -> stringResource(R.string.conn_connecting)
        HorusConnectionState.CONNECTED -> stringResource(R.string.conn_connected)
        HorusConnectionState.RECONNECTING -> stringResource(R.string.conn_reconnecting)
        HorusConnectionState.CONNECTION_LOST -> stringResource(R.string.conn_lost)
        HorusConnectionState.UNSUPPORTED -> stringResource(R.string.conn_unsupported)
        HorusConnectionState.PERMISSION_REQUIRED -> stringResource(R.string.perm_title)
        HorusConnectionState.BLUETOOTH_DISABLED -> stringResource(R.string.conn_bt_disabled)
        HorusConnectionState.UNKNOWN_ERROR -> stringResource(R.string.conn_unknown_error)
    }
    val freshnessLabel = when (snap.freshness) {
        BatteryFreshnessStatus.FRESH -> stringResource(R.string.freshness_fresh)
        BatteryFreshnessStatus.STALE -> stringResource(R.string.freshness_stale)
        BatteryFreshnessStatus.UNAVAILABLE -> stringResource(R.string.unavailable_label)
    }
    val showVerifiedLidPopup = snap.lidEvent == LidEventState.OPEN_VERIFIED &&
        snap.batteryTelemetrySource == TelemetrySource.FAST_PAIR_ADVERTISEMENT &&
        (snap.leftPercent != null || snap.rightPercent != null || snap.casePercent != null)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
    ) {
        if (showVerifiedLidPopup) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(modifier = Modifier.padding(HorusDesignTokens.SpaceMd), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                    Text(
                        text = stringResource(R.string.lid_open_verified_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "${resolvedIdentity.displayName} • L: ${snap.leftPercent?.let { "$it%" } ?: "--"} • R: ${snap.rightPercent?.let { "$it%" } ?: "--"} • Case: ${snap.casePercent?.let { "$it%" } ?: notExposed}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
        ) {
            Column(
                modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
                verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(HorusDesignTokens.RadiusButton))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(resolvedImage.bundledDrawableRes),
                            contentDescription = resolvedIdentity.displayName,
                            tint = Color.Unspecified,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = resolvedIdentity.displayName,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val typeLabel = when (resolvedIdentity.formFactor) {
                            EarbudsFormFactor.IN_EAR -> stringResource(R.string.earbud_type_in_ear)
                            EarbudsFormFactor.OVER_EAR -> stringResource(R.string.earbud_type_over_ear)
                            EarbudsFormFactor.UNKNOWN -> stringResource(R.string.earbud_type_unknown)
                        }
                        Text(
                            text = stringResource(R.string.earbud_type_badge_fmt, typeLabel),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val confPct = (resolvedIdentity.confidenceScore * 100f).roundToInt()
                        val identityLine = when {
                            manualEntry != null ->
                                "${stringResource(R.string.manual_match_badge)} • ${resolvedIdentity.modelId}"
                            resolvedIdentity.isCatalogMatch && confPct >= 80 ->
                                "${stringResource(R.string.best_match_badge)} • ${resolvedIdentity.modelId} • ${stringResource(R.string.confidence_score_fmt, confPct)}"
                            resolvedIdentity.isCatalogMatch && confPct >= 60 ->
                                "${stringResource(R.string.id_possible_match)} • ${resolvedIdentity.modelId} • ${stringResource(R.string.confidence_score_fmt, confPct)}"
                            else -> stringResource(R.string.id_generic_unidentified_bt)
                        }
                        Text(
                            text = identityLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (manualEntry != null || (resolvedIdentity.isCatalogMatch && confPct >= 80)) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
                    verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
                ) {
                    FilledTonalButton(
                        onClick = onRefresh,
                        enabled = !isScanning,
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.refresh_action))
                        Spacer(Modifier.width(HorusDesignTokens.SpaceXs))
                        Text(
                            text = if (isScanning) stringResource(R.string.scanning_label) else stringResource(R.string.refresh_action),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    OutlinedButton(
                        onClick = { showModelPicker = true },
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                        modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text(
                            text = stringResource(R.string.identify_pin_device_action),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                Text("${stringResource(R.string.connection_state_label)}: $connectionLabel", style = MaterialTheme.typography.bodyMedium)
                Text("${stringResource(R.string.mac_address_label)}: ${snap.deviceAddress ?: notExposed} (${resolvedIdentity.telemetrySource.shortCode})", style = MaterialTheme.typography.bodySmall)
                val codecText = activeCodec?.activeCodecName ?: notExposed
                val codecSrc = (activeCodec?.source ?: TelemetrySource.UNKNOWN).shortCode
                Text("${stringResource(R.string.active_codec_label)}: $codecText ($codecSrc)", style = MaterialTheme.typography.bodySmall)
                Text("${stringResource(R.string.charge_cycles_label)}: $notExposed (${TelemetrySource.UNKNOWN.shortCode})", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${stringResource(R.string.last_updated_label)}: $updatedText ($freshnessLabel)", style = MaterialTheme.typography.bodySmall)
                snap.lastRefreshStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
                snap.lastError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        }

        universalState?.let { uState ->
            UniversalDeviceHeroStrip(
                state = uState,
                fallbackDrawableRes = resolvedImage.bundledDrawableRes,
                onPickCustomPhoto = onPickCustomPhoto,
                onClearCustomPhoto = onClearCustomPhoto,
            )
        }

        EarbudsFourViewGallery(
            identity = resolvedIdentity,
            bundledDrawableRes = resolvedImage.bundledDrawableRes,
        )

        val leftSrc = if (snap.leftPercent != null) snap.batteryTelemetrySource else TelemetrySource.UNKNOWN
        val rightSrc = if (snap.rightPercent != null) snap.batteryTelemetrySource else TelemetrySource.UNKNOWN
        val caseSrc = if (snap.casePercent != null) snap.batteryTelemetrySource else TelemetrySource.UNKNOWN

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd)) {
            BatterySlotCard(stringResource(R.string.left_earbud), snap.leftPercent, snap.leftCharging, leftSrc, Modifier.weight(1f))
            BatterySlotCard(stringResource(R.string.right_earbud), snap.rightPercent, snap.rightCharging, rightSrc, Modifier.weight(1f))
        }

        BatterySlotCard(
            title = stringResource(R.string.charging_case),
            percent = snap.casePercent,
            charging = snap.caseCharging,
            source = caseSrc,
            modifier = Modifier.fillMaxWidth(),
            unavailableHint = stringResource(R.string.not_exposed_by_device),
        )
    }

    if (showModelPicker) {
        EarbudsModelPickerDialog(
            catalogEntries = catalogEntries,
            onSelectModel = onSelectManualModel,
            onDismiss = { showModelPicker = false },
        )
    }
}
