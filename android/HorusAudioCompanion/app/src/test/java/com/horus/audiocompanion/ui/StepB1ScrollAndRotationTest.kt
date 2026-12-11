package com.horus.audiocompanion.ui

import android.content.pm.ActivityInfo
import com.horus.audiocompanion.media.video.VideoOrientationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StepB1ScrollAndRotationTest {
    private fun appMainDir(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "app/src/main")
            if (candidate.exists()) return candidate
            val nested = File(dir, "android/HorusAudioCompanion/app/src/main")
            if (nested.exists()) return nested
            dir = dir.parentFile
        }
        error("Could not locate app/src/main")
    }

    @Test
    fun c6Screens_haveNoNestedLazyInsideVerticalScroll_andLibraryIsBounded() {
        val uiDir = File(appMainDir(), "java/com/horus/audiocompanion/ui")
        val audited = listOf(
            "DashboardScreen.kt",
            "LibraryHubScreen.kt",
            "MusicPlayerScreen.kt",
            "VideoLibraryScreen.kt",
            "HorusSettingsScreen.kt",
            "InfoScreen.kt",
            "QuickBoostScreen.kt",
        )
        for (name in audited) {
            val src = File(uiDir, name).readText()
            val hasVerticalScroll = src.contains("verticalScroll(")
            val hasLazy = src.contains("LazyColumn(") || src.contains("LazyVerticalGrid(")
            assertFalse("Nested verticalScroll + Lazy container detected in $name", hasVerticalScroll && hasLazy)
        }
        val libHub = File(uiDir, "LibraryHubScreen.kt").readText()
        assertTrue("LibraryHubScreen must bound active segment with weight(1f)", libHub.contains("Modifier.weight(1f)"))
    }

    @Test
    fun videoOrientationState_switchesToSensorLandscapeAndRestoresPriorOrientation() {
        val initial = VideoOrientationState()
        assertFalse(initial.isLandscapeFullscreen)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, initial.requestedActivityOrientation())

        val landscape = initial.enterLandscape(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
        assertTrue(landscape.isLandscapeFullscreen)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, landscape.requestedActivityOrientation())

        // Idempotent re-enter preserves original saved orientation
        val landscapeAgain = landscape.enterLandscape(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, landscapeAgain.previousOrientation)

        val restored = landscapeAgain.exitLandscape()
        assertFalse(restored.isLandscapeFullscreen)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, restored.requestedActivityOrientation())
    }

    @Test
    fun manifestMainActivity_declaresOrientationAndScreenSizeConfigChanges() {
        val manifest = File(appMainDir(), "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:configChanges=\"orientation|screenSize|screenLayout|smallestScreenSize\""))
    }
}
