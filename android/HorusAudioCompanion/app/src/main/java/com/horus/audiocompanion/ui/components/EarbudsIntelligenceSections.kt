package com.horus.audiocompanion.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.ActiveBluetoothCodecSnapshot
import com.horus.audiocompanion.bluetooth.AndroidReadOnlyBlePort
import com.horus.audiocompanion.bluetooth.BinaryTriageMetadata
import com.horus.audiocompanion.bluetooth.BluetoothCodecFormatter
import com.horus.audiocompanion.bluetooth.BluetoothCodecPreference
import com.horus.audiocompanion.bluetooth.EarbudsCatalogParser
import com.horus.audiocompanion.bluetooth.EarbudsIdentityResolver
import com.horus.audiocompanion.bluetooth.FirmwareAnalyzer
import com.horus.audiocompanion.bluetooth.FirmwareUpdateCheckResult
import com.horus.audiocompanion.bluetooth.PerDeviceAudioProfile
import com.horus.audiocompanion.bluetooth.TelemetrySource
import com.horus.audiocompanion.capability.DeviceCapabilityPackParser
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import kotlin.math.roundToInt

private const val MAX_OFFLINE_FW_BYTES = 8 * 1024 * 1024

@Composable
fun EarbudsCapabilitiesAndFirmwareScreen(
    snap: AuthoritativeBatterySnapshot,
    activeCodec: ActiveBluetoothCodecSnapshot,
    onRefreshCodec: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val notExposed = stringResource(R.string.not_exposed_by_device)
    val catalogEntries = remember(context) { EarbudsCatalogParser.loadFromAssets(context).entries }
    val resolved = remember(snap.deviceName, snap.fastPairModelIdHex, snap.deviceAddress, catalogEntries) {
        EarbudsIdentityResolver(catalogEntries).resolve(
            bluetoothName = snap.deviceName,
            fastPairModelIdHex = snap.fastPairModelIdHex,
            macAddress = snap.deviceAddress,
        )
    }
    val capabilities = remember(context, resolved.modelId) {
        val packs = DeviceCapabilityPackParser.loadFromAssets(context)
        DeviceCapabilityPackParser.capabilitiesForModel(packs, resolved.modelId)
    }
    val analyzer = remember(snap.deviceAddress) {
        FirmwareAnalyzer(
            blePort = snap.deviceAddress?.let { AndroidReadOnlyBlePort(context, it) }
                ?: AndroidReadOnlyBlePort.unavailable("No Bluetooth device address is selected"),
        )
    }

    var updateResult by remember { mutableStateOf<FirmwareUpdateCheckResult?>(null) }
    var binaryTriage by remember { mutableStateOf<BinaryTriageMetadata?>(null) }
    var fileTriageError by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                val raw = stream.readBytes()
                require(raw.isNotEmpty() && raw.size <= MAX_OFFLINE_FW_BYTES) { "File size out of bounds (1 B..8 MiB)" }
                raw
            } ?: error("Cannot read selected file")
            binaryTriage = analyzer.triageFirmwareImage(bytes)
            fileTriageError = null
        }.onFailure { exc ->
            fileTriageError = exc.message ?: "Unable to analyze selected binary"
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
    ) {
        item {
            Card(shape = RoundedCornerShape(HorusDesignTokens.RadiusCard), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(HorusDesignTokens.SpaceLg), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                    Text(stringResource(R.string.codec_card_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("${stringResource(R.string.active_codec_label)}: ${activeCodec.activeCodecName ?: notExposed}")
                    Text(stringResource(R.string.source_tag_fmt, activeCodec.source.shortCode), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    val details = listOfNotNull(
                        activeCodec.sampleRateHz?.let { "${it / 1000.0} kHz" },
                        activeCodec.bitsPerSample?.let { "$it-bit" },
                        activeCodec.channelMode,
                    ).joinToString(" • ")
                    if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodySmall)
                    if (activeCodec.selectableCodecs.isNotEmpty()) {
                        Text("OS Selectable: ${activeCodec.selectableCodecs.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
                    }
                    activeCodec.limitationNote?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(
                        onClick = onRefreshCodec,
                        modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text(stringResource(R.string.codec_refresh_action))
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(HorusDesignTokens.RadiusCard), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(HorusDesignTokens.SpaceLg), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                    Text(stringResource(R.string.firmware_check_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.firmware_no_write_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                updateResult = analyzer.checkForVendorUpdate(
                                    installedVersion = null,
                                    installedSource = TelemetrySource.UNKNOWN,
                                    publishedVersion = resolved.publishedFirmwareVersion,
                                    vendorSourceUrl = resolved.firmwareSourceUrl,
                                )
                            },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                        ) {
                            Text(stringResource(R.string.firmware_check_action))
                        }
                        OutlinedButton(
                            onClick = { filePicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                        ) {
                            Text(stringResource(R.string.firmware_pick_binary_action))
                        }
                    }
                    updateResult?.let { res ->
                        Text("${res.status.name}: ${res.summary}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    fileTriageError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    binaryTriage?.let { meta ->
                        Text("SHA-256: ${meta.sha256Hex.take(32)}… (${meta.sizeBytes} B)", style = MaterialTheme.typography.bodySmall)
                        Text("Magic: ${meta.headerMagicHex} • Entropy: ${"%.2f".format(meta.shannonEntropyBitsPerByte)} b/B", style = MaterialTheme.typography.bodySmall)
                        if (meta.extractedStrings.isNotEmpty()) {
                            Text("Strings: ${meta.extractedStrings.take(6).joinToString(" | ")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        item {
            ChargingCaseAndDiagnosticsCard(snap = snap, activeCodec = activeCodec)
        }

        item {
            Text(stringResource(R.string.capabilities_registry_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        items(capabilities, key = { it.capabilityId }) { cap ->
            Card(shape = RoundedCornerShape(HorusDesignTokens.RadiusTile), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(HorusDesignTokens.SpaceMd), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                    Text("${cap.capabilityId} • ${cap.accessMode.name}", fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.source_tag_fmt, cap.telemetrySource.shortCode), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Text(cap.evidenceSource, style = MaterialTheme.typography.bodySmall)
                    cap.evidenceFile?.let { file ->
                        Text("Evidence: $file", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EarbudsPerDeviceProfileScreen(
    snap: AuthoritativeBatterySnapshot,
    activeCodec: ActiveBluetoothCodecSnapshot,
    savedProfiles: Map<String, PerDeviceAudioProfile>,
    onSaveProfile: (PerDeviceAudioProfile) -> Unit,
    modifier: Modifier = Modifier,
) {
    val deviceKey = (snap.deviceAddress ?: snap.modelNumber ?: snap.deviceName).trim().uppercase()
    val existing = savedProfiles[deviceKey]
    var preampDb by remember(deviceKey, existing) { mutableFloatStateOf(existing?.preampDb ?: 0.0f) }
    var boostCapDb by remember(deviceKey, existing) { mutableFloatStateOf(existing?.boostCapDb ?: 20.0f) }
    var preferredCodec by remember(deviceKey, existing) { mutableStateOf(existing?.preferredCodec ?: BluetoothCodecPreference.SYSTEM_DEFAULT) }
    var savedBanner by remember(deviceKey) { mutableStateOf(false) }

    val codecAssessment = remember(preferredCodec, activeCodec) {
        BluetoothCodecFormatter.assessPreference(preferredCodec, activeCodec.activeCodecName, activeCodec.selectableCodecs)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
    ) {
        item {
            Card(shape = RoundedCornerShape(HorusDesignTokens.RadiusCard), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(HorusDesignTokens.SpaceLg), verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm)) {
                    Text(stringResource(R.string.device_profile_title, snap.deviceName), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.device_profile_preamp_fmt, preampDb), style = MaterialTheme.typography.bodyMedium)
                    Slider(value = preampDb, onValueChange = { preampDb = (it * 2f).roundToInt() / 2f; savedBanner = false }, valueRange = -12f..12f)
                    Text(stringResource(R.string.device_profile_boost_cap_fmt, boostCapDb), style = MaterialTheme.typography.bodyMedium)
                    Slider(value = boostCapDb, onValueChange = { boostCapDb = it.roundToInt().toFloat(); savedBanner = false }, valueRange = 6f..64f)
                    Text(stringResource(R.string.device_profile_codec_pref_title), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs)) {
                        BluetoothCodecPreference.entries.forEach { pref ->
                            FilterChip(
                                selected = preferredCodec == pref,
                                onClick = { preferredCodec = pref; savedBanner = false },
                                label = { Text(pref.displayName) },
                            )
                        }
                    }
                    Text(codecAssessment.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(
                        onClick = {
                            onSaveProfile(
                                PerDeviceAudioProfile(
                                    deviceKey = deviceKey,
                                    deviceDisplayName = snap.deviceName,
                                    eqPresetName = existing?.eqPresetName ?: "OPEN_FIT_BALANCED",
                                    eqBandsDb = existing?.eqBandsDb ?: List(10) { 0.0f },
                                    preampDb = preampDb,
                                    boostCapDb = boostCapDb,
                                    preferredCodec = preferredCodec,
                                    updatedEpochMs = System.currentTimeMillis(),
                                ),
                            )
                            savedBanner = true
                        },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Text(stringResource(R.string.device_profile_save_action))
                    }
                    if (savedBanner) {
                        Text(stringResource(R.string.device_profile_saved_banner), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}
