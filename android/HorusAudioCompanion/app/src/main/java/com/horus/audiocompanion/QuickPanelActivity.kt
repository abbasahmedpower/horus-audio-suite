package com.horus.audiocompanion

import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import com.horus.audiocompanion.ui.theme.HorusAudioTheme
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

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        setTheme(R.style.Theme_Horus_QuickPanel)
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        maxBoostController.refreshSystemState()
        systemVolumeController.refresh()

        setContent {
            HorusAudioTheme {
                val maxBoostState by maxBoostController.state.collectAsStateWithLifecycle()
                val boostState by boostEngine.state.collectAsStateWithLifecycle()
                val volState by systemVolumeController.state.collectAsStateWithLifecycle()
                val sessionSnap by sessionCoordinator.snapshot.collectAsStateWithLifecycle()

                val horusPcmActive = sessionSnap.activeStream == HorusAudioStreamType.HORUS_MUSIC ||
                    sessionSnap.activeStream == HorusAudioStreamType.HORUS_VIDEO ||
                    maxBoostState.dspState == MaxBoostDspState.HORUS_DSP_ACTIVE

                val displayStatus = HorusBoostStatusMapper.map(
                    boostEnabled = maxBoostState.volumeBoostEnabled,
                    requestedGainDb = MaxBoostMath.sliderPercentToGainDb(maxBoostState.volumeBoostPercent),
                    horusPcmActive = horusPcmActive,
                    effectStatus = boostState.activeStatus,
                    hasActiveThirdPartySession = boostState.activeSessions.isNotEmpty(),
                )

                val sliderPercent = maxBoostState.volumeBoostPercent.coerceIn(0, 100)
                val effectiveLabel = if (maxBoostState.volumeBoostEnabled) {
                    "+${"%.1f".format(displayStatus.effectiveDb)} dB"
                } else {
                    "+0.0 dB"
                }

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
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0xFF101B2D),
                            contentColor = Color(0xFFECE7DA),
                        ),
                        border = BorderStroke(1.dp, Color(0xFFD8A93B).copy(alpha = 0.55f)),
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onClick = { launchMain(targetTab = "settings") }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Settings,
                                        contentDescription = stringResource(R.string.nav_settings),
                                        tint = Color(0xFFD8A93B),
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.quick_panel_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFD8A93B),
                                )
                                IconButton(onClick = { finish() }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.action_close),
                                        tint = Color(0xFFA9A59A),
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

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
                                        text = "$sliderPercent% ($effectiveLabel)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color(0xFFD8A93B),
                                        modifier = Modifier.padding(end = 8.dp),
                                    )
                                    Switch(
                                        checked = maxBoostState.volumeBoostEnabled,
                                        onCheckedChange = { enabled ->
                                            maxBoostController.setVolumeBoostEnabled(enabled)
                                            boostEngine.setMasterEnabled(enabled)
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Color(0xFF0B0D10),
                                            checkedTrackColor = Color(0xFFD8A93B),
                                        ),
                                    )
                                }
                            }

                            Slider(
                                value = sliderPercent.toFloat(),
                                onValueChange = { value ->
                                    val pct = value.toInt().coerceIn(0, 100)
                                    maxBoostController.setVolumeBoostPercent(pct)
                                    boostEngine.setIntensity(pct)
                                },
                                valueRange = 0f..100f,
                                colors = SliderDefaults.colors(
                                    thumbColor = Color(0xFFD8A93B),
                                    activeTrackColor = Color(0xFFD8A93B),
                                ),
                            )

                            Spacer(modifier = Modifier.height(8.dp))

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
                                    color = Color(0xFF2FB5A8),
                                )
                            }

                            Slider(
                                value = volState.percent.toFloat(),
                                onValueChange = { systemVolumeController.setPercent(it.toInt()) },
                                valueRange = 0f..100f,
                                colors = SliderDefaults.colors(
                                    thumbColor = Color(0xFF2FB5A8),
                                    activeTrackColor = Color(0xFF2FB5A8),
                                ),
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            Text(
                                text = displayStatus.headlineAr,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFECE7DA),
                            )
                            Text(
                                text = "${displayStatus.headlineEn} — ${displayStatus.secondaryDetail}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFA9A59A),
                            )

                            Spacer(modifier = Modifier.height(16.dp))

                            Button(
                                onClick = { launchMain(targetTab = null) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFFD8A93B),
                                    contentColor = Color(0xFF0B0D10),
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
        const val EXTRA_SKIP_QUICK_BOOST = "horus_skip_quick_boost"
        const val EXTRA_TARGET_TAB = "horus_target_tab"
    }
}
