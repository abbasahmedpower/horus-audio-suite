package com.horus.audiocompanion.media.video

import android.media.MediaCodecList
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlin.math.roundToInt

enum class VideoDecoderPreference(val label: String) {
    HW("HW (MediaCodec)"),
    HW_PLUS("HW+ (Hybrid)"),
    SW("SW (Software Fallback)"),
}

enum class VideoAspectMode(val label: String) {
    FIT("Fit"),
    FILL("Fill"),
    ZOOM("Zoom"),
    RATIO_16_9("16:9"),
    ;

    fun next(): VideoAspectMode = when (this) {
        FIT -> FILL
        FILL -> ZOOM
        ZOOM -> RATIO_16_9
        RATIO_16_9 -> FIT
    }
}

enum class VideoRepeatMode(val exoRepeatMode: Int, val label: String) {
    OFF(androidx.media3.common.Player.REPEAT_MODE_OFF, "Loop"),
    ALL(androidx.media3.common.Player.REPEAT_MODE_ALL, "Loop All"),
    ONE(androidx.media3.common.Player.REPEAT_MODE_ONE, "Loop 1"),
    ;

    fun next(): VideoRepeatMode = when (this) {
        OFF -> ALL
        ALL -> ONE
        ONE -> OFF
    }
}

data class MediaTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val language: String? = null,
    val selected: Boolean = false,
)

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
    val decoderPreference: VideoDecoderPreference = VideoDecoderPreference.HW,
    val subtitleDelayMs: Long = 0L,
    val brightnessNormalized: Float = -1.0f,
    val subtitleCues: List<SubtitleCue> = emptyList(),
    val activeSubtitleText: String? = null,
    val errorMessage: String? = null,
    val audioPathLabel: String = "HORUS Media3 Unified DSP",
)

object DeviceCodecInspector {
    fun listSupportedVideoDecoders(): List<String> = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder }
            .flatMap { info -> info.supportedTypes.filter { it.startsWith("video/") } }
            .distinct()
            .sorted()
    }.getOrDefault(emptyList())
}

object MxGestureMath {
    const val SUBTITLE_OFFSET_MIN_MS = -10_000L
    const val SUBTITLE_OFFSET_MAX_MS = 10_000L
    const val BT_AV_SYNC_MIN_MS = -500L
    const val BT_AV_SYNC_MAX_MS = 500L
    val PLAYBACK_SPEED_OPTIONS = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f, 4.0f)

    fun clampSubtitleOffsetMs(offsetMs: Long): Long =
        offsetMs.coerceIn(SUBTITLE_OFFSET_MIN_MS, SUBTITLE_OFFSET_MAX_MS)

    fun clampBtAvSyncMs(offsetMs: Long): Long =
        offsetMs.coerceIn(BT_AV_SYNC_MIN_MS, BT_AV_SYNC_MAX_MS)

    fun formatDurationMs(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, mins, secs)
        } else {
            "%02d:%02d".format(mins, secs)
        }
    }

    fun formatSeekHud(startMs: Long, targetMs: Long): String {
        val deltaSec = (targetMs - startMs) / 1000L
        val sign = if (deltaSec >= 0L) "+" else "-"
        return "$sign${kotlin.math.abs(deltaSec)}s  →  ${formatDurationMs(targetMs)}"
    }

    fun computeSeekPositionMs(
        startPositionMs: Long,
        dragDeltaPx: Float,
        viewportWidthPx: Float,
        durationMs: Long,
    ): Long {
        if (durationMs <= 0L || viewportWidthPx <= 1f) return startPositionMs.coerceAtLeast(0L)
        val fraction = dragDeltaPx / viewportWidthPx
        val deltaMs = (fraction * 90_000f).toLong()
        return (startPositionMs + deltaMs).coerceIn(0L, durationMs)
    }

    fun computeBrightnessNormalized(startBrightness: Float, dragDeltaYPx: Float, viewportHeightPx: Float): Float {
        if (viewportHeightPx <= 1f) return startBrightness.coerceIn(0.05f, 1.0f)
        val base = if (startBrightness < 0f) 0.5f else startBrightness
        val sweepPx = (viewportHeightPx * 0.35f).coerceAtLeast(1f)
        val delta = -dragDeltaYPx / sweepPx
        return (base + delta).coerceIn(0.05f, 1.0f)
    }

    fun computeVolumeNormalized(startNormalized: Float, dragDeltaYPx: Float, viewportHeightPx: Float): Float {
        if (viewportHeightPx <= 1f) return startNormalized.coerceIn(0f, 1f)
        val sweepPx = (viewportHeightPx * 0.35f).coerceAtLeast(1f)
        val delta = -dragDeltaYPx / sweepPx
        return (startNormalized + delta).coerceIn(0f, 1f)
    }

    fun computeVolumePercent(startPercent: Int, dragDeltaYPx: Float, viewportHeightPx: Float): Int {
        if (viewportHeightPx <= 1f) return startPercent.coerceIn(0, 100)
        return (computeVolumeNormalized(startPercent / 100f, dragDeltaYPx, viewportHeightPx) * 100f).roundToInt().coerceIn(0, 100)
    }

    fun shouldShowTopBarMeta(widthDp: Int): Boolean = widthDp >= 480
}

/**
 * Bounded subtitle parser supporting SRT, WebVTT, and ASS/SSA Dialogue lines.
 * Preserves Arabic/RTL Unicode shaping cleanly and enforces size/cue caps.
 */
object SrtVttSubtitleParser {
    const val MAX_SUBTITLE_BYTES = 2 * 1024 * 1024
    const val MAX_CUES = 10_000
    const val MAX_CUE_TEXT_LEN = 512

    private val TIME_LINE_REGEX = Regex(
        """(\d{1,2}:)?(\d{2}):(\d{2})[,.](\d{3})\s*-->\s*(\d{1,2}:)?(\d{2}):(\d{2})[,.](\d{3})""",
    )
    private val ASS_DIALOGUE_REGEX = Regex(
        """^Dialogue:\s*\d+,(\d+:\d{2}:\d{2}\.\d{2}),(\d+:\d{2}:\d{2}\.\d{2}),[^,]*,[^,]*,\d+,\d+,\d+,[^,]*,(.*)$""",
    )
    private val ASS_OVERRIDE_TAG_REGEX = Regex("""\{[^}]*\}""")

    /**
     * Decodes subtitle bytes with UTF-8 BOM + strict UTF-8 detection, falling back cleanly
     * to Windows-1256 (Arabic ANSI) so Arabic .srt/.vtt/.ass files never show mojibake.
     */
    fun decodeBytes(bytes: ByteArray, length: Int = bytes.size): String {
        val len = length.coerceIn(0, bytes.size)
        if (len == 0) return ""
        val hasUtf8Bom = len >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        val offset = if (hasUtf8Bom) 3 else 0
        val utf8Decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            utf8Decoder.decode(ByteBuffer.wrap(bytes, offset, len - offset)).toString()
        } catch (_: Exception) {
            val win1256 = runCatching { Charset.forName("windows-1256") }.getOrDefault(Charsets.UTF_8)
            String(bytes, offset, len - offset, win1256)
        }
    }

    fun parse(rawContent: String): List<SubtitleCue> {
        if (rawContent.isBlank() || rawContent.length > MAX_SUBTITLE_BYTES) return emptyList()
        val lines = rawContent.replace("\r\n", "\n").split("\n")
        val cues = mutableListOf<SubtitleCue>()
        var i = 0
        while (i < lines.size && cues.size < MAX_CUES) {
            val trimmed = lines[i].trim()
            val srtMatch = TIME_LINE_REGEX.find(trimmed)
            val assMatch = if (srtMatch == null) ASS_DIALOGUE_REGEX.find(trimmed) else null

            if (srtMatch != null) {
                val startMs = parseTimestampMs(
                    srtMatch.groupValues[1],
                    srtMatch.groupValues[2],
                    srtMatch.groupValues[3],
                    srtMatch.groupValues[4],
                )
                val endMs = parseTimestampMs(
                    srtMatch.groupValues[5],
                    srtMatch.groupValues[6],
                    srtMatch.groupValues[7],
                    srtMatch.groupValues[8],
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
            } else if (assMatch != null) {
                val startMs = parseAssTimeMs(assMatch.groupValues[1])
                val endMs = parseAssTimeMs(assMatch.groupValues[2])
                val cleanText = assMatch.groupValues[3]
                    .replace(ASS_OVERRIDE_TAG_REGEX, "")
                    .replace("\\N", "\n")
                    .replace("\\n", "\n")
                    .trim()
                    .take(MAX_CUE_TEXT_LEN)
                if (cleanText.isNotEmpty() && endMs >= startMs) {
                    cues.add(SubtitleCue(startMs, endMs, cleanText))
                }
                i++
            } else {
                i++
            }
        }
        return cues
    }

    fun findActiveCue(cues: List<SubtitleCue>, positionMs: Long, delayMs: Long = 0L): String? {
        val effectivePos = positionMs - delayMs
        return cues.firstOrNull { effectivePos in it.startMs..it.endMs }?.text
    }

    private fun parseTimestampMs(hoursGroup: String, minStr: String, secStr: String, msStr: String): Long {
        val hours = hoursGroup.trimEnd(':').toLongOrNull() ?: 0L
        val mins = minStr.toLongOrNull() ?: 0L
        val secs = secStr.toLongOrNull() ?: 0L
        val ms = msStr.toLongOrNull() ?: 0L
        return ((hours * 3600L) + (mins * 60L) + secs) * 1000L + ms
    }

    private fun parseAssTimeMs(ts: String): Long {
        val parts = ts.split(":", ".")
        if (parts.size != 4) return 0L
        val h = parts[0].toLongOrNull() ?: 0L
        val m = parts[1].toLongOrNull() ?: 0L
        val s = parts[2].toLongOrNull() ?: 0L
        val cs = parts[3].toLongOrNull() ?: 0L
        return ((h * 3600L) + (m * 60L) + s) * 1000L + cs * 10L
    }
}

enum class HorusVideoPlayerMode {
    INTERNAL,
    EXTERNAL,
    ASK,
}

object VideoHudVisibilityStateMachine {
    const val AUTO_HIDE_DELAY_MS = 5_000L

    fun shouldAutoHide(
        controlsVisible: Boolean,
        isPlaying: Boolean,
        isBuffering: Boolean,
        isSeeking: Boolean,
        anyDialogOrSheetOpen: Boolean,
        controlsLocked: Boolean,
    ): Boolean = controlsVisible &&
        isPlaying &&
        !isBuffering &&
        !isSeeking &&
        !anyDialogOrSheetOpen &&
        !controlsLocked

    fun onSingleTap(controlsVisible: Boolean): Boolean = !controlsVisible
}
