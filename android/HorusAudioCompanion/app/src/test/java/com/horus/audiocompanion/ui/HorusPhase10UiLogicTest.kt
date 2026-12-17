package com.horus.audiocompanion.ui

import com.horus.audiocompanion.audio.guards.GuardId
import com.horus.audiocompanion.data.HorusSettingsBackupCodec
import com.horus.audiocompanion.data.HorusSettingsSnapshot
import com.horus.audiocompanion.ui.theme.AppLanguage
import com.horus.audiocompanion.ui.theme.HorusAdaptiveLayout
import com.horus.audiocompanion.ui.theme.HorusFoldPosture
import com.horus.audiocompanion.ui.theme.HorusNavigationChrome
import com.horus.audiocompanion.ui.theme.HorusWindowSizeClass
import com.horus.audiocompanion.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusPhase10UiLogicTest {

    @Test
    fun adaptiveLayout_classifiesPhoneTabletFoldableAndDesktopCorrectly() {
        val phone = HorusAdaptiveLayout.compute(widthDp = 390, heightDp = 844)
        assertEquals(HorusWindowSizeClass.PHONE_COMPACT, phone.sizeClass)
        assertEquals(HorusNavigationChrome.BOTTOM_BAR, phone.navigationChrome)
        assertEquals(1, phone.contentColumns)
        assertFalse(phone.showDualPane)

        val tablet = HorusAdaptiveLayout.compute(widthDp = 800, heightDp = 1280)
        assertEquals(HorusWindowSizeClass.TABLET_MEDIUM, tablet.sizeClass)
        assertEquals(HorusNavigationChrome.NAVIGATION_RAIL, tablet.navigationChrome)
        assertEquals(2, tablet.contentColumns)
        assertTrue(tablet.showDualPane)
        assertTrue(tablet.showPersistentMiniPlayer)

        val foldableFlat = HorusAdaptiveLayout.compute(widthDp = 884, heightDp = 1104, foldPosture = HorusFoldPosture.FLAT)
        assertEquals(HorusWindowSizeClass.FOLDABLE_UNFOLDED, foldableFlat.sizeClass)
        assertEquals(HorusNavigationChrome.NAVIGATION_RAIL, foldableFlat.navigationChrome)
        assertEquals(16, foldableFlat.hingeGapDp)

        val foldableBook = HorusAdaptiveLayout.compute(widthDp = 884, heightDp = 1104, foldPosture = HorusFoldPosture.BOOK)
        assertEquals(HorusWindowSizeClass.FOLDABLE_UNFOLDED, foldableBook.sizeClass)
        assertEquals(24, foldableBook.hingeGapDp)
        assertTrue(foldableBook.showDualPane)

        val desktop = HorusAdaptiveLayout.compute(widthDp = 1440, heightDp = 900)
        assertEquals(HorusWindowSizeClass.DESKTOP_EXPANDED, desktop.sizeClass)
        assertEquals(HorusNavigationChrome.PERSISTENT_SIDEBAR, desktop.navigationChrome)
        assertEquals(3, desktop.contentColumns)
        assertEquals(32, desktop.horizontalMarginDp)
        assertTrue(desktop.showDualPane)
    }

    @Test
    fun settingsBackupCodec_roundTripsAndClampsSafely() {
        val original = HorusSettingsSnapshot(
            themeMode = ThemeMode.LIGHT,
            appLanguage = AppLanguage.ARABIC,
            maxBoostLimitDb = 32.0f,
            boostWarningThresholdDb = 18.0f,
            enabledGuards = setOf(GuardId.LIMITER, GuardId.HEARING, GuardId.HONESTY),
        )
        val json = HorusSettingsBackupCodec.exportToJson(original)
        val restored = HorusSettingsBackupCodec.importFromJson(json).getOrThrow()

        assertEquals(ThemeMode.LIGHT, restored.themeMode)
        assertEquals(AppLanguage.ARABIC, restored.appLanguage)
        assertEquals(32.0f, restored.maxBoostLimitDb, 0.01f)
        assertEquals(18.0f, restored.boostWarningThresholdDb, 0.01f)
        assertEquals(original.enabledGuards, restored.enabledGuards)

        val outOfRangeJson = """
            {"schema_version":1,"theme_mode":"DARK","app_language":"ENGLISH","max_boost_limit_db":999,"boost_warning_threshold_db":-5}
        """.trimIndent()
        val clamped = HorusSettingsBackupCodec.importFromJson(outOfRangeJson).getOrThrow()
        assertEquals(120.0f, clamped.maxBoostLimitDb, 0.01f)
        assertEquals(6.0f, clamped.boostWarningThresholdDb, 0.01f)
    }

    @Test
    fun settingsBackupCodec_rejectsMalformedOrUnsupportedSchema() {
        assertTrue(HorusSettingsBackupCodec.importFromJson("not-json").isFailure)
        assertTrue(HorusSettingsBackupCodec.importFromJson("""{"schema_version":99}""").isFailure)
    }

    @Test
    fun ratingPrompt_showsOnlyAfterFiveSessionsAndStopsWhenDismissed() {
        assertFalse(HorusSettingsSnapshot(sessionLaunchCount = 0, ratingPromptDismissed = false).shouldShowRatingPrompt)
        assertFalse(HorusSettingsSnapshot(sessionLaunchCount = 4, ratingPromptDismissed = false).shouldShowRatingPrompt)
        assertTrue(HorusSettingsSnapshot(sessionLaunchCount = 5, ratingPromptDismissed = false).shouldShowRatingPrompt)
        assertTrue(HorusSettingsSnapshot(sessionLaunchCount = 12, ratingPromptDismissed = false).shouldShowRatingPrompt)
        assertFalse(HorusSettingsSnapshot(sessionLaunchCount = 12, ratingPromptDismissed = true).shouldShowRatingPrompt)
    }
}
