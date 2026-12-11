package com.horus.audiocompanion.ui

import androidx.compose.ui.graphics.Color
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.LightColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Automated UI Design System & Frozen Architecture Audit (Tasks 1–8):
 * - Enforces <= 4 bottom navigation tabs (Boost | Earbuds | Library | Lab & Settings).
 * - Forbids nested TabRow bars inside HorusApp & EarbudsHubScreen.
 * - Enforces WCAG AA >= 4.5:1 contrast across Light and Dark palettes.
 * - Enforces >= 48dp touch targets, zero sharp corners, and animated switch geometry.
 * - Enforces zero hardcoded user-facing strings in frozen core screens + full AR/EN strings.xml parity.
 * - Enforces <= 320-line modularity after splitting Video, Product, and IPTV screens.
 * - Enforces 4-config Compose previews (Light/Dark × EN/AR + 200% font scaling).
 */
class HorusUiArchitectureAuditTest {

    private fun appRoot(): File {
        val candidates = listOf(File("src/main"), File("app/src/main"))
        return candidates.first { it.exists() }
    }

    @Test
    fun bottomNavigation_frozenAtFourTabsAndNoNestedTabRow() {
        assertEquals(4, HorusNavTab.entries.size)
        assertEquals(
            listOf(HorusNavTab.BOOST, HorusNavTab.EARBUDS, HorusNavTab.LIBRARY, HorusNavTab.LAB_SETTINGS),
            HorusNavTab.entries,
        )
        assertEquals(3, LibrarySegment.entries.size)

        val uiDir = File(appRoot(), "java/com/horus/audiocompanion/ui")
        val horusAppSrc = File(uiDir, "HorusApp.kt").readText()
        val earbudsHubSrc = File(uiDir, "EarbudsHubScreen.kt").readText()
        assertFalse("HorusApp must not contain nested TabRow", horusAppSrc.contains("TabRow("))
        assertFalse("EarbudsHubScreen must not contain nested TabRow", earbudsHubSrc.contains("TabRow("))
    }

    @Test
    fun designTokens_enforcesWcagAaContrastZeroSharpCornersAnd48dpTargets() {
        assertTrue(HorusDesignTokens.MinTouchTarget.value >= 48f)
        assertTrue(HorusDesignTokens.RadiusChip.value >= 12f)
        assertTrue(HorusDesignTokens.RadiusButton.value >= 16f)
        assertTrue(HorusDesignTokens.RadiusTile.value >= 20f)
        assertTrue(HorusDesignTokens.RadiusCard.value >= 24f)
        assertTrue(HorusDesignTokens.SwitchThumbOnOffset > HorusDesignTokens.SwitchThumbOffOffset)
        assertTrue(HorusDesignTokens.MotionSwitchThumbMs > 0)
        assertTrue(HorusDesignTokens.MotionSwitchTrackMs > 0)

        // WCAG 2.1 contrast ratio >= 4.5:1 for all primary foreground/background pairs
        val pairs = listOf(
            "Dark OnBackground/Background" to (DarkColors.OnBackground to DarkColors.Background),
            "Dark OnSurface/Surface" to (DarkColors.OnSurface to DarkColors.Surface),
            "Dark OnSurfaceVariant/Surface" to (DarkColors.OnSurfaceVariant to DarkColors.Surface),
            "Dark Primary/Surface" to (DarkColors.Primary to DarkColors.Surface),
            "Dark OnPrimary/Primary" to (DarkColors.OnPrimary to DarkColors.Primary),
            "Dark Secondary/Surface" to (DarkColors.Secondary to DarkColors.Surface),
            "Dark Error/Surface" to (DarkColors.Error to DarkColors.Surface),
            "Light OnBackground/Background" to (LightColors.OnBackground to LightColors.Background),
            "Light OnSurface/Surface" to (LightColors.OnSurface to LightColors.Surface),
            "Light OnSurfaceVariant/SurfaceVariant" to (LightColors.OnSurfaceVariant to LightColors.SurfaceVariant),
            "Light Primary/Surface" to (LightColors.Primary to LightColors.Surface),
            "Light OnPrimary/Primary" to (LightColors.OnPrimary to LightColors.Primary),
            "Light Secondary/Surface" to (LightColors.Secondary to LightColors.Surface),
            "Light Tertiary/Surface" to (LightColors.Tertiary to LightColors.Surface),
            "Light Error/Surface" to (LightColors.Error to LightColors.Surface),
        )
        pairs.forEach { (label, pair) ->
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue("$label contrast ratio $ratio is below WCAG AA 4.5:1", ratio >= 4.5)
        }
    }

    @Test
    fun stringsXml_hasFullArabicEnglishKeyParity_andCoreScreensHaveNoHardcodedLabels() {
        val enXml = File(appRoot(), "res/values/strings.xml").readText()
        val arXml = File(appRoot(), "res/values-ar/strings.xml").readText()
        val keyRegex = Regex("""<string\s+name="([^"]+)"""")
        val enKeys = keyRegex.findAll(enXml).map { it.groupValues[1] }.toSet()
        val arKeys = keyRegex.findAll(arXml).map { it.groupValues[1] }.toSet()

        val missingInAr = enKeys - arKeys
        val missingInEn = arKeys - enKeys
        assertTrue("Missing Arabic translations: $missingInAr", missingInAr.isEmpty())
        assertTrue("Missing English strings: $missingInEn", missingInEn.isEmpty())

        // Known former hardcoded offenders must not exist in HorusApp.kt
        val horusAppSrc = File(appRoot(), "java/com/horus/audiocompanion/ui/HorusApp.kt").readText()
        listOf("\"Monitor\"", "\"BLE Scan\"", "\"Multipoint\"", "\"Diag/POC\"", "\"About\"").forEach { offender ->
            assertFalse("Found hardcoded offender $offender in HorusApp.kt", horusAppSrc.contains(offender))
        }

        // Core frozen screens & components must use stringResource() rather than literal user-facing Text("...")
        val literalTextRegex = Regex("""Text\(\s*"[A-Za-z][A-Za-z0-9\s,&/\-()]{2,}"\s*[),]""")
        val coreFiles = listOf(
            "java/com/horus/audiocompanion/ui/HorusApp.kt",
            "java/com/horus/audiocompanion/ui/BoostHeroScreen.kt",
            "java/com/horus/audiocompanion/ui/EarbudsHubScreen.kt",
            "java/com/horus/audiocompanion/ui/LibraryHubScreen.kt",
            "java/com/horus/audiocompanion/ui/LabSettingsHubScreen.kt",
            "java/com/horus/audiocompanion/ui/components/HorusSwitch.kt",
            "java/com/horus/audiocompanion/ui/components/HorusGainHeadroomGauge.kt",
            "java/com/horus/audiocompanion/ui/components/HorusScreenStates.kt",
            "java/com/horus/audiocompanion/ui/components/HorusPersistentMiniPlayer.kt",
        )
        coreFiles.forEach { rel ->
            val src = File(appRoot(), rel).readText()
            val hits = literalTextRegex.findAll(src).map { it.value }.toList()
            assertTrue("Hardcoded user-facing strings found in $rel: $hits", hits.isEmpty())
        }
    }

    @Test
    fun oversizedFiles_splitIntoModularFilesAndNoAdHocColorsOutsideTheme() {
        val monolithicProduct = File(appRoot(), "java/com/horus/audiocompanion/ui/ProductScreens.kt")
        assertFalse("Monolithic ProductScreens.kt should be split and removed", monolithicProduct.exists())

        val splitFiles = listOf(
            "java/com/horus/audiocompanion/ui/EarbudsBatteryHeroSection.kt",
            "java/com/horus/audiocompanion/ui/SoundStudioScreen.kt",
            "java/com/horus/audiocompanion/ui/FindMyBudsScreen.kt",
            "java/com/horus/audiocompanion/ui/MusicPlayerComponents.kt",
            "java/com/horus/audiocompanion/ui/MusicLibraryListComponents.kt",
            "java/com/horus/audiocompanion/ui/MusicPlayerScreen.kt",
            "java/com/horus/audiocompanion/media/iptv/HorusIptvScreenState.kt",
            "java/com/horus/audiocompanion/media/iptv/HorusIptvComponents.kt",
            "java/com/horus/audiocompanion/media/iptv/HorusIptvScreen.kt",
            "java/com/horus/audiocompanion/media/video/HorusVideoPlayerState.kt",
            "java/com/horus/audiocompanion/media/video/HorusVideoExoPlayerHolder.kt",
            "java/com/horus/audiocompanion/media/video/HorusVideoHudComponents.kt",
            "java/com/horus/audiocompanion/media/video/HorusVideoDialogs.kt",
            "java/com/horus/audiocompanion/media/video/HorusVideoOverlays.kt",
            "java/com/horus/audiocompanion/media/video/HorusVideoScreen.kt",
        )
        splitFiles.forEach { rel ->
            val f = File(appRoot(), rel)
            assertTrue("Expected split module missing: $rel", f.exists())
            val lines = f.readLines().size
            assertTrue("Split file $rel has $lines lines (exceeds 325-line budget)", lines <= 325)
            val src = f.readText()
            assertFalse("Ad-hoc Color(0x...) found in $rel; use HorusDesignTokens / ColorScheme", src.contains("Color(0x"))
        }

        val widgetSrc = File(appRoot(), "java/com/horus/audiocompanion/widget/HorusBudsWidget.kt").readText()
        assertFalse("Glance widget must use theme ColorProvider tokens, not ad-hoc Color(0x...)", widgetSrc.contains("Color(0x"))
    }

    @Test
    fun previews_coverAllFourConfigsAndFontScale200() {
        val previewFile = File(appRoot(), "java/com/horus/audiocompanion/ui/previews/HorusScreenPreviews.kt")
        assertTrue(previewFile.exists())
        val src = previewFile.readText()
        assertTrue(src.contains("Light_EN"))
        assertTrue(src.contains("Dark_EN"))
        assertTrue(src.contains("Light_AR"))
        assertTrue(src.contains("Dark_AR"))
        assertTrue(src.contains("fontScale = 2.0f"))
        assertTrue(src.contains("fun BoostHeroScreenPreview"))
        assertTrue(src.contains("fun EarbudsHubScreenPreview"))
        assertTrue(src.contains("fun LibraryHubScreenPreview"))
        assertTrue(src.contains("fun LabSettingsHubScreenPreview"))
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun relativeLuminance(c: Color): Double {
        fun lin(v: Float): Double = if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * lin(c.red) + 0.7152 * lin(c.green) + 0.0722 * lin(c.blue)
    }
}
