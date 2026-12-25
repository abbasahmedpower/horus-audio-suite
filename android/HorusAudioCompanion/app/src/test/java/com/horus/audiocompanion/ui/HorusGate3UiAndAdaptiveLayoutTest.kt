package com.horus.audiocompanion.ui

import com.horus.audiocompanion.bluetooth.EarbudsCatalogEntry
import com.horus.audiocompanion.bluetooth.EarbudsIdentityResolver
import com.horus.audiocompanion.multipoint.MultipointUiState
import com.horus.audiocompanion.service.OemBatteryGuidance
import com.horus.audiocompanion.service.OemBatteryProfile
import com.horus.audiocompanion.ui.theme.HorusAdaptiveLayout
import com.horus.audiocompanion.ui.theme.HorusFoldOcclusion
import com.horus.audiocompanion.ui.theme.HorusFoldOrientation
import com.horus.audiocompanion.ui.theme.HorusFoldPosture
import com.horus.audiocompanion.ui.theme.HorusFoldingFeatureSnapshot
import com.horus.audiocompanion.ui.theme.HorusNavigationChrome
import com.horus.audiocompanion.ui.theme.HorusWindowHeightClass
import com.horus.audiocompanion.ui.theme.HorusWindowSizeClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HorusGate3UiAndAdaptiveLayoutTest {

    private fun appRoot(): File {
        val candidates = listOf(File("src/main"), File("app/src/main"))
        return candidates.first { it.exists() }
    }

    @Test
    fun adaptiveLayout_coversCoverPhoneMediumExpandedLandscapeAndSeparatingHinge() {
        val cover320 = HorusAdaptiveLayout.compute(widthDp = 320, heightDp = 740)
        assertEquals(HorusWindowSizeClass.PHONE_COMPACT, cover320.sizeClass)
        assertTrue(cover320.isCompactCover)
        assertEquals(HorusNavigationChrome.BOTTOM_BAR, cover320.navigationChrome)
        assertFalse(cover320.useListDetailLayout)

        val phone393 = HorusAdaptiveLayout.compute(widthDp = 393, heightDp = 852)
        assertEquals(HorusWindowSizeClass.PHONE_COMPACT, phone393.sizeClass)
        assertFalse(phone393.isCompactCover)
        assertEquals(HorusNavigationChrome.BOTTOM_BAR, phone393.navigationChrome)

        val medium600 = HorusAdaptiveLayout.compute(widthDp = 600, heightDp = 960)
        assertEquals(HorusWindowSizeClass.TABLET_MEDIUM, medium600.sizeClass)
        assertEquals(HorusNavigationChrome.NAVIGATION_RAIL, medium600.navigationChrome)
        assertTrue(medium600.useListDetailLayout)

        val medium768 = HorusAdaptiveLayout.compute(widthDp = 768, heightDp = 1024)
        assertEquals(HorusWindowSizeClass.TABLET_MEDIUM, medium768.sizeClass)
        assertEquals(HorusNavigationChrome.NAVIGATION_RAIL, medium768.navigationChrome)
        assertTrue(medium768.useListDetailLayout)

        val expanded840 = HorusAdaptiveLayout.compute(widthDp = 840, heightDp = 900)
        assertEquals(HorusWindowSizeClass.FOLDABLE_UNFOLDED, expanded840.sizeClass)
        assertEquals(HorusNavigationChrome.NAVIGATION_RAIL, expanded840.navigationChrome)
        assertTrue(expanded840.useListDetailLayout)

        val landscape840x393 = HorusAdaptiveLayout.compute(widthDp = 840, heightDp = 393)
        assertEquals(HorusWindowHeightClass.COMPACT_SHORT, landscape840x393.heightClass)
        assertTrue(landscape840x393.isCompactHeightLandscape)
        assertFalse("Compact-height landscape must avoid cramped side-by-side list-detail", landscape840x393.useListDetailLayout)

        val separatingHinge = HorusAdaptiveLayout.computeFromFoldingFeature(
            widthDp = 840,
            heightDp = 900,
            feature = HorusFoldingFeatureSnapshot(
                isSeparating = true,
                orientation = HorusFoldOrientation.VERTICAL,
                occlusionType = HorusFoldOcclusion.FULL,
                isHalfOpened = true,
                boundsLeftDp = 404,
                boundsTopDp = 0,
                boundsRightDp = 436,
                boundsBottomDp = 900,
            ),
        )
        assertEquals(HorusFoldPosture.BOOK, separatingHinge.foldPosture)
        assertTrue(separatingHinge.hingeAvoidanceRequired)
        assertTrue("Separating hinge gap must be >= 32dp", separatingHinge.hingeGapDp >= 32)
        assertTrue(separatingHinge.startPaneWeight in 0.45f..0.52f)
    }

    @Test
    fun earbudsIdentity_unmatchedDeviceNeverClaimsConfirmedRedmiAtLowConfidence() {
        val sampleCatalog = listOf(
            EarbudsCatalogEntry(
                modelId = "M2231E1",
                fastPairModelId = "08c750",
                vendorId = "xiaomi",
                sdpVendorId = "0x02B0",
                brand = "Xiaomi",
                displayName = "Redmi Buds 4 Lite",
                exactBtNames = listOf("Redmi Buds 4 Lite", "M2231E1"),
                artworkKey = "redmi_buds_4_lite",
                hasChargingCase = true,
                supportsFastPairBatteryTlv = true,
                supportsHardwareAnc = false,
                sourceUrl = "local_catalog",
                lastVerifiedDate = "2026-01-01",
            ),
        )
        val resolver = EarbudsIdentityResolver(sampleCatalog)
        val resolved = resolver.resolve(
            bluetoothName = "DESKTOP-HNQ4HU5",
            fastPairModelIdHex = null,
            macAddress = "AA:BB:CC:DD:EE:FF",
        )
        assertFalse("Generic PC/speaker name must not be a catalog match", resolved.isCatalogMatch)
        assertTrue("Unmatched confidence must stay < 0.60", resolved.confidenceScore < 0.60f)
        assertFalse(resolved.displayName.contains("Redmi Buds 4 Lite", ignoreCase = true))

        val heroSrc = File(appRoot(), "java/com/horus/audiocompanion/ui/EarbudsBatteryHeroSection.kt").readText()
        assertTrue("EarbudsBatteryHeroSection must gate high confidence >= 80%", heroSrc.contains("confPct >= 80"))
        assertTrue("EarbudsBatteryHeroSection must fall back to generic unidentified label", heroSrc.contains("id_generic_unidentified_bt"))
        assertTrue("EarbudsBatteryHeroSection must use FlowRow for action buttons", heroSrc.contains("FlowRow("))
    }

    @Test
    fun multipointScreen_hasZeroAirPodsPro2MockAndUsesResponsiveFlowRow() {
        val mpScreenSrc = File(appRoot(), "java/com/horus/audiocompanion/ui/MultipointScreen.kt").readText()
        val mpMgrSrc = File(appRoot(), "java/com/horus/audiocompanion/multipoint/MultipointStatusManager.kt").readText()
        assertFalse("MultipointScreen must not contain hardcoded AirPods Pro #2 mock", mpScreenSrc.contains("AirPods Pro #2"))
        assertFalse("MultipointStatusManager must not contain hardcoded AirPods Pro #2 mock", mpMgrSrc.contains("AirPods Pro #2"))
        assertTrue("MultipointScreen must use FlowRow for responsive controls", mpScreenSrc.contains("FlowRow("))
        assertTrue("MultipointScreen must use wrapContentHeight()", mpScreenSrc.contains("wrapContentHeight()"))
        assertTrue("MultipointScreen must show truthful no-secondary-device label", mpScreenSrc.contains("mp_no_secondary_device"))
        assertTrue("Default MultipointUiState has no fabricated peers", MultipointUiState().discoveredPeers.isEmpty())
    }

    @Test
    fun oemBatteryGuidance_supportsCrossBrandProfilesAndVendorNeutralStrings() {
        val expectations = listOf(
            "Samsung" to OemBatteryProfile.SAMSUNG_ONEUI,
            "Google" to OemBatteryProfile.GOOGLE_PIXEL,
            "Xiaomi" to OemBatteryProfile.XIAOMI_HYPEROS_MIUI,
            "OnePlus" to OemBatteryProfile.ONEPLUS_OPPO_REALME,
            "OPPO" to OemBatteryProfile.ONEPLUS_OPPO_REALME,
            "realme" to OemBatteryProfile.ONEPLUS_OPPO_REALME,
            "vivo" to OemBatteryProfile.VIVO_ORIGIN_FUNTOUCH,
            "Honor" to OemBatteryProfile.HONOR_HUAWEI,
            "Nothing" to OemBatteryProfile.GENERIC_ANDROID,
        )
        expectations.forEach { (brand, expectedProfile) ->
            val checklist = OemBatteryGuidance.buildChecklist(brand, ignoringBatteryOptimizations = false)
            assertEquals("Wrong profile for $brand", expectedProfile, checklist.profile)
            assertTrue("EN title missing for $brand", checklist.titleEn.isNotBlank())
            assertTrue("AR title missing for $brand", checklist.titleAr.isNotBlank())
            assertTrue("EN steps missing for $brand", checklist.stepsEn.isNotEmpty())
            assertTrue("AR steps missing for $brand", checklist.stepsAr.isNotEmpty())
        }

        val enXml = File(appRoot(), "res/values/strings.xml").readText()
        val arXml = File(appRoot(), "res/values-ar/strings.xml").readText()
        assertTrue("EN nav_lab_settings should be concise 'Lab'", enXml.contains("""<string name="nav_lab_settings">Lab</string>"""))
        assertTrue("AR nav_lab_settings should be concise 'المختبر'", arXml.contains("""<string name="nav_lab_settings">المختبر</string>"""))
        assertFalse("oem_diag_limiter_toggle_desc EN should be vendor-neutral", enXml.contains("does not alter Xiaomi defaults"))
        assertFalse("oem_diag_limiter_toggle_desc AR should be vendor-neutral", arXml.contains("ولا يغيّر إعدادات Xiaomi"))

        val horusAppSrc = File(appRoot(), "java/com/horus/audiocompanion/ui/HorusApp.kt").readText()
        assertTrue("HorusApp must wire adaptive list-detail into LibraryHubScreen", horusAppSrc.contains("showListDetail = adaptiveSpec.useListDetailLayout"))
        assertTrue("HorusApp must wire hingeGapDp into LibraryHubScreen", horusAppSrc.contains("hingeGapDp = adaptiveSpec.hingeGapDp"))
    }
}
