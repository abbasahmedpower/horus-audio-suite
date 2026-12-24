package com.horus.audiocompanion.media.video

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Physical horizontal zones on the video surface, evaluated strictly in physical
 * screen X coordinates so Arabic/RTL layout direction never flips brightness and volume sides.
 */
enum class VideoGestureZone {
    LEFT_BRIGHTNESS,
    CENTER_DEADBAND,
    RIGHT_VOLUME,
    EDGE_IGNORED,
}

/**
 * Latched gesture axis for a single pointer drag session. Once locked away from [UNDECIDED],
 * diagonal finger drift cannot switch brightness/volume into seek mid-swipe.
 */
enum class VideoGestureAxisLock {
    UNDECIDED,
    BRIGHTNESS,
    VOLUME,
    SEEK,
    IGNORED,
}

/**
 * Pure-JVM deterministic controller for HORUS video player swipe gestures:
 * - Normalizes OEM high-range brightness values (Xiaomi / MIUI / HyperOS 0..4095, 0..16383)
 *   and system auto-brightness (`-1f`) without clamping mid-range values to 100%.
 * - Evaluates physical left/right zones identically in LTR and RTL locales.
 * - Latches axis lock after touch slop so diagonal drift never hijacks an active drag.
 */
object HorusVideoGestureController {
    const val MIN_BRIGHTNESS: Float = 0.01f
    const val MAX_BRIGHTNESS: Float = 1.0f
    const val DEFAULT_FALLBACK_BRIGHTNESS: Float = 0.5f

    const val LEFT_ZONE_MAX_FRACTION: Float = 0.42f
    const val RIGHT_ZONE_MIN_FRACTION: Float = 0.58f
    const val DEFAULT_TOUCH_SLOP_PX: Float = 24f
    const val DEFAULT_DRAG_SENSITIVITY_FRACTION: Float = 0.65f

    /**
     * Resolves initial normalized brightness in `[0.01f, 1.0f]`:
     * 1. If the window already has an explicit manual override (`0.01f..1.0f`), preserve it
     *    for seamless continuity across consecutive swipes.
     * 2. Otherwise (system auto-brightness `< 0f`), normalize [systemRawBrightness] against
     *    [systemMaxBrightness] (e.g., `config_screenBrightnessSettingMaximum`) or OEM range
     *    heuristics (`255`, `2047`, `4095`, `16383`) so HyperOS/MIUI values like `2048` map
     *    to `~0.50f` instead of clamping `2048 / 255 = 8.03 -> 1.0f`.
     */
    fun normalizeInitialBrightness(
        windowScreenBrightness: Float,
        systemRawBrightness: Int?,
        systemMaxBrightness: Int? = null,
    ): Float {
        if (windowScreenBrightness.isFinite() && windowScreenBrightness in MIN_BRIGHTNESS..MAX_BRIGHTNESS) {
            return windowScreenBrightness
        }
        val raw = systemRawBrightness ?: return DEFAULT_FALLBACK_BRIGHTNESS
        if (raw < 0) return DEFAULT_FALLBACK_BRIGHTNESS

        val maxScale = when {
            systemMaxBrightness != null && systemMaxBrightness > 0 && raw <= systemMaxBrightness ->
                systemMaxBrightness.toFloat()
            raw <= 255 -> 255f
            raw <= 2047 -> 2047f
            raw <= 4095 -> 4095f
            else -> maxOf(16383f, raw.toFloat())
        }
        return (raw.toFloat() / maxScale).coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
    }

    /**
     * Classifies a gesture start point using physical screen X/Y coordinates.
     * [isRtlLayout] is intentionally ignored for zone assignment so physical left always
     * controls brightness and physical right always controls volume in both EN and AR.
     */
    @Suppress("UNUSED_PARAMETER")
    fun classifyPhysicalZone(
        startX: Float,
        startY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        edgeMarginPx: Float = 0f,
        isRtlLayout: Boolean = false,
    ): VideoGestureZone {
        if (!startX.isFinite() || !startY.isFinite() || viewportWidth <= 1f || viewportHeight <= 1f) {
            return VideoGestureZone.EDGE_IGNORED
        }
        val safeEdge = edgeMarginPx.coerceAtLeast(0f).coerceAtMost(minOf(viewportWidth, viewportHeight) * 0.15f)
        if (safeEdge > 0f && (
                startX < safeEdge ||
                    startX > viewportWidth - safeEdge ||
                    startY < safeEdge ||
                    startY > viewportHeight - safeEdge
                )
        ) {
            return VideoGestureZone.EDGE_IGNORED
        }
        val xFraction = startX / viewportWidth
        return when {
            xFraction < LEFT_ZONE_MAX_FRACTION -> VideoGestureZone.LEFT_BRIGHTNESS
            xFraction > RIGHT_ZONE_MIN_FRACTION -> VideoGestureZone.RIGHT_VOLUME
            else -> VideoGestureZone.CENTER_DEADBAND
        }
    }

    /**
     * Latches a gesture axis once pointer movement exceeds [touchSlopPx].
     * Once locked away from [VideoGestureAxisLock.UNDECIDED], the lock is immutable for the
     * remainder of the drag gesture.
     */
    fun resolveAxisLock(
        currentLock: VideoGestureAxisLock,
        zone: VideoGestureZone,
        totalDx: Float,
        totalDy: Float,
        touchSlopPx: Float = DEFAULT_TOUCH_SLOP_PX,
    ): VideoGestureAxisLock {
        if (currentLock != VideoGestureAxisLock.UNDECIDED) return currentLock
        if (zone == VideoGestureZone.EDGE_IGNORED) return VideoGestureAxisLock.IGNORED

        val slop = touchSlopPx.coerceAtLeast(1f)
        val absX = abs(totalDx)
        val absY = abs(totalDy)
        if (absX < slop && absY < slop) return VideoGestureAxisLock.UNDECIDED

        if (absX > absY * 1.2f) {
            return VideoGestureAxisLock.SEEK
        }
        return when (zone) {
            VideoGestureZone.LEFT_BRIGHTNESS -> VideoGestureAxisLock.BRIGHTNESS
            VideoGestureZone.RIGHT_VOLUME -> VideoGestureAxisLock.VOLUME
            VideoGestureZone.CENTER_DEADBAND -> {
                if (absX >= slop && absX > absY) VideoGestureAxisLock.SEEK else VideoGestureAxisLock.UNDECIDED
            }
            VideoGestureZone.EDGE_IGNORED -> VideoGestureAxisLock.IGNORED
        }
    }

    /**
     * Smooth vertical drag-to-brightness calculation:
     * dragging UP (`totalDeltaYPx < 0`) increases brightness; dragging DOWN decreases it.
     * Always clamps cleanly within `[0.01f, 1.0f]` (never `0f` black-screen lock or `NaN`).
     */
    fun computeBrightnessForDrag(
        startBrightness: Float,
        totalDeltaYPx: Float,
        viewportHeightPx: Float,
        sensitivityFraction: Float = DEFAULT_DRAG_SENSITIVITY_FRACTION,
    ): Float {
        val safeStart = if (startBrightness.isFinite()) {
            startBrightness.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
        } else {
            DEFAULT_FALLBACK_BRIGHTNESS
        }
        if (!viewportHeightPx.isFinite() || viewportHeightPx <= 1f) return safeStart
        val deltaY = if (totalDeltaYPx.isFinite()) totalDeltaYPx else 0f
        val sensitivityPx = (viewportHeightPx * sensitivityFraction.coerceIn(0.2f, 2.0f)).coerceAtLeast(1f)
        return (safeStart - (deltaY / sensitivityPx)).coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
    }

    /**
     * Continuous fractional volume accumulator in `[0f, 1f]` so slow drags step
     * `AudioManager.STREAM_MUSIC` reliably without integer truncation jitter.
     */
    fun computeVolumeNormalizedForDrag(
        startVolumeNorm: Float,
        totalDeltaYPx: Float,
        viewportHeightPx: Float,
        sensitivityFraction: Float = DEFAULT_DRAG_SENSITIVITY_FRACTION,
    ): Float {
        val safeStart = if (startVolumeNorm.isFinite()) startVolumeNorm.coerceIn(0f, 1f) else 0.5f
        if (!viewportHeightPx.isFinite() || viewportHeightPx <= 1f) return safeStart
        val deltaY = if (totalDeltaYPx.isFinite()) totalDeltaYPx else 0f
        val sensitivityPx = (viewportHeightPx * sensitivityFraction.coerceIn(0.2f, 2.0f)).coerceAtLeast(1f)
        return (safeStart - (deltaY / sensitivityPx)).coerceIn(0f, 1f)
    }

    fun volumeNormalizedToPercent(norm: Float): Int {
        if (!norm.isFinite()) return 50
        return (norm.coerceIn(0f, 1f) * 100f).roundToInt().coerceIn(0, 100)
    }
}
