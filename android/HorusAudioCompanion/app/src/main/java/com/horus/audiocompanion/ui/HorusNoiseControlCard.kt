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

enum class HorusNoiseControlMode {
    NORMAL,
    ANC,
    TRANSPARENCY,
}

/**
 * Simple 3-button Noise Control card (Normal | ANC | Transparency) for end-user clarity,
 * strictly enforcing hardware honesty:
 * - Hardware ANC is enabled ONLY when the connected headset pack verifies native ANC support.
 * - Unsupported headsets explain plainly that phone-mic processing is ENC (call mic noise reduction), not hardware ANC.
 */
@Composable
fun HorusNoiseControlCard(
    hardwareAncSupported: Boolean = false,
    hardwareTransparencySupported: Boolean = false,
) {
    var selectedMode by remember { mutableStateOf(HorusNoiseControlMode.NORMAL) }
    var infoMessage by remember {
        mutableStateOf(
            if (hardwareAncSupported) {
                "وضع التحكم بالضوضاء العتادي متاح لهذه السماعة."
            } else {
                "الوضع العادي نشط — عزل الضوضاء العتادي (ANC) غير مكشوف من هذه السماعة؛ يتوفر تقليل ضوضاء للميكروفون أثناء المكالمات (ENC) فقط."
            },
        )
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
                    selected = selectedMode == HorusNoiseControlMode.NORMAL,
                    onClick = {
                        selectedMode = HorusNoiseControlMode.NORMAL
                        infoMessage = "الوضع العادي (Normal) — مسار الصوت القياسي بدون معالجة ميكروفون."
                    },
                    label = { Text("عادي / Normal") },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = selectedMode == HorusNoiseControlMode.ANC,
                    onClick = {
                        if (hardwareAncSupported) {
                            selectedMode = HorusNoiseControlMode.ANC
                            infoMessage = "عزل الضوضاء العتادي (Hardware ANC) مفعّل."
                        } else {
                            infoMessage = "غير مدعوم عتادياً من هذه السماعة — معالج الهاتف/البلوتوث لا ينشئ ANC عتادي؛ يتوفر تقليل ضوضاء للميكروفون (ENC) فقط."
                        }
                    },
                    label = { Text("ANC") },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = selectedMode == HorusNoiseControlMode.TRANSPARENCY,
                    onClick = {
                        selectedMode = HorusNoiseControlMode.TRANSPARENCY
                        infoMessage = if (hardwareTransparencySupported) {
                            "وضع الشفافية العتادي مفعّل."
                        } else {
                            "الشفافية العتادية غير مكشوفة — وضع المراقبة عبر ميكروفون الهاتف تجريبي فقط (ليس بديلاً عن شفافية السماعة)."
                        }
                    },
                    label = { Text("الشفافية") },
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = infoMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
