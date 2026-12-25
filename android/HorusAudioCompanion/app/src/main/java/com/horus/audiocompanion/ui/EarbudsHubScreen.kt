package com.horus.audiocompanion.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.AcousticLocatorUiState
import com.horus.audiocompanion.audio.LocatorChannel
import com.horus.audiocompanion.audio.LocatorMode
import com.horus.audiocompanion.audio.MaskingSoundKind
import com.horus.audiocompanion.audio.NoiseCompensationUiState
import com.horus.audiocompanion.audio.TransparencyUiState
import com.horus.audiocompanion.bluetooth.ActiveBluetoothCodecSnapshot
import com.horus.audiocompanion.bluetooth.EarbudsCatalogEntry
import com.horus.audiocompanion.bluetooth.PerDeviceAudioProfile
import com.horus.audiocompanion.bluetooth.TelemetrySource
import com.horus.audiocompanion.bluetooth.UniversalCompanionUiState
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.audiocompanion.multipoint.LanPeerInfo
import com.horus.audiocompanion.multipoint.MultipointUiState
import com.horus.audiocompanion.touch.TouchGuardUiState
import com.horus.audiocompanion.ui.components.EarbudsCapabilitiesAndFirmwareScreen
import com.horus.audiocompanion.ui.components.EarbudsPerDeviceProfileScreen
import com.horus.audiocompanion.ui.components.HorusScreenStateCard
import com.horus.audiocompanion.ui.components.HorusScreenStateKind
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.viewmodel.HorusDashboardUiState
import kotlin.math.roundToLong

enum class EarbudsDetailSection {
    SIGNAL_MONITOR,
    BLE_SCAN,
    MULTIPOINT,
    FIRMWARE_AND_CAPS,
    DEVICE_PROFILE,
}

/**
 * Tab 2 — Earbuds Hub (clear hierarchy, ZERO nested second-level TabRow).
 * Phone: vertical Earbuds overview -> push-style detail screen with Back header.
 * Tablet / Foldable (`showDualPane`): persistent overview on left + selected detail on right.
 */
@Composable
fun EarbudsHubScreen(
    snap: AuthoritativeBatterySnapshot,
    dashState: HorusDashboardUiState,
    signalHistoryState: State<FloatArray>,
    mpState: MultipointUiState,
    transparencyState: TransparencyUiState,
    locatorState: AcousticLocatorUiState,
    hasBluetoothPermissions: Boolean,
    showDualPane: Boolean,
    onRequestPermissions: () -> Unit,
    onRefresh: () -> Unit,
    onStartTransparency: () -> Unit,
    onStopTransparency: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestTransparencyMicPermission: () -> Unit = onRequestMicPermission,
    onSelectLocatorMode: (LocatorMode) -> Unit,
    onSelectLocatorChannel: (LocatorChannel) -> Unit,
    onRefreshLocatorRoute: () -> Unit,
    onStartLocator: (Boolean) -> Unit,
    onStopLocator: () -> Unit,
    onEmergencyWhistleMute: () -> Unit = {},
    onToggleBgMonitoring: (Boolean) -> Unit,
    onToggleCrashReporting: (Boolean) -> Unit,
    onToggleScan: () -> Unit,
    onSelectDevice: (String) -> Unit,
    onRefreshMultipointLink: (Boolean) -> Unit,
    onToggleCallPriority: (Boolean) -> Unit,
    activeCodec: ActiveBluetoothCodecSnapshot = ActiveBluetoothCodecSnapshot(null, null, null, null, emptyList(), TelemetrySource.UNKNOWN, null, null),
    savedDeviceProfiles: Map<String, PerDeviceAudioProfile> = emptyMap(),
    onRefreshCodec: () -> Unit = {},
    onSaveDeviceProfile: (PerDeviceAudioProfile) -> Unit = {},
    onSelectManualModel: (EarbudsCatalogEntry?) -> Unit = {},
    universalState: UniversalCompanionUiState? = null,
    onPickCustomPhoto: (Uri) -> Unit = {},
    onClearCustomPhoto: () -> Unit = {},
    onTransparencyGainChange: (Float) -> Unit = {},
    onTransparencyWindFilterChange: (Boolean) -> Unit = {},
    onTransparencyMuteChange: (Boolean) -> Unit = {},
    noiseCompensationState: NoiseCompensationUiState = NoiseCompensationUiState(),
    onStartVirtualAnc: () -> Unit = {},
    onStopVirtualAnc: () -> Unit = {},
    onMaskingChange: (MaskingSoundKind, Float) -> Unit = { _, _ -> },
    onVoiceClarityChange: (Boolean) -> Unit = {},
    touchGuardTelemetry: TouchGuardUiState = TouchGuardUiState(),
    onTouchGuardEnabledChange: (Boolean) -> Unit = {},
    onTouchGuardLockMediaChange: (Boolean) -> Unit = {},
    onTouchGuardDebounceChange: (Long) -> Unit = {},
    onTouchGuardResetCounters: () -> Unit = {},
    onToggleLanDiscovery: () -> Unit = {},
    onRequestAudioHandoff: (LanPeerInfo) -> Unit = {},
    onToggleAutoHandoffOnCall: (Boolean) -> Unit = {},
) {
    var activeDetail by remember { mutableStateOf<EarbudsDetailSection?>(null) }
    BackHandler(enabled = !showDualPane && activeDetail != null) {
        activeDetail = null
    }

    if (showDualPane) {
        val rightSection = activeDetail ?: EarbudsDetailSection.BLE_SCAN
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceLg),
        ) {
            EarbudsOverviewList(
                snap = snap,
                activeCodec = activeCodec,
                isScanning = dashState.isScanning,
                transparencyState = transparencyState,
                locatorState = locatorState,
                hasBluetoothPermissions = hasBluetoothPermissions,
                onRequestPermissions = onRequestPermissions,
                onRefresh = onRefresh,
                onStartTransparency = onStartTransparency,
                onStopTransparency = onStopTransparency,
                onRequestMicPermission = onRequestMicPermission,
                onRequestTransparencyMicPermission = onRequestTransparencyMicPermission,
                onTransparencyGainChange = onTransparencyGainChange,
                onTransparencyWindFilterChange = onTransparencyWindFilterChange,
                onTransparencyMuteChange = onTransparencyMuteChange,
                noiseCompensationState = noiseCompensationState,
                onStartVirtualAnc = onStartVirtualAnc,
                onStopVirtualAnc = onStopVirtualAnc,
                onMaskingChange = onMaskingChange,
                onVoiceClarityChange = onVoiceClarityChange,
                touchGuardTelemetry = touchGuardTelemetry,
                onTouchGuardEnabledChange = onTouchGuardEnabledChange,
                onTouchGuardLockMediaChange = onTouchGuardLockMediaChange,
                onTouchGuardDebounceChange = onTouchGuardDebounceChange,
                onTouchGuardResetCounters = onTouchGuardResetCounters,
                onSelectLocatorMode = onSelectLocatorMode,
                onSelectLocatorChannel = onSelectLocatorChannel,
                onRefreshLocatorRoute = onRefreshLocatorRoute,
                onStartLocator = onStartLocator,
                onStopLocator = onStopLocator,
                onEmergencyWhistleMute = onEmergencyWhistleMute,
                onOpenDetail = { activeDetail = it },
                onSelectManualModel = onSelectManualModel,
                universalState = universalState,
                onPickCustomPhoto = onPickCustomPhoto,
                onClearCustomPhoto = onClearCustomPhoto,
                modifier = Modifier.weight(1f),
            )
            Column(modifier = Modifier.weight(1f).fillMaxSize()) {
                EarbudsDetailContent(
                    section = rightSection,
                    snap = snap,
                    dashState = dashState,
                    activeCodec = activeCodec,
                    savedDeviceProfiles = savedDeviceProfiles,
                    signalHistoryState = signalHistoryState,
                    mpState = mpState,
                    hasBluetoothPermissions = hasBluetoothPermissions,
                    onToggleBgMonitoring = onToggleBgMonitoring,
                    onToggleCrashReporting = onToggleCrashReporting,
                    onToggleScan = onToggleScan,
                    onSelectDevice = onSelectDevice,
                    onRefreshMultipointLink = onRefreshMultipointLink,
                    onToggleCallPriority = onToggleCallPriority,
                    onToggleLanDiscovery = onToggleLanDiscovery,
                    onRequestAudioHandoff = onRequestAudioHandoff,
                    onToggleAutoHandoffOnCall = onToggleAutoHandoffOnCall,
                    onRefreshCodec = onRefreshCodec,
                    onSaveDeviceProfile = onSaveDeviceProfile,
                )
            }
        }
        return
    }

    val currentDetail = activeDetail
    if (currentDetail != null) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                IconButton(
                    onClick = { activeDetail = null },
                    modifier = Modifier.defaultMinSize(
                        minWidth = HorusDesignTokens.MinTouchTarget,
                        minHeight = HorusDesignTokens.MinTouchTarget,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                    )
                }
                Text(
                    text = when (currentDetail) {
                        EarbudsDetailSection.SIGNAL_MONITOR -> stringResource(R.string.earbuds_tool_monitor)
                        EarbudsDetailSection.BLE_SCAN -> stringResource(R.string.earbuds_tool_ble_scan)
                        EarbudsDetailSection.MULTIPOINT -> stringResource(R.string.earbuds_tool_multipoint)
                        EarbudsDetailSection.FIRMWARE_AND_CAPS -> stringResource(R.string.earbuds_tool_firmware_caps)
                        EarbudsDetailSection.DEVICE_PROFILE -> stringResource(R.string.earbuds_tool_device_profile)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            EarbudsDetailContent(
                section = currentDetail,
                snap = snap,
                dashState = dashState,
                activeCodec = activeCodec,
                savedDeviceProfiles = savedDeviceProfiles,
                signalHistoryState = signalHistoryState,
                mpState = mpState,
                hasBluetoothPermissions = hasBluetoothPermissions,
                onToggleBgMonitoring = onToggleBgMonitoring,
                onToggleCrashReporting = onToggleCrashReporting,
                onToggleScan = onToggleScan,
                onSelectDevice = onSelectDevice,
                onRefreshMultipointLink = onRefreshMultipointLink,
                onToggleCallPriority = onToggleCallPriority,
                onToggleLanDiscovery = onToggleLanDiscovery,
                onRequestAudioHandoff = onRequestAudioHandoff,
                onToggleAutoHandoffOnCall = onToggleAutoHandoffOnCall,
                onRefreshCodec = onRefreshCodec,
                onSaveDeviceProfile = onSaveDeviceProfile,
            )
        }
        return
    }

    EarbudsOverviewList(
        snap = snap,
        activeCodec = activeCodec,
        isScanning = dashState.isScanning,
        transparencyState = transparencyState,
        locatorState = locatorState,
        hasBluetoothPermissions = hasBluetoothPermissions,
        onRequestPermissions = onRequestPermissions,
        onRefresh = onRefresh,
        onStartTransparency = onStartTransparency,
        onStopTransparency = onStopTransparency,
        onRequestMicPermission = onRequestMicPermission,
        onRequestTransparencyMicPermission = onRequestTransparencyMicPermission,
        onTransparencyGainChange = onTransparencyGainChange,
        onTransparencyWindFilterChange = onTransparencyWindFilterChange,
        onTransparencyMuteChange = onTransparencyMuteChange,
        noiseCompensationState = noiseCompensationState,
        onStartVirtualAnc = onStartVirtualAnc,
        onStopVirtualAnc = onStopVirtualAnc,
        onMaskingChange = onMaskingChange,
        onVoiceClarityChange = onVoiceClarityChange,
        touchGuardTelemetry = touchGuardTelemetry,
        onTouchGuardEnabledChange = onTouchGuardEnabledChange,
        onTouchGuardLockMediaChange = onTouchGuardLockMediaChange,
        onTouchGuardDebounceChange = onTouchGuardDebounceChange,
        onTouchGuardResetCounters = onTouchGuardResetCounters,
        onSelectLocatorMode = onSelectLocatorMode,
        onSelectLocatorChannel = onSelectLocatorChannel,
        onRefreshLocatorRoute = onRefreshLocatorRoute,
        onStartLocator = onStartLocator,
        onStopLocator = onStopLocator,
        onEmergencyWhistleMute = onEmergencyWhistleMute,
        onOpenDetail = { activeDetail = it },
        onSelectManualModel = onSelectManualModel,
        universalState = universalState,
        onPickCustomPhoto = onPickCustomPhoto,
        onClearCustomPhoto = onClearCustomPhoto,
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun EarbudsOverviewList(
    snap: AuthoritativeBatterySnapshot,
    activeCodec: ActiveBluetoothCodecSnapshot,
    isScanning: Boolean,
    transparencyState: TransparencyUiState,
    locatorState: AcousticLocatorUiState,
    hasBluetoothPermissions: Boolean,
    onRequestPermissions: () -> Unit,
    onRefresh: () -> Unit,
    onStartTransparency: () -> Unit,
    onStopTransparency: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestTransparencyMicPermission: () -> Unit = onRequestMicPermission,
    onSelectLocatorMode: (LocatorMode) -> Unit,
    onSelectLocatorChannel: (LocatorChannel) -> Unit,
    onRefreshLocatorRoute: () -> Unit,
    onStartLocator: (Boolean) -> Unit,
    onStopLocator: () -> Unit,
    onEmergencyWhistleMute: () -> Unit = {},
    onOpenDetail: (EarbudsDetailSection) -> Unit,
    onSelectManualModel: (EarbudsCatalogEntry?) -> Unit = {},
    universalState: UniversalCompanionUiState? = null,
    onPickCustomPhoto: (Uri) -> Unit = {},
    onClearCustomPhoto: () -> Unit = {},
    modifier: Modifier = Modifier,
    onTransparencyGainChange: (Float) -> Unit = {},
    onTransparencyWindFilterChange: (Boolean) -> Unit = {},
    onTransparencyMuteChange: (Boolean) -> Unit = {},
    noiseCompensationState: NoiseCompensationUiState = NoiseCompensationUiState(),
    onStartVirtualAnc: () -> Unit = {},
    onStopVirtualAnc: () -> Unit = {},
    onMaskingChange: (MaskingSoundKind, Float) -> Unit = { _, _ -> },
    onVoiceClarityChange: (Boolean) -> Unit = {},
    touchGuardTelemetry: TouchGuardUiState = TouchGuardUiState(),
    onTouchGuardEnabledChange: (Boolean) -> Unit = {},
    onTouchGuardLockMediaChange: (Boolean) -> Unit = {},
    onTouchGuardDebounceChange: (Long) -> Unit = {},
    onTouchGuardResetCounters: () -> Unit = {},
    onToggleLanDiscovery: () -> Unit = {},
    onRequestAudioHandoff: (LanPeerInfo) -> Unit = {},
    onToggleAutoHandoffOnCall: (Boolean) -> Unit = {},
) {
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
    ) {
        if (!hasBluetoothPermissions) {
            item {
                HorusScreenStateCard(
                    kind = HorusScreenStateKind.PERMISSION_NEEDED,
                    title = stringResource(R.string.perm_title),
                    description = stringResource(R.string.perm_desc),
                    actionLabel = stringResource(R.string.perm_grant),
                    onAction = onRequestPermissions,
                )
            }
        }
        item {
            EarbudsBatteryHeroSection(
                snap = snap,
                isScanning = isScanning,
                onRefresh = onRefresh,
                activeCodec = activeCodec,
                onSelectManualModel = onSelectManualModel,
                universalState = universalState,
                onPickCustomPhoto = onPickCustomPhoto,
                onClearCustomPhoto = onClearCustomPhoto,
            )
        }
        item {
            HorusNoiseControlCard(
                hardwareAncSupported = false,
                hardwareTransparencySupported = false,
                isLowLatencyWiredRoute = activeCodec.activeAudioRouteName?.contains("USB", ignoreCase = true) == true ||
                    activeCodec.activeAudioRouteName?.contains("Wired", ignoreCase = true) == true,
                transparencyState = transparencyState,
                noiseCompensationState = noiseCompensationState,
                onStartTransparency = onStartTransparency,
                onStopTransparency = onStopTransparency,
                onStartVirtualAnc = onStartVirtualAnc,
                onStopVirtualAnc = onStopVirtualAnc,
                onMaskingChange = onMaskingChange,
                onVoiceClarityChange = onVoiceClarityChange,
                onRequestMicPermission = onRequestMicPermission,
                onRequestTransparencyMicPermission = onRequestTransparencyMicPermission,
                onTransparencyGainChange = onTransparencyGainChange,
                onTransparencyWindFilterChange = onTransparencyWindFilterChange,
                onTransparencyMuteChange = onTransparencyMuteChange,
            )
        }
        item {
            TouchGuardCard(
                telemetry = touchGuardTelemetry,
                onEnabledChange = onTouchGuardEnabledChange,
                onLockMediaChange = onTouchGuardLockMediaChange,
                onDebounceChange = onTouchGuardDebounceChange,
                onResetCounters = onTouchGuardResetCounters,
            )
        }
        item {
            FindMyBudsCard(
                locatorState = locatorState,
                onSelectMode = onSelectLocatorMode,
                onSelectChannel = onSelectLocatorChannel,
                onRefreshRoute = onRefreshLocatorRoute,
                onStart = onStartLocator,
                onStop = onStopLocator,
                onEmergencyWhistleMute = onEmergencyWhistleMute,
            )
        }
        item {
            Text(
                text = stringResource(R.string.earbuds_details_section),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        item {
            EarbudsToolRow(
                icon = Icons.AutoMirrored.Rounded.BluetoothSearching,
                title = stringResource(R.string.earbuds_tool_ble_scan),
                subtitle = stringResource(R.string.earbuds_tool_ble_scan_desc),
                onClick = { onOpenDetail(EarbudsDetailSection.BLE_SCAN) },
            )
        }
        item {
            EarbudsToolRow(
                icon = Icons.Rounded.Sensors,
                title = stringResource(R.string.earbuds_tool_monitor),
                subtitle = stringResource(R.string.earbuds_tool_monitor_desc),
                onClick = { onOpenDetail(EarbudsDetailSection.SIGNAL_MONITOR) },
            )
        }
        item {
            EarbudsToolRow(
                icon = Icons.Rounded.DevicesOther,
                title = stringResource(R.string.earbuds_tool_multipoint),
                subtitle = stringResource(R.string.earbuds_tool_multipoint_desc),
                onClick = { onOpenDetail(EarbudsDetailSection.MULTIPOINT) },
            )
        }
        item {
            EarbudsToolRow(
                icon = Icons.Rounded.Memory,
                title = stringResource(R.string.earbuds_tool_firmware_caps),
                subtitle = stringResource(R.string.earbuds_tool_firmware_caps_desc),
                onClick = { onOpenDetail(EarbudsDetailSection.FIRMWARE_AND_CAPS) },
            )
        }
        item {
            EarbudsToolRow(
                icon = Icons.Rounded.Tune,
                title = stringResource(R.string.earbuds_tool_device_profile),
                subtitle = stringResource(R.string.earbuds_tool_device_profile_desc),
                onClick = { onOpenDetail(EarbudsDetailSection.DEVICE_PROFILE) },
            )
        }
    }
}

@Composable
private fun TouchGuardCard(
    telemetry: TouchGuardUiState,
    onEnabledChange: (Boolean) -> Unit,
    onLockMediaChange: (Boolean) -> Unit,
    onDebounceChange: (Long) -> Unit,
    onResetCounters: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.touch_guard_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.touch_guard_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.touch_guard_enable_label),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                HorusSwitch(
                    checked = telemetry.guardEnabled,
                    onCheckedChange = onEnabledChange,
                    contentDescriptionLabel = stringResource(R.string.touch_guard_enable_label),
                )
            }
            if (telemetry.guardEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.touch_guard_lock_media_label),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    HorusSwitch(
                        checked = telemetry.lockMediaButtons,
                        onCheckedChange = onLockMediaChange,
                        contentDescriptionLabel = stringResource(R.string.touch_guard_lock_media_label),
                    )
                }
                Text(
                    text = stringResource(R.string.touch_guard_debounce_fmt, telemetry.debounceWindowMs),
                    style = MaterialTheme.typography.bodySmall,
                )
                Slider(
                    value = telemetry.debounceWindowMs.toFloat().coerceIn(300f, 2000f),
                    onValueChange = { onDebounceChange(it.roundToLong()) },
                    valueRange = 300f..2000f,
                )
                Text(
                    text = stringResource(
                        R.string.touch_guard_stats_fmt,
                        telemetry.blockedCount,
                        telemetry.debouncedCount,
                        telemetry.allowedCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (telemetry.lastKeyLabel != "None") {
                    Text(
                        text = stringResource(R.string.touch_guard_last_key_fmt, telemetry.lastKeyLabel),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                OutlinedButton(onClick = onResetCounters) {
                    Text(stringResource(R.string.touch_guard_reset_btn))
                }
            }
        }
    }
}

@Composable
private fun EarbudsToolRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget)
                .clickable(onClick = onClick)
                .padding(HorusDesignTokens.SpaceLg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
        }
    }
}

@Composable
private fun EarbudsDetailContent(
    section: EarbudsDetailSection,
    snap: AuthoritativeBatterySnapshot,
    dashState: HorusDashboardUiState,
    activeCodec: ActiveBluetoothCodecSnapshot,
    savedDeviceProfiles: Map<String, PerDeviceAudioProfile>,
    signalHistoryState: State<FloatArray>,
    mpState: MultipointUiState,
    hasBluetoothPermissions: Boolean,
    onToggleBgMonitoring: (Boolean) -> Unit,
    onToggleCrashReporting: (Boolean) -> Unit,
    onToggleScan: () -> Unit,
    onSelectDevice: (String) -> Unit,
    onRefreshMultipointLink: (Boolean) -> Unit,
    onToggleCallPriority: (Boolean) -> Unit,
    onToggleLanDiscovery: () -> Unit = {},
    onRequestAudioHandoff: (LanPeerInfo) -> Unit = {},
    onToggleAutoHandoffOnCall: (Boolean) -> Unit = {},
    onRefreshCodec: () -> Unit,
    onSaveDeviceProfile: (PerDeviceAudioProfile) -> Unit,
) {
    when (section) {
        EarbudsDetailSection.SIGNAL_MONITOR -> DashboardScreen(
            state = dashState,
            signalHistoryState = signalHistoryState,
            onToggleBgMonitoring = onToggleBgMonitoring,
            onToggleCrashReporting = onToggleCrashReporting,
        )
        EarbudsDetailSection.BLE_SCAN -> BleScanScreen(
            devices = dashState.allDevices,
            selectedAddress = dashState.selectedAddress,
            isScanning = dashState.isScanning,
            hasBluetoothPermissions = hasBluetoothPermissions,
            onToggleScan = onToggleScan,
            onSelectDevice = onSelectDevice,
        )
        EarbudsDetailSection.MULTIPOINT -> MultipointScreen(
            state = mpState,
            hasConnectPermission = hasBluetoothPermissions,
            onRefreshLink = onRefreshMultipointLink,
            onToggleCallPriority = onToggleCallPriority,
            onToggleLanDiscovery = onToggleLanDiscovery,
            onRequestAudioHandoff = onRequestAudioHandoff,
            onToggleAutoHandoffOnCall = onToggleAutoHandoffOnCall,
        )
        EarbudsDetailSection.FIRMWARE_AND_CAPS -> EarbudsCapabilitiesAndFirmwareScreen(
            snap = snap,
            activeCodec = activeCodec,
            onRefreshCodec = onRefreshCodec,
        )
        EarbudsDetailSection.DEVICE_PROFILE -> EarbudsPerDeviceProfileScreen(
            snap = snap,
            activeCodec = activeCodec,
            savedProfiles = savedDeviceProfiles,
            onSaveProfile = onSaveDeviceProfile,
        )
    }
}
