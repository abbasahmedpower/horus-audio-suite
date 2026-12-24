package com.horus.audiocompanion.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.UniversalCompanionUiState
import com.horus.audiocompanion.bluetooth.UniversalDeviceVerificationMode
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.earbudscore.BatteryFreshness
import com.horus.earbudscore.BatteryReading
import com.horus.earbudscore.DeviceIdentityConfidence
import com.horus.earbudscore.VisualAssetResolutionLevel
import java.io.File

/**
 * WP-03.06 Compact Universal Core Truth Strip & Local Custom Device Photo Control (<= 220 lines).
 * - Displays resolved visual asset (Level D user photo -> Level A bundled -> Level C vector).
 * - Launches Android Photo Picker (local-only, never uploaded) with Reset option.
 * - Shows honest identity confidence, READ_ONLY verification badge, and 5-state battery freshness.
 */
@Composable
fun UniversalDeviceHeroStrip(
    state: UniversalCompanionUiState,
    @DrawableRes fallbackDrawableRes: Int,
    onPickCustomPhoto: (Uri) -> Unit,
    onClearCustomPhoto: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) onPickCustomPhoto(uri)
    }

    val confidenceText = when (state.identityConfidence) {
        DeviceIdentityConfidence.EXACT_MODEL_VERIFIED -> stringResource(R.string.univ_conf_exact_verified)
        DeviceIdentityConfidence.MANUFACTURER_VERIFIED_MODEL_UNKNOWN -> stringResource(R.string.univ_conf_mfg_only)
        DeviceIdentityConfidence.PROBABLE_MODEL -> stringResource(R.string.univ_conf_probable)
        DeviceIdentityConfidence.GENERIC_AUDIO_DEVICE -> stringResource(R.string.univ_conf_generic)
        DeviceIdentityConfidence.UNKNOWN_DEVICE -> stringResource(R.string.univ_conf_unknown)
    }
    val modeText = when (state.verificationMode) {
        UniversalDeviceVerificationMode.REAL_DEVICE -> stringResource(R.string.univ_mode_real_device)
        UniversalDeviceVerificationMode.RESEARCH_ONLY_PROBABLE -> stringResource(R.string.univ_mode_research_only)
        UniversalDeviceVerificationMode.UNVERIFIED_READ_ONLY -> stringResource(R.string.univ_mode_unverified_readonly)
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceMd),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(HorusDesignTokens.RadiusButton))
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.visualAsset.resolutionLevel == VisualAssetResolutionLevel.LEVEL_D_USER_PHOTO) {
                        AsyncImage(
                            model = File(state.visualAsset.resourceKeyOrPath),
                            contentDescription = stringResource(R.string.univ_custom_photo_cd),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(64.dp),
                        )
                    } else {
                        Icon(
                            painter = painterResource(fallbackDrawableRes),
                            contentDescription = state.displayName,
                            tint = Color.Unspecified,
                            modifier = Modifier.size(40.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.univ_status_header_fmt, confidenceText, modeText),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.univ_readonly_truth_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        photoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(HorusDesignTokens.SpaceXs))
                    Text(stringResource(R.string.univ_custom_photo_action))
                }
                if (state.hasUserCustomPhoto) {
                    TextButton(
                        onClick = onClearCustomPhoto,
                        modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(HorusDesignTokens.SpaceXs))
                        Text(stringResource(R.string.univ_custom_photo_reset))
                    }
                }
            }

            val single = state.singleHeadphoneBattery
            if (single != null) {
                UniversalBatteryTruthLine(
                    label = stringResource(R.string.univ_comp_headphone),
                    reading = single,
                )
            } else {
                state.leftBattery?.let {
                    UniversalBatteryTruthLine(stringResource(R.string.left_earbud), it)
                }
                state.rightBattery?.let {
                    UniversalBatteryTruthLine(stringResource(R.string.right_earbud), it)
                }
                state.caseBattery?.let {
                    UniversalBatteryTruthLine(stringResource(R.string.charging_case), it)
                }
            }
        }
    }
}

@Composable
private fun UniversalBatteryTruthLine(
    label: String,
    reading: BatteryReading,
) {
    val freshnessLabel = when (reading.freshness) {
        BatteryFreshness.LIVE -> stringResource(R.string.univ_fresh_live)
        BatteryFreshness.RECENT -> stringResource(R.string.univ_fresh_recent)
        BatteryFreshness.STALE -> stringResource(R.string.univ_fresh_stale)
        BatteryFreshness.UNAVAILABLE -> stringResource(R.string.univ_fresh_unavailable)
        BatteryFreshness.NOT_SUPPORTED -> stringResource(R.string.univ_fresh_not_supported)
    }
    val pctText = reading.percent?.let { "$it%" } ?: stringResource(R.string.not_exposed_by_device)
    Text(
        text = stringResource(R.string.univ_battery_line_fmt, label, pctText, freshnessLabel, reading.source.name),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
