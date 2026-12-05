package com.horus.audiocompanion.media.video

data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

data class VideoPlayerUiState(
    val videoUriString: String? = null,
    val title: String = "No video selected",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val brightnessNormalized: Float = -1.0f, // -1f = system default
    val subtitleCues: List<SubtitleCue> = emptyList(),
    val activeSubtitleText: String? = null,
    val errorMessage: String? = null,
    val audioPathLabel: String = "Platform MediaPlayer Audio Path (not HORUS Music DSP)",
)

object MxGestureMath {
    fun computeSeekPositionMs(
        startPositionMs: Long,
        dragDeltaPx: Float,
        viewportWidthPx: Float,
        durationMs: Long,
    ): Long {
        if (durationMs <= 0L || viewportWidthPx <= 1f) return startPositionMs.coerceAtLeast(0L)
        val fraction = dragDeltaPx / viewportWidthPx
        val deltaMs = (fraction * 90_000f).toLong() // full screen width = 90s scrub
        return (startPositionMs + deltaMs).coerceIn(0L, durationMs)
    }

    fun computeBrightnessNormalized(startBrightness: Float, dragDeltaYPx: Float, viewportHeightPx: Float): Float {
        if (viewportHeightPx <= 1f) return startBrightness.coerceIn(0.05f, 1.0f)
        val base = if (startBrightness < 0f) 0.5f else startBrightness
        val delta = -dragDeltaYPx / viewportHeightPx
        return (base + delta).coerceIn(0.05f, 1.0f)
    }

    fun computeVolumePercent(startPercent: Int, dragDeltaYPx: Float, viewportHeightPx: Float): Int {
        if (viewportHeightPx <= 1f) return startPercent.coerceIn(0, 100)
        val delta = ((-dragDeltaYPx / viewportHeightPx) * 100f).toInt()
        return (startPercent + delta).coerceIn(0, 100)
    }
}

object SrtVttSubtitleParser {
    const val MAX_SUBTITLE_BYTES = 2 * 1024 * 1024
    const val MAX_CUES = 10_000
    const val MAX_CUE_TEXT_LEN = 512

    private val TIME_LINE_REGEX = Regex(
        """(\d{1,2}:)?(\d{2}):(\d{2})[,.](\d{3})\s*-->\s*(\d{1,2}:)?(\d{2}):(\d{2})[,.](\d{3})""",
    )

    fun parse(rawContent: String): List<SubtitleCue> {
        if (rawContent.isBlank() || rawContent.length > MAX_SUBTITLE_BYTES) return emptyList()
        val lines = rawContent.replace("\r\n", "\n").split("\n")
        val cues = mutableListOf<SubtitleCue>()
        var i = 0
        while (i < lines.size && cues.size < MAX_CUES) {
            val match = TIME_LINE_REGEX.find(lines[i].trim())
            if (match != null) {
                val startMs = parseTimestampMs(
                    match.groupValues[1],
                    match.groupValues[2],
                    match.groupValues[3],
                    match.groupValues[4],
                )
                val endMs = parseTimestampMs(
                    match.groupValues[5],
                    match.groupValues[6],
                    match.groupValues[7],
                    match.groupValues[8],
                )
                i++
                val textLines = mutableListOf<String>()
                while (i < lines.size && lines[i].isNotBlank() && textLines.size < 8) {
                    textLines.add(lines[i].trim().take(MAX_CUE_TEXT_LEN))
                    i++
                }
                val text = textLines.joinToString("\n").take(MAX_CUE_TEXT_LEN)
                if (text.isNotEmpty() && endMs >= startMs) {
                    cues.add(SubtitleCue(startMs, endMs, text))
                }
            } else {
                i++
            }
        }
        return cues
    }

    fun findActiveCue(cues: List<SubtitleCue>, positionMs: Long): String? =
        cues.firstOrNull { positionMs in it.startMs..it.endMs }?.text

    private fun parseTimestampMs(hoursGroup: String, minStr: String, secStr: String, msStr: String): Long {
        val hours = hoursGroup.trimEnd(':').toLongOrNull() ?: 0L
        val mins = minStr.toLongOrNull() ?: 0L
        val secs = secStr.toLongOrNull() ?: 0L
        val ms = msStr.toLongOrNull() ?: 0L
        return ((hours * 3600L) + (mins * 60L) + secs) * 1000L + ms
    }
}
