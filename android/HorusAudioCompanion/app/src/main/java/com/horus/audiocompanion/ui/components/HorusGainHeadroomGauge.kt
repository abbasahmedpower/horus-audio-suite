package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import java.util.Locale

/**
 * Tactile circular/arc Gain & Headroom Gauge driven strictly by [MaterialTheme.colorScheme]
 * and [HorusDesignTokens] (zero ad-hoc hex colors or hardcoded UI labels).
 */
@Composable
fun HorusGainHeadroomGauge(
    requestedGainDb: Float,
    appliedGainDb: Float,
    limiterReductionDb: Float,
    maxGainDb: Float = 64.0f,
    limiterCeilingDbtp: Float = -1.0f,
    audioSessionId: Int = 0,
    measuredDeltaDb: Float? = null,
    modifier: Modifier = Modifier,
) {
    val reqNorm = (requestedGainDb / maxGainDb).coerceIn(0f, 1f)
    val appNorm = (appliedGainDb.coerceAtLeast(0f) / maxGainDb).coerceIn(0f, 1f)
    val grActive = limiterReductionDb > 0.05f

    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val warningColor = MaterialTheme.colorScheme.error
    val trackColor = MaterialTheme.colorScheme.outlineVariant
    val activeAccent = if (grActive) warningColor else primaryColor

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(HorusDesignTokens.SpaceLg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceLg),
        ) {
            Box(
                modifier = Modifier.size(96.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokePx = 9.dp.toPx()
                    val inset = strokePx / 2f + 2.dp.toPx()
                    val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                    val topLeft = Offset(inset, inset)

                    drawArc(
                        color = trackColor,
                        startAngle = 150f,
                        sweepAngle = 240f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                    if (reqNorm > 0f) {
                        drawArc(
                            color = activeAccent,
                            startAngle = 150f,
                            sweepAngle = 240f * reqNorm,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round),
                        )
                    }
                    val innerInset = inset + strokePx + 3.dp.toPx()
                    val innerSize = Size(
                        (size.width - innerInset * 2f).coerceAtLeast(8f),
                        (size.height - innerInset * 2f).coerceAtLeast(8f),
                    )
                    if (appNorm > 0f) {
                        drawArc(
                            color = secondaryColor,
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
                        tint = activeAccent,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = if (requestedGainDb <= 0.05f) {
                            stringResource(R.string.gauge_no_boost_short)
                        } else {
                            String.format(Locale.US, "+%.1f", requestedGainDb.coerceAtLeast(0f))
                        },
                        style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(R.string.gauge_unit_db),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                Text(
                    text = stringResource(R.string.gauge_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.gauge_requested_fmt, requestedGainDb.coerceAtLeast(0f)),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = primaryColor,
                )
                Text(
                    text = stringResource(R.string.gauge_applied_fmt, appliedGainDb),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = secondaryColor,
                )
                if (measuredDeltaDb != null && measuredDeltaDb.isFinite() && measuredDeltaDb > 0.05f) {
                    Text(
                        text = stringResource(R.string.gauge_measured_fmt, measuredDeltaDb),
                        style = MaterialTheme.typography.bodySmall,
                        color = primaryColor,
                    )
                }
                Text(
                    text = stringResource(R.string.gauge_compression_tooltip),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(
                        R.string.gauge_limiter_fmt,
                        limiterCeilingDbtp,
                        limiterReductionDb.coerceAtLeast(0f),
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (grActive) warningColor else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (audioSessionId > 0) {
                    Text(
                        text = stringResource(R.string.gauge_session_fmt, audioSessionId),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
