package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.audio.dsp.AndroidHapticEventGateway
import com.horus.audiocompanion.audio.dsp.HorusBassMode
import com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig
import com.horus.audiocompanion.audio.dsp.HorusHapticIntensity
import com.horus.audiocompanion.audio.dsp.HorusHapticRuntimeStatus
import com.horus.audiocompanion.audio.dsp.HorusMasteringEngineMode
import com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile
import com.horus.audiocompanion.bluetooth.BluetoothCodecHubState
import com.horus.audiocompanion.bluetooth.BluetoothCodecStabilityMode
import com.horus.audiocompanion.bluetooth.HorusBluetoothCodec
import com.horus.audiocompanion.bluetooth.HorusBluetoothCodecHub
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import kotlin.math.roundToInt

/**
 * Pure-JVM resolver for Haptic Bass Sync UI status (Slice 1 — HORUS-UI-002).
 * Reflects actual VIBRATE permission grant and vibrator hardware availability.
 */
object HorusHapticStatusResolver {
    fun resolve(
        intensity: HorusHapticIntensity,
        permissionGranted: Boolean,
        hasVibratorHardware: Boolean,
    ): HorusHapticRuntimeStatus = when {
        intensity == HorusHapticIntensity.OFF -> HorusHapticRuntimeStatus.DISABLED
        !permissionGranted -> HorusHapticRuntimeStatus.UNAVAILABLE_PERMISSION_NOT_DECLARED
        !hasVibratorHardware -> HorusHapticRuntimeStatus.UNAVAILABLE_NO_VIBRATOR
        else -> HorusHapticRuntimeStatus.ACTIVE
    }
}

/**
 * HORUS GENESIS CLUB-PRO + BLUETOOTH CODEC HUB Card (Tab 1 BOOST).
 * Controls all 9 mastering features, Dolby Atmos coexistence telemetry,
 * and truthful Bluetooth Codec Hub + SBC Hi-Res Rescue without extra tabs.
 */
@Composable
fun HorusGenesisMasteringCard(
    config: HorusGenesisMasteringConfig,
    sessionBrainState: SessionBrainUiState,
    codecHubState: BluetoothCodecHubState,
    onUpdateConfig: (HorusGenesisMasteringConfig) -> Unit,
    onSelectPreferredCodec: (HorusBluetoothCodec) -> Unit,
    onSelectStabilityMode: (BluetoothCodecStabilityMode) -> Unit,
    onRefreshCodec: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val hapticGateway = remember(context) { AndroidHapticEventGateway(context) }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.genesis_card_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )

            // Route Profiles
            Text(
                text = stringResource(R.string.genesis_route_profiles_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                val profiles = listOf(
                    HorusMasteringRouteProfile.DEAD_EARBUD_RESCUE to R.string.genesis_profile_dead_earbud,
                    HorusMasteringRouteProfile.EARBUDS_HEADPHONES to R.string.genesis_profile_earbuds,
                    HorusMasteringRouteProfile.SUBWOOFER_PA_DJ to R.string.genesis_profile_subwoofer_pa,
                    HorusMasteringRouteProfile.PHONE_SPEAKER to R.string.genesis_profile_speaker,
                )
                profiles.forEach { (prof, labelRes) ->
                    FilterChip(
                        selected = config.routeProfile == prof,
                        onClick = { onUpdateConfig(config.copy(routeProfile = prof)) },
                        label = { Text(stringResource(labelRes), maxLines = 1, softWrap = false) },
                    )
                }
            }

            // Engine Mode Selector
            Text(
                text = stringResource(R.string.genesis_engine_mode_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                val modes = listOf(
                    HorusMasteringEngineMode.GENESIS_DP to R.string.genesis_engine_dp,
                    HorusMasteringEngineMode.DIRECT_LE to R.string.genesis_engine_direct_le,
                    HorusMasteringEngineMode.CLEAN_STUDIO to R.string.genesis_engine_clean,
                )
                modes.forEach { (mode, labelRes) ->
                    FilterChip(
                        selected = config.engineMode == mode,
                        onClick = { onUpdateConfig(config.copy(engineMode = mode)) },
                        label = { Text(stringResource(labelRes), maxLines = 1, softWrap = false) },
                    )
                }
            }

            // DJ Punch & Loudness Density Sliders
            Text(
                text = stringResource(R.string.genesis_dj_punch_fmt, (config.djPunch * 100f).roundToInt()),
                style = MaterialTheme.typography.bodySmall,
            )
            Slider(
                value = config.djPunch,
                onValueChange = { onUpdateConfig(config.copy(djPunch = it)) },
                valueRange = 0f..1f,
            )
            Text(
                text = stringResource(R.string.genesis_loudness_density_fmt, (config.loudnessDensity * 100f).roundToInt()),
                style = MaterialTheme.typography.bodySmall,
            )
            Slider(
                value = config.loudnessDensity,
                onValueChange = { onUpdateConfig(config.copy(loudnessDensity = it)) },
                valueRange = 0f..1f,
            )

            // Mastering Toggles
            GenesisToggleRow(
                label = stringResource(R.string.genesis_bass_mgmt_label),
                checked = config.bassManagementEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(bassManagementEnabled = it)) },
            )
            GenesisToggleRow(
                label = stringResource(R.string.genesis_dynamic_eq_label),
                checked = config.dynamicEqEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(dynamicEqEnabled = it)) },
            )
            GenesisToggleRow(
                label = stringResource(R.string.genesis_ai_vocal_label),
                checked = config.aiVocalPresenceEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(aiVocalPresenceEnabled = it)) },
            )
            GenesisToggleRow(
                label = stringResource(R.string.genesis_auto_max_vol_label),
                checked = config.autoMaxSystemVolume,
                onCheckedChange = { onUpdateConfig(config.copy(autoMaxSystemVolume = it)) },
            )

            // Pro Bass Mode Selector (Deep Sub / Punchy Kick / Clean Warm)
            Text(
                text = stringResource(R.string.genesis_bass_mode_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                val bassModes = listOf(
                    HorusBassMode.DEEP_SUB to R.string.genesis_bass_deep_sub,
                    HorusBassMode.PUNCHY_KICK to R.string.genesis_bass_punchy_kick,
                    HorusBassMode.CLEAN_WARM to R.string.genesis_bass_clean_warm,
                )
                bassModes.forEach { (bm, labelRes) ->
                    FilterChip(
                        selected = config.bassMode == bm,
                        onClick = { onUpdateConfig(config.copy(bassMode = bm)) },
                        label = { Text(stringResource(labelRes), maxLines = 1, softWrap = false) },
                    )
                }
            }

            // Haptic Bass Sync Selector (Truthful Manifest Permission Status)
            Text(
                text = stringResource(R.string.genesis_haptic_sync_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                val haptics = listOf(
                    HorusHapticIntensity.OFF to R.string.genesis_haptic_off,
                    HorusHapticIntensity.SOFT to R.string.genesis_haptic_soft,
                    HorusHapticIntensity.CLUB to R.string.genesis_haptic_club,
                    HorusHapticIntensity.MAX to R.string.genesis_haptic_max,
                )
                haptics.forEach { (hi, labelRes) ->
                    FilterChip(
                        selected = config.hapticIntensity == hi,
                        onClick = { onUpdateConfig(config.copy(hapticIntensity = hi)) },
                        label = { Text(stringResource(labelRes), maxLines = 1, softWrap = false) },
                    )
                }
            }
            if (config.hapticIntensity != HorusHapticIntensity.OFF) {
                val hapticStatus = HorusHapticStatusResolver.resolve(
                    intensity = config.hapticIntensity,
                    permissionGranted = hapticGateway.isPermissionDeclared,
                    hasVibratorHardware = hapticGateway.hasVibratorHardware,
                )
                val statusRes = when (hapticStatus) {
                    HorusHapticRuntimeStatus.ACTIVE -> R.string.genesis_haptic_status_active
                    HorusHapticRuntimeStatus.UNAVAILABLE_NO_VIBRATOR -> R.string.genesis_haptic_status_no_vibrator
                    HorusHapticRuntimeStatus.UNAVAILABLE_PERMISSION_NOT_DECLARED -> R.string.genesis_haptic_perm_unavailable
                    HorusHapticRuntimeStatus.DISABLED -> null
                }
                if (statusRes != null) {
                    Text(
                        text = stringResource(statusRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hapticStatus == HorusHapticRuntimeStatus.ACTIVE) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }

            HorizontalDivider()

            // Bluetooth Codec Hub Strip
            Text(
                text = stringResource(R.string.genesis_bt_codec_hub_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(
                    R.string.genesis_bt_codec_active_fmt,
                    codecHubState.activeCodec.displayLabel,
                    codecHubState.activeCodec.typicalBitrateKbps,
                    if (codecHubState.sbcHiResRescueActive) {
                        stringResource(R.string.genesis_sbc_rescue_on)
                    } else {
                        stringResource(R.string.genesis_sbc_rescue_off)
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                val codecs = listOf(
                    HorusBluetoothCodec.UNKNOWN to R.string.genesis_codec_auto,
                    HorusBluetoothCodec.LDAC to R.string.genesis_codec_ldac,
                    HorusBluetoothCodec.APTX_LOSSLESS to R.string.genesis_codec_aptx_lossless,
                    HorusBluetoothCodec.AAC to R.string.genesis_codec_aac,
                    HorusBluetoothCodec.SBC to R.string.genesis_codec_sbc,
                )
                codecs.forEach { (codec, labelRes) ->
                    FilterChip(
                        selected = codecHubState.preferredCodec == codec,
                        onClick = { onSelectPreferredCodec(codec) },
                        label = { Text(stringResource(labelRes), maxLines = 1, softWrap = false) },
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                val modes = listOf(
                    BluetoothCodecStabilityMode.MAX_QUALITY to R.string.genesis_stability_quality,
                    BluetoothCodecStabilityMode.BALANCED_STABLE to R.string.genesis_stability_balanced,
                    BluetoothCodecStabilityMode.MAX_STABILITY to R.string.genesis_stability_stable,
                )
                modes.forEach { (stab, labelRes) ->
                    FilterChip(
                        selected = codecHubState.stabilityMode == stab,
                        onClick = { onSelectStabilityMode(stab) },
                        label = { Text(stringResource(labelRes), maxLines = 1, softWrap = false) },
                    )
                }
            }
            Text(
                text = codecHubState.statusNote,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
            ) {
                OutlinedButton(
                    onClick = { HorusBluetoothCodecHub.openBluetoothCodecSettings(context) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.genesis_open_bt_settings_btn), maxLines = 1)
                }
                OutlinedButton(
                    onClick = onRefreshCodec,
                ) {
                    Text(stringResource(R.string.genesis_refresh_codec_btn), maxLines = 1)
                }
            }

            HorizontalDivider()

            // Live Mastering & Dolby Coexistence Telemetry + Meters
            val totalCumDb = sessionBrainState.genesisTotalCumulativeDb
                ?: sessionBrainState.genesisInGainReadbackDb
                ?: 0.0f
            val limPost = sessionBrainState.genesisLimPostReadbackDb ?: 0.0f
            Text(
                text = stringResource(
                    R.string.genesis_telemetry_fmt,
                    totalCumDb,
                    limPost,
                    if (sessionBrainState.genesisDolbyDetected) stringResource(R.string.genesis_dolby_yes) else stringResource(R.string.genesis_dolby_no),
                    sessionBrainState.activeEffectCount,
                    if (sessionBrainState.effectHasControl) stringResource(R.string.genesis_ctrl_yes) else stringResource(R.string.genesis_ctrl_no),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (sessionBrainState.genesisStageBreakdown.isNotBlank()) {
                Text(
                    text = sessionBrainState.genesisStageBreakdown,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            val ceilingProgress = ((totalCumDb / 80.0f).coerceIn(0f, 1f))
            Text(
                text = stringResource(R.string.genesis_meter_ceiling_fmt, codecHubState.encoderSafeTruePeakDbtp),
                style = MaterialTheme.typography.labelSmall,
            )
            LinearProgressIndicator(
                progress = { ceilingProgress },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun GenesisToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall)
        HorusSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            contentDescriptionLabel = label,
        )
    }
}
