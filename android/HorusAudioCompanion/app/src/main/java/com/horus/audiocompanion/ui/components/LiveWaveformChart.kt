package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.ui.theme.SemanticColors

/**
 * Zero-recomposition waveform chart adapted from StreamLinkWear.
 * Reads [signalHistory] inside the Draw phase for 60 FPS telemetry rendering.
 */
@Composable
fun LiveWaveformChart(
    signalHistory: State<FloatArray>,
    maxScale: Float = 100f,
    height: Dp = 84.dp,
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
    ) {
        val history = signalHistory.value
        if (history.isEmpty()) return@Canvas
        drawGrid(gridColor)
        drawWaveform(history, maxScale)
        drawGlowDot(history, maxScale)
    }
}

private fun DrawScope.drawGrid(gridColor: Color) {
    val lines = 4
    repeat(lines) { i ->
        val y = size.height * (i + 1) / (lines + 1)
        drawLine(
            color = gridColor,
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = 1f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
        )
    }
}

private fun DrawScope.drawWaveform(history: FloatArray, maxScale: Float) {
    val n = history.size
    val stepX = size.width / (n - 1).coerceAtLeast(1)
    val ratio = (history.last() / maxScale).coerceIn(0f, 1f)
    val lineColor = when {
        ratio < 0.35f -> SemanticColors.Poor
        ratio < 0.65f -> SemanticColors.Degraded
        else -> SemanticColors.HorusGold
    }

    val path = Path()
    history.forEachIndexed { index, value ->
        val x = index * stepX
        val y = size.height - (value / maxScale).coerceIn(0f, 1f) * size.height
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }

    val fillPath = Path().apply {
        addPath(path)
        lineTo(size.width, size.height)
        lineTo(0f, size.height)
        close()
    }

    drawPath(
        path = fillPath,
        brush = Brush.verticalGradient(
            colors = listOf(lineColor.copy(alpha = 0.32f), Color.Transparent),
            startY = 0f,
            endY = size.height,
        ),
    )
    drawPath(path = path, color = lineColor, style = Stroke(width = 2.5f, cap = StrokeCap.Round))
}

private fun DrawScope.drawGlowDot(history: FloatArray, maxScale: Float) {
    val ratio = (history.last() / maxScale).coerceIn(0f, 1f)
    val dotColor = when {
        ratio < 0.35f -> SemanticColors.Poor
        ratio < 0.65f -> SemanticColors.Degraded
        else -> SemanticColors.HorusGold
    }
    val x = size.width
    val y = size.height - ratio * size.height
    drawCircle(color = dotColor.copy(alpha = 0.25f), radius = 10f, center = Offset(x, y))
    drawCircle(color = dotColor, radius = 4f, center = Offset(x, y))
}
