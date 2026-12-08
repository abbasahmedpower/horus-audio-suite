package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import java.util.Locale

private val GaugeGold = Color(0xFFE0B94A)
private val GaugeCyan = Color(0xFF5CD6E6)
private val GaugeWarn = Color(0xFFF2B04C)
private val GaugeTrack = Color(0xFF2A2F40)

/**
 * Tactile circular/arc Gain & Headroom Gauge displaying:
 * - Requested Gain (dB)
 * - Applied Gain (dB)
 * - Live -1.0 dBTP Limiter Gain Reduction (dB)
 */
@Composable
fun HorusGainHeadroomGauge(
    requestedGainDb: Float,
    appliedGainDb: Float,
    limiterReductionDb: Float,
    maxGainDb: Float = 64.0f,
    limiterCeilingDbtp: Float = -1.0f,
    audioSessionId: Int = 0,
    modifier: Modifier = Modifier,
) {
    val reqNorm = (requestedGainDb / maxGainDb).coerceIn(0f, 1f)
    val appNorm = (appliedGainDb.coerceAtLeast(0f) / maxGainDb).coerceIn(0f, 1f)
    val grActive = limiterReductionDb > 0.05f

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        shape = RoundedCornerShape(20.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier.size(92.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokePx = 9.dp.toPx()
                    val inset = strokePx / 2f + 2.dp.toPx()
                    val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                    val topLeft = Offset(inset, inset)

                    // Background arc (240 deg sweep from 150 deg)
                    drawArc(
                        color = GaugeTrack,
                        startAngle = 150f,
                        sweepAngle = 240f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                    // Requested gain outer arc
                    if (reqNorm > 0f) {
                        drawArc(
                            color = if (grActive) GaugeWarn else GaugeGold,
                            startAngle = 150f,
                            sweepAngle = 240f * reqNorm,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round),
                        )
                    }
                    // Applied gain inner highlight arc
                    val innerInset = inset + strokePx + 3.dp.toPx()
                    val innerSize = Size(
                        (size.width - innerInset * 2f).coerceAtLeast(8f),
                        (size.height - innerInset * 2f).coerceAtLeast(8f),
                    )
                    if (appNorm > 0f) {
                        drawArc(
                            color = GaugeCyan,
                            startAngle = 150f,
                            sweepAngle = 240f * appNorm,
                            useCenter = false,
                            topLeft = Offset(innerInset, innerInset),
                            size = innerSize,
                            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        painter = painterResource(R.drawable.ic_boost_gauge),
                        contentDescription = null,
                        tint = if (grActive) GaugeWarn else GaugeGold,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = String.format(Locale.US, "+%.1f", requestedGainDb.coerceAtLeast(0f)),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "dB",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Gain & Headroom Gauge",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = String.format(Locale.US, "Requested: +%.1f dB", requestedGainDb.coerceAtLeast(0f)),
                    style = MaterialTheme.typography.bodySmall,
                    color = GaugeGold,
                )
                Text(
                    text = String.format(Locale.US, "Applied: %+.1f dB", appliedGainDb),
                    style = MaterialTheme.typography.bodySmall,
                    color = GaugeCyan,
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "Limiter (%.1f dBTP): -%.2f dB GR",
                        limiterCeilingDbtp,
                        limiterReductionDb.coerceAtLeast(0f),
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (grActive) GaugeWarn else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (audioSessionId > 0) {
                    Text(
                        text = "Bound AudioSession #$audioSessionId",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
