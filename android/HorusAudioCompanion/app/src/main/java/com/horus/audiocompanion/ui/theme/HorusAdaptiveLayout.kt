package com.horus.audiocompanion.ui.theme

enum class HorusWindowSizeClass {
    PHONE_COMPACT,      // < 600dp (e.g., 320..599dp)
    TABLET_MEDIUM,      // 600dp..839dp
    FOLDABLE_UNFOLDED,  // 840dp..1199dp or hinge posture
    DESKTOP_EXPANDED,   // >= 1200dp
}

enum class HorusWindowHeightClass {
    COMPACT_SHORT,      // < 480dp
    MEDIUM,             // 480dp..899dp
    EXPANDED,           // >= 900dp
}

enum class HorusFoldPosture {
    FLAT,
    BOOK,
    TABLETOP,
}

enum class HorusFoldOrientation {
    VERTICAL,
    HORIZONTAL,
}

enum class HorusFoldOcclusion {
    NONE,
    FULL,
}

data class HorusFoldingFeatureSnapshot(
    val isSeparating: Boolean = false,
    val orientation: HorusFoldOrientation = HorusFoldOrientation.VERTICAL,
    val occlusionType: HorusFoldOcclusion = HorusFoldOcclusion.NONE,
    val isHalfOpened: Boolean = false,
    val boundsLeftDp: Int = 0,
    val boundsTopDp: Int = 0,
    val boundsRightDp: Int = 0,
    val boundsBottomDp: Int = 0,
) {
    val hingeWidthDp: Int get() = (boundsRightDp - boundsLeftDp).coerceAtLeast(0)
    val hingeHeightDp: Int get() = (boundsBottomDp - boundsTopDp).coerceAtLeast(0)
}

enum class HorusNavigationChrome {
    BOTTOM_BAR,
    NAVIGATION_RAIL,
    PERSISTENT_SIDEBAR,
}

data class HorusAdaptiveLayoutSpec(
    val sizeClass: HorusWindowSizeClass,
    val navigationChrome: HorusNavigationChrome,
    val contentColumns: Int,
    val horizontalMarginDp: Int,
    val showDualPane: Boolean,
    val hingeGapDp: Int,
    val showPersistentMiniPlayer: Boolean,
    val heightClass: HorusWindowHeightClass = HorusWindowHeightClass.MEDIUM,
    val isCompactCover: Boolean = false,
    val isCompactHeightLandscape: Boolean = false,
    val foldPosture: HorusFoldPosture = HorusFoldPosture.FLAT,
    val hingeAvoidanceRequired: Boolean = false,
    val startPaneWeight: Float = 0.5f,
    val useListDetailLayout: Boolean = showDualPane,
)

/**
 * Pure JVM-testable adaptive window & Foldable layout classifier.
 */
object HorusAdaptiveLayout {
    fun compute(
        widthDp: Int,
        heightDp: Int,
        foldPosture: HorusFoldPosture = HorusFoldPosture.FLAT,
    ): HorusAdaptiveLayoutSpec {
        val rawW = widthDp.coerceAtLeast(240)
        val rawH = heightDp.coerceAtLeast(240)
        val isCompactCover = rawW < 360
        val heightClass = when {
            rawH < 480 -> HorusWindowHeightClass.COMPACT_SHORT
            rawH < 900 -> HorusWindowHeightClass.MEDIUM
            else -> HorusWindowHeightClass.EXPANDED
        }
        val isCompactHeightLandscape = heightClass == HorusWindowHeightClass.COMPACT_SHORT && rawW >= 600
        val isHingedFold = foldPosture == HorusFoldPosture.BOOK || foldPosture == HorusFoldPosture.TABLETOP

        val sizeClass = when {
            rawW >= 1200 -> HorusWindowSizeClass.DESKTOP_EXPANDED
            isHingedFold || rawW in 840..1199 -> HorusWindowSizeClass.FOLDABLE_UNFOLDED
            rawW in 600..839 -> HorusWindowSizeClass.TABLET_MEDIUM
            else -> HorusWindowSizeClass.PHONE_COMPACT
        }

        return when (sizeClass) {
            HorusWindowSizeClass.PHONE_COMPACT -> HorusAdaptiveLayoutSpec(
                sizeClass = sizeClass,
                navigationChrome = HorusNavigationChrome.BOTTOM_BAR,
                contentColumns = 1,
                horizontalMarginDp = if (isCompactCover) 10 else 16,
                showDualPane = false,
                hingeGapDp = 0,
                showPersistentMiniPlayer = false,
                heightClass = heightClass,
                isCompactCover = isCompactCover,
                isCompactHeightLandscape = isCompactHeightLandscape,
                foldPosture = foldPosture,
                hingeAvoidanceRequired = false,
                startPaneWeight = 1.0f,
                useListDetailLayout = false,
            )
            HorusWindowSizeClass.TABLET_MEDIUM -> HorusAdaptiveLayoutSpec(
                sizeClass = sizeClass,
                navigationChrome = HorusNavigationChrome.NAVIGATION_RAIL,
                contentColumns = if (isCompactHeightLandscape) 1 else 2,
                horizontalMarginDp = if (isCompactHeightLandscape) 16 else 24,
                showDualPane = !isCompactHeightLandscape,
                hingeGapDp = 16,
                showPersistentMiniPlayer = rawH >= 900,
                heightClass = heightClass,
                isCompactCover = false,
                isCompactHeightLandscape = isCompactHeightLandscape,
                foldPosture = foldPosture,
                hingeAvoidanceRequired = false,
                startPaneWeight = 0.5f,
                useListDetailLayout = !isCompactHeightLandscape,
            )
            HorusWindowSizeClass.FOLDABLE_UNFOLDED -> HorusAdaptiveLayoutSpec(
                sizeClass = sizeClass,
                navigationChrome = HorusNavigationChrome.NAVIGATION_RAIL,
                contentColumns = if (foldPosture == HorusFoldPosture.TABLETOP) 1 else 2,
                horizontalMarginDp = 24,
                showDualPane = foldPosture != HorusFoldPosture.TABLETOP,
                hingeGapDp = if (isHingedFold) 24 else 16,
                showPersistentMiniPlayer = heightClass != HorusWindowHeightClass.COMPACT_SHORT,
                heightClass = heightClass,
                isCompactCover = false,
                isCompactHeightLandscape = isCompactHeightLandscape,
                foldPosture = foldPosture,
                hingeAvoidanceRequired = isHingedFold,
                startPaneWeight = 0.5f,
                useListDetailLayout = foldPosture != HorusFoldPosture.TABLETOP && !isCompactHeightLandscape,
            )
            HorusWindowSizeClass.DESKTOP_EXPANDED -> HorusAdaptiveLayoutSpec(
                sizeClass = sizeClass,
                navigationChrome = HorusNavigationChrome.PERSISTENT_SIDEBAR,
                contentColumns = 3,
                horizontalMarginDp = 32,
                showDualPane = true,
                hingeGapDp = 24,
                showPersistentMiniPlayer = true,
                heightClass = heightClass,
                isCompactCover = false,
                isCompactHeightLandscape = isCompactHeightLandscape,
                foldPosture = foldPosture,
                hingeAvoidanceRequired = isHingedFold,
                startPaneWeight = 0.45f,
                useListDetailLayout = true,
            )
        }
    }

    fun computeFromFoldingFeature(
        widthDp: Int,
        heightDp: Int,
        feature: HorusFoldingFeatureSnapshot?,
    ): HorusAdaptiveLayoutSpec {
        if (feature == null) return compute(widthDp, heightDp, HorusFoldPosture.FLAT)
        val posture = when {
            feature.isHalfOpened && feature.orientation == HorusFoldOrientation.VERTICAL -> HorusFoldPosture.BOOK
            feature.isHalfOpened && feature.orientation == HorusFoldOrientation.HORIZONTAL -> HorusFoldPosture.TABLETOP
            feature.isSeparating && feature.orientation == HorusFoldOrientation.VERTICAL -> HorusFoldPosture.BOOK
            feature.isSeparating && feature.orientation == HorusFoldOrientation.HORIZONTAL -> HorusFoldPosture.TABLETOP
            else -> HorusFoldPosture.FLAT
        }
        val base = compute(widthDp, heightDp, posture)
        val needsAvoidance = feature.isSeparating || feature.occlusionType == HorusFoldOcclusion.FULL
        val safeW = widthDp.coerceAtLeast(240).toFloat()
        val computedStartWeight = if (needsAvoidance && feature.orientation == HorusFoldOrientation.VERTICAL && feature.boundsLeftDp > 0) {
            (feature.boundsLeftDp / safeW).coerceIn(0.32f, 0.68f)
        } else {
            base.startPaneWeight
        }
        val computedGap = when {
            !needsAvoidance -> base.hingeGapDp
            feature.orientation == HorusFoldOrientation.VERTICAL -> feature.hingeWidthDp.coerceAtLeast(24)
            else -> feature.hingeHeightDp.coerceAtLeast(24)
        }
        return base.copy(
            hingeGapDp = computedGap,
            hingeAvoidanceRequired = needsAvoidance,
            startPaneWeight = computedStartWeight,
        )
    }
}
