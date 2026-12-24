package com.horus.audiocompanion.media.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * R12-Fix2 deterministic unit & static regression suite for video brightness/volume/seek gestures:
 * 1. HyperOS / MIUI high-range brightness normalization (0..4095, 0..16383) & auto-brightness (-1f).
 * 2. Continuous drag clamping `[0.01f, 1.0f]` without `0f` black-screen lock or `NaN`.
 * 3. Physical-side RTL/LTR parity (Arabic & English map physical left -> BRIGHTNESS, right -> VOLUME).
 * 4. Strict axis-lock latching (diagonal drift after lock cannot switch BRIGHTNESS into SEEK).
 * 5. Static regression check confirming `brightness` and `systemVolumePercent` are NEVER `.pointerInput(...)` keys.
 */
class R12VideoGestureRestorationTest {

    private fun appMainRoot(): File {
        val candidates = listOf(File("src/main"), File("app/src/main"))
        return candidates.first { it.exists() }
    }

    @Test
    fun normalizeInitialBrightness_handlesStandardMiuiHyperOsAndExplicitWindowValues() {
        // Standard 0..255 Android scale
        val std = HorusVideoGestureController.normalizeInitialBrightness(
            windowScreenBrightness = -1f,
            systemRawBrightness = 128,
            systemMaxBrightness = 255,
        )
        assertEquals(128f / 255f, std, 0.01f)

        // Xiaomi / MIUI / HyperOS 0..4095 scale with explicit max
        val hyperOsExplicit = HorusVideoGestureController.normalizeInitialBrightness(
            windowScreenBrightness = -1f,
            systemRawBrightness = 2048,
            systemMaxBrightness = 4095,
        )
        assertEquals(2048f / 4095f, hyperOsExplicit, 0.01f)
        assertTrue("HyperOS mid-range brightness must NOT clamp to 1.0f", hyperOsExplicit < 0.6f)

        // Xiaomi / MIUI / HyperOS 0..4095 scale when systemMaxBrightness resource is unknown/null
        val hyperOsFallback = HorusVideoGestureController.normalizeInitialBrightness(
            windowScreenBrightness = -1f,
            systemRawBrightness = 2048,
            systemMaxBrightness = null,
        )
        assertEquals(2048f / 4095f, hyperOsFallback, 0.01f)
        assertTrue("Unknown-max >255 brightness must NOT clamp to 1.0f", hyperOsFallback < 0.6f)

        // Explicit window override takes precedence over system auto-brightness
        val explicitWindow = HorusVideoGestureController.normalizeInitialBrightness(
            windowScreenBrightness = 0.35f,
            systemRawBrightness = 4095,
            systemMaxBrightness = 4095,
        )
        assertEquals(0.35f, explicitWindow, 0.0001f)

        // Unreadable system brightness falls back cleanly to 0.5f
        val unreadable = HorusVideoGestureController.normalizeInitialBrightness(
            windowScreenBrightness = -1f,
            systemRawBrightness = null,
            systemMaxBrightness = null,
        )
        assertEquals(HorusVideoGestureController.DEFAULT_FALLBACK_BRIGHTNESS, unreadable, 0.0001f)
    }

    @Test
    fun computeBrightnessForDrag_increasesUpDecreasesDownAndClampsSafely() {
        val viewportH = 1000f
        val up = HorusVideoGestureController.computeBrightnessForDrag(
            startBrightness = 0.50f,
            totalDeltaYPx = -200f,
            viewportHeightPx = viewportH,
        )
        assertTrue("Dragging UP must increase brightness", up > 0.70f && up < 1.0f)

        val clampedHigh = HorusVideoGestureController.computeBrightnessForDrag(
            startBrightness = 0.50f,
            totalDeltaYPx = -2000f,
            viewportHeightPx = viewportH,
        )
        assertEquals(1.0f, clampedHigh, 0.0001f)

        val clampedLow = HorusVideoGestureController.computeBrightnessForDrag(
            startBrightness = 0.50f,
            totalDeltaYPx = 2000f,
            viewportHeightPx = viewportH,
        )
        assertEquals(0.01f, clampedLow, 0.0001f)
        assertTrue("Brightness must never drop to 0f black-screen lock", clampedLow >= 0.01f)

        val nanSafe = HorusVideoGestureController.computeBrightnessForDrag(
            startBrightness = Float.NaN,
            totalDeltaYPx = Float.NaN,
            viewportHeightPx = viewportH,
        )
        assertFalse("Result must never be NaN", nanSafe.isNaN())
        assertTrue(nanSafe in 0.01f..1.0f)
    }

    @Test
    fun physicalZoneClassification_isIdenticalUnderLtrAndRtl_andRespectsEdgeMargins() {
        val w = 1080f
        val h = 720f
        val edge = 40f

        for (rtl in listOf(false, true)) {
            assertEquals(
                VideoGestureZone.LEFT_BRIGHTNESS,
                HorusVideoGestureController.classifyPhysicalZone(200f, 360f, w, h, edge, isRtlLayout = rtl),
            )
            assertEquals(
                VideoGestureZone.CENTER_DEADBAND,
                HorusVideoGestureController.classifyPhysicalZone(540f, 360f, w, h, edge, isRtlLayout = rtl),
            )
            assertEquals(
                VideoGestureZone.RIGHT_VOLUME,
                HorusVideoGestureController.classifyPhysicalZone(880f, 360f, w, h, edge, isRtlLayout = rtl),
            )
            assertEquals(
                VideoGestureZone.EDGE_IGNORED,
                HorusVideoGestureController.classifyPhysicalZone(10f, 360f, w, h, edge, isRtlLayout = rtl),
            )
            assertEquals(
                VideoGestureZone.EDGE_IGNORED,
                HorusVideoGestureController.classifyPhysicalZone(1070f, 360f, w, h, edge, isRtlLayout = rtl),
            )
        }
    }

    @Test
    fun axisLock_latchesOnBrightnessAndNeverSwitchesToSeekOnDiagonalDrift() {
        val slop = 24f
        // Sub-slop movement remains UNDECIDED
        val initial = HorusVideoGestureController.resolveAxisLock(
            currentLock = VideoGestureAxisLock.UNDECIDED,
            zone = VideoGestureZone.LEFT_BRIGHTNESS,
            totalDx = 5f,
            totalDy = -10f,
            touchSlopPx = slop,
        )
        assertEquals(VideoGestureAxisLock.UNDECIDED, initial)

        // Vertical drag past slop latches to BRIGHTNESS
        val latched = HorusVideoGestureController.resolveAxisLock(
            currentLock = initial,
            zone = VideoGestureZone.LEFT_BRIGHTNESS,
            totalDx = 8f,
            totalDy = -40f,
            touchSlopPx = slop,
        )
        assertEquals(VideoGestureAxisLock.BRIGHTNESS, latched)

        // Subsequent large horizontal drift MUST remain BRIGHTNESS (never switch to SEEK mid-swipe)
        val afterDiagonalDrift = HorusVideoGestureController.resolveAxisLock(
            currentLock = latched,
            zone = VideoGestureZone.LEFT_BRIGHTNESS,
            totalDx = 250f,
            totalDy = -45f,
            touchSlopPx = slop,
        )
        assertEquals(VideoGestureAxisLock.BRIGHTNESS, afterDiagonalDrift)
    }

    @Test
    fun horusVideoPlayerHostSource_neverKeysPointerInputOnBrightnessOrVolume() {
        val src = File(appMainRoot(), "java/com/horus/audiocompanion/media/video/HorusVideoPlayerHost.kt").readText()
        val pointerInputCalls = Regex("""\.pointerInput\(([^)]*)\)""").findAll(src).map { it.groupValues[1] }.toList()
        assertTrue("Expected pointerInput blocks in HorusVideoPlayerHost.kt", pointerInputCalls.isNotEmpty())
        pointerInputCalls.forEach { keys ->
            assertFalse("pointerInput must NEVER key on brightness: $keys", keys.contains("brightness"))
            assertFalse("pointerInput must NEVER key on systemVolumePercent: $keys", keys.contains("systemVolumePercent"))
            assertFalse("pointerInput must NEVER key on durationMs: $keys", keys.contains("durationMs"))
            assertFalse("pointerInput must NEVER key on viewportSize: $keys", keys.contains("viewportSize"))
        }
        assertTrue(
            "HorusVideoPlayerHost must restore BRIGHTNESS_OVERRIDE_NONE on exit",
            src.contains("BRIGHTNESS_OVERRIDE_NONE"),
        )
    }
}
