package com.horus.audiocompanion

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import com.horus.audiocompanion.audio.boost.HorusSystemVolumeController
import com.horus.audiocompanion.audio.boost.HorusVolumeBoostEngine
import com.horus.audiocompanion.ui.theme.HorusAudioTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * M4: Translucent floating MaxBoost panel launched from the app icon, Quick Settings tile,
 * widget, or app shortcut. Tap outside dismisses without white flash; "Enter" opens MainActivity.
 */
@AndroidEntryPoint
class QuickPanelActivity : ComponentActivity() {

    @Inject
    lateinit var boostEngine: HorusVolumeBoostEngine

    @Inject
    lateinit var systemVolumeController: HorusSystemVolumeController

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        systemVolumeController.refresh()

        setContent {
            HorusAudioTheme {
                val boostState by boostEngine.state.collectAsStateWithLifecycle()
                val volState by systemVolumeController.state.collectAsStateWithLifecycle()

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f))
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
                        border = BorderStroke(1.dp, Color(0xFFD8A93B).copy(alpha = 0.5f)),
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
                                        text = "${boostState.requestedIntensity.percent}% (+${"%.1f".format(boostState.targetGainDb.db)} dB)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color(0xFFD8A93B),
                                        modifier = Modifier.padding(end = 8.dp),
                                    )
                                    Switch(
                                        checked = boostState.masterEnabled,
                                        onCheckedChange = { boostEngine.setMasterEnabled(it) },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Color(0xFF0B0D10),
                                            checkedTrackColor = Color(0xFFD8A93B),
                                        ),
                                    )
                                }
                            }

                            Slider(
                                value = boostState.requestedIntensity.percent.toFloat(),
                                onValueChange = { boostEngine.setIntensity(it.toInt()) },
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
                                text = "${stringResource(R.string.quick_panel_status_prefix)}: ${boostState.activeStatus.name}",
                                style = MaterialTheme.typography.bodySmall,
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
