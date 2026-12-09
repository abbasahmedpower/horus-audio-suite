package com.horus.audiocompanion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.audio.TransparencyUiState
import java.util.Locale

enum class HorusNoiseControlMode {
    NORMAL,
    ANC,
    TRANSPARENCY,
}

/**
 * 3-button Noise Control card (Normal | ANC | Transparency) wired to the real
 * [com.horus.audiocompanion.audio.TransparencyMonitorEngine], strictly enforcing hardware honesty:
 * - Hardware ANC is enabled ONLY when the connected headset pack verifies native ANC support.
 * - Transparency toggles the real phone-mic [com.horus.audiocompanion.audio.TransparencyMonitorEngine]
 *   (requiring RECORD_AUDIO + connected headset) and never claims it is earbud hardware ANC.
 */
@Composable
fun HorusNoiseControlCard(
    hardwareAncSupported: Boolean = false,
    hardwareTransparencySupported: Boolean = false,
    transparencyState: TransparencyUiState = TransparencyUiState(),
    onStartTransparency: () -> Unit = {},
    onStopTransparency: () -> Unit = {},
    onRequestMicPermission: () -> Unit = {},
) {
    var ancDeniedNotice by remember { mutableStateOf<String?>(null) }
    val activeMode = when {
        transparencyState.isEnabled -> HorusNoiseControlMode.TRANSPARENCY
        else -> HorusNoiseControlMode.NORMAL
    }

    val statusText = when {
        ancDeniedNotice != null -> ancDeniedNotice!!
        transparencyState.isEnabled -> buildString {
            append(transparencyState.statusMessage)
            if (transparencyState.softwarePipelineMedianMs > 0.0) {
                append(
                    String.format(
                        Locale.US,
                        " · Cycle p50=%.1fms (Underruns=%d)",
                        transparencyState.softwarePipelineMedianMs,
                        transparencyState.underruns,
                    ),
                )
            }
        }
        transparencyState.statusMessage.startsWith("Blocked:") ||
            transparencyState.statusMessage.startsWith("Failed") -> transparencyState.statusMessage
        hardwareAncSupported -> "وضع التحكم بالضوضاء العتادي متاح لهذه السماعة."
        else -> "الوضع العادي نشط — عزل الضوضاء العتادي (ANC) غير مكشوف من هذه السماعة؛ وضع الشفافية يستخدم TransparencyMonitorEngine عبر ميكروفون الهاتف عند التفعيل."
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "التحكم بالضوضاء / Noise Control",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = activeMode == HorusNoiseControlMode.NORMAL,
                    onClick = {
                        ancDeniedNotice = null
                        onStopTransparency()
                    },
                    label = { Text("عادي / Normal") },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = activeMode == HorusNoiseControlMode.ANC,
                    onClick = {
                        onStopTransparency()
                        ancDeniedNotice = if (hardwareAncSupported) {
                            "عزل الضوضاء العتادي (Hardware ANC) مفعّل."
                        } else {
                            "غير مدعوم عتادياً من هذه السماعة — معالج الهاتف/البلوتوث لا ينشئ ANC عتادي؛ يتوفر تقليل ضوضاء للميكروفون (ENC) فقط."
                        }
                    },
                    label = { Text("ANC") },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = activeMode == HorusNoiseControlMode.TRANSPARENCY,
                    onClick = {
                        ancDeniedNotice = null
                        if (transparencyState.isEnabled) {
                            onStopTransparency()
                        } else if (!transparencyState.hasMicPermission && !hardwareTransparencySupported) {
                            onRequestMicPermission()
                        } else {
                            onStartTransparency()
                        }
                    },
                    label = { Text(if (transparencyState.isEnabled) "الشفافية (ON)" else "الشفافية") },
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
