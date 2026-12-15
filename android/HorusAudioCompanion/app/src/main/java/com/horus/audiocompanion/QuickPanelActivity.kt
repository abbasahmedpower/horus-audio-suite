package com.horus.audiocompanion

import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.horus.audiocompanion.audio.HorusSessionBrain
import com.horus.audiocompanion.service.HorusBoosterForegroundService
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horus.audiocompanion.audio.AudioSessionCoordinator
import com.horus.audiocompanion.audio.HorusAudioStreamType
import com.horus.audiocompanion.audio.MaxBoostController
import com.horus.audiocompanion.audio.MaxBoostDspState
import com.horus.audiocompanion.audio.MaxBoostMath
import com.horus.audiocompanion.audio.boost.HorusBoostStatusMapper
import com.horus.audiocompanion.audio.boost.HorusSystemVolumeController
import com.horus.audiocompanion.audio.boost.HorusVolumeBoostEngine
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.ui.theme.HorusAudioTheme
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 8.1.1 Hotfix:
 * - Translucent floating MaxBoost card over dimmed launcher (no opaque black wall).
 * - Syncs both MaxBoostController (persisted HORUS PCM boost) and HorusVolumeBoostEngine.
 * - Uses HorusBoostStatusMapper so bare "UNSUPPORTED" never appears when idle.
 */
@AndroidEntryPoint
class QuickPanelActivity : ComponentActivity() {

    @Inject
    lateinit var maxBoostController: MaxBoostController

    @Inject
    lateinit var boostEngine: HorusVolumeBoostEngine

    @Inject
    lateinit var systemVolumeController: HorusSystemVolumeController

    @Inject
    lateinit var sessionCoordinator: AudioSessionCoordinator

    @Inject
    lateinit var sessionBrain: HorusSessionBrain

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        setTheme(R.style.Theme_Horus_QuickPanel)
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        maxBoostController.refreshSystemState()
        systemVolumeController.refresh()
        sessionBrain.ensureReceiversRegistered()

        setContent {
            HorusAudioTheme {
                val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                val maxBoostState by maxBoostController.state.collectAsStateWithLifecycle()
                val boostState by boostEngine.state.collectAsStateWithLifecycle()
                val sessionBrainState by sessionBrain.state.collectAsStateWithLifecycle()
                val volState by systemVolumeController.state.collectAsStateWithLifecycle()
                val sessionSnap by sessionCoordinator.snapshot.collectAsStateWithLifecycle()

                val horusPcmActive = sessionSnap.activeStream == HorusAudioStreamType.HORUS_MUSIC ||
                    sessionSnap.activeStream == HorusAudioStreamType.HORUS_VIDEO ||
                    maxBoostState.dspState == MaxBoostDspState.HORUS_DSP_ACTIVE

                val displayStatus = HorusBoostStatusMapper.map(
                    boostEnabled = maxBoostState.volumeBoostEnabled,
                    requestedGainDb = maxBoostState.requestedGainDb,
                    horusPcmActive = horusPcmActive,
                    effectStatus = boostState.activeStatus,
                    hasActiveThirdPartySession = boostState.activeSessions.isNotEmpty(),
                    globalProbeActive = boostState.globalMixEnabled || sessionBrainState.tier3GlobalMixEnabled,
                    probeFailureReason = sessionBrainState.calibrationFailureReason,
                    isCalibrating = sessionBrainState.isCalibrating,
                    measuredGlobalDeltaDb = sessionBrainState.currentRouteProbe?.globalSessionZeroLoudness?.measuredDeltaDb,
                )

                if (sessionBrainState.calibrationConsentState == "UNSET") {
                    AlertDialog(
                        onDismissRequest = { sessionBrain.declineCalibrationConsent() },
                        title = { Text(stringResource(R.string.calibration_consent_title)) },
                        text = { Text(stringResource(R.string.calibration_consent_body)) },
                        confirmButton = {
                            Button(onClick = { sessionBrain.acceptCalibrationConsent() }) {
                                Text(stringResource(R.string.calibration_consent_accept))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { sessionBrain.declineCalibrationConsent() }) {
                                Text(stringResource(R.string.calibration_consent_decline))
                            }
                        },
                    )
                }

                val boostBadgeLabel = HorusBoostStatusMapper.formatPrimaryBoostLabel(
                    boostEnabled = maxBoostState.volumeBoostEnabled,
                    requestedDb = maxBoostState.requestedGainDb,
                    effectiveDb = displayStatus.effectiveDb,
                    measuredDeltaDb = sessionBrainState.currentRouteProbe?.globalSessionZeroLoudness?.measuredDeltaDb,
                    isRtl = isRtl,
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { finish() },
                    contentAlignment = Alignment.Center,
                ) {
                    Card(
                        modifier = Modifier
                            .padding(horizontal = 20.dp)
                            .widthIn(max = 420.dp)
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { /* consume click inside card */ },
                        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                    ) {
                        Column(modifier = Modifier.padding(HorusDesignTokens.SpaceXl)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onClick = { launchMain(targetTab = "settings") }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Settings,
                                        contentDescription = stringResource(R.string.nav_settings),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.quick_panel_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                IconButton(onClick = { finish() }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.action_close),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(HorusDesignTokens.SpaceMd))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.quick_panel_volume_boost),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = boostBadgeLabel,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(end = HorusDesignTokens.SpaceSm),
                                    )
                                    HorusSwitch(
                                        checked = maxBoostState.volumeBoostEnabled,
                                        onCheckedChange = { enabled ->
                                            maxBoostController.setVolumeBoostEnabled(enabled)
                                            val updated = maxBoostController.state.value
                                            sessionBrain.syncBoostParameters(
                                                enabled = updated.volumeBoostEnabled,
                                                percent = updated.volumeBoostPercent,
                                                tier = updated.policyTier,
                                            )
                                            val svc = Intent(this@QuickPanelActivity, HorusBoosterForegroundService::class.java).apply {
                                                action = if (enabled) {
                                                    HorusBoosterForegroundService.ACTION_START_BOOSTER
                                                } else {
                                                    HorusBoosterForegroundService.ACTION_STOP_SERVICE
                                                }
                                            }
                                            if (enabled) {
                                                runCatching {
                                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
                                                }
                                            } else {
                                                runCatching { stopService(svc) }
                                            }
                                        },
                                        contentDescriptionLabel = stringResource(R.string.quick_panel_volume_boost),
                                    )
                                }
                            }

                            Slider(
                                value = maxBoostState.volumeBoostPercent.coerceIn(0, 100).toFloat(),
                                onValueChange = { value ->
                                    val pct = value.toInt().coerceIn(0, 100)
                                    maxBoostController.setVolumeBoostPercent(pct)
                                    val cur = maxBoostController.state.value
                                    sessionBrain.syncBoostParameters(cur.volumeBoostEnabled, pct, cur.policyTier)
                                },
                                valueRange = 0f..100f,
                                colors = SliderDefaults.colors(
                                    thumbColor = MaterialTheme.colorScheme.primary,
                                    activeTrackColor = MaterialTheme.colorScheme.primary,
                                ),
                            )

                            Spacer(modifier = Modifier.height(HorusDesignTokens.SpaceSm))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.quick_panel_system_sound),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "${volState.percent}%",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.secondary,
                                )
                            }

                            Slider(
                                value = volState.percent.toFloat(),
                                onValueChange = { systemVolumeController.setPercent(it.toInt()) },
                                valueRange = 0f..100f,
                                colors = SliderDefaults.colors(
                                    thumbColor = MaterialTheme.colorScheme.secondary,
                                    activeTrackColor = MaterialTheme.colorScheme.secondary,
                                ),
                            )

                            Spacer(modifier = Modifier.height(HorusDesignTokens.SpaceSm))

                            Text(
                                text = displayStatus.headlineFor(isRtl),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = displayStatus.detailFor(isRtl),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            Spacer(modifier = Modifier.height(HorusDesignTokens.SpaceLg))

                            Button(
                                onClick = { launchMain(targetTab = null) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(HorusDesignTokens.MinTouchTarget),
                                shape = RoundedCornerShape(HorusDesignTokens.RadiusPill),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                            ) {
                                Text(
                                    text = stringResource(R.string.quick_panel_enter),
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun launchMain(targetTab: String?) {
        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra(EXTRA_SKIP_QUICK_BOOST, true)
            if (targetTab != null) putExtra(EXTRA_TARGET_TAB, targetTab)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(intent)
        finish()
    }

    companion object {
        const val ACTION_QUICK_PANEL = "com.horus.audiocompanion.ACTION_QUICK_PANEL"
        const val EXTRA_SKIP_QUICK_BOOST = "horus_skip_quick_boost"
        const val EXTRA_TARGET_TAB = "horus_target_tab"
    }
}
