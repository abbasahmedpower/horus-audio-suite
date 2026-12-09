package com.horus.audiocompanion.ui.theme

enum class HorusWindowSizeClass {
    PHONE_COMPACT,      // < 600dp (e.g., 390x844)
    TABLET_MEDIUM,      // 600dp..839dp (e.g., 800x1280)
    FOLDABLE_UNFOLDED,  // 840dp..1199dp or hinge posture (e.g., 884x1104)
    DESKTOP_EXPANDED,   // >= 1200dp (e.g., 1440x900)
}

enum class HorusFoldPosture {
    FLAT,
    BOOK,
    TABLETOP,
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
)

/**
 * Pure JVM-testable adaptive layout classifier covering Phone (<600dp), Tablet (800x1280),
 * Foldable (884x1104 + fold posture), and Desktop reference (1440x900).
 */
object HorusAdaptiveLayout {
    fun compute(
        widthDp: Int,
        heightDp: Int,
        foldPosture: HorusFoldPosture = HorusFoldPosture.FLAT,
    ): HorusAdaptiveLayoutSpec {
        val safeW = widthDp.coerceAtLeast(320)
        val isHingedFold = foldPosture == HorusFoldPosture.BOOK || foldPosture == HorusFoldPosture.TABLETOP

        val sizeClass = when {
            safeW >= 1200 -> HorusWindowSizeClass.DESKTOP_EXPANDED
            isHingedFold || safeW in 840..1199 -> HorusWindowSizeClass.FOLDABLE_UNFOLDED
            safeW in 600..839 -> HorusWindowSizeClass.TABLET_MEDIUM
            else -> HorusWindowSizeClass.PHONE_COMPACT
        }

        return when (sizeClass) {
            HorusWindowSizeClass.PHONE_COMPACT -> HorusAdaptiveLayoutSpec(
                sizeClass = sizeClass,
                navigationChrome = HorusNavigationChrome.BOTTOM_BAR,
                contentColumns = 1,
                horizontalMarginDp = 16,
                showDualPane = false,
                hingeGapDp = 0,
                showPersistentMiniPlayer = false,
            )
            HorusWindowSizeClass.TABLET_MEDIUM -> HorusAdaptiveLayoutSpec(
                sizeClass = sizeClass,
                navigationChrome = HorusNavigationChrome.NAVIGATION_RAIL,
                contentColumns = 2,
                horizontalMarginDp = 24,
                showDualPane = true,
                hingeGapDp = 16,
                showPersistentMiniPlayer = heightDp >= 900,
            )
            HorusWindowSizeClass.FOLDABLE_UNFOLDED -> HorusAdaptiveLayoutSpec(
                sizeClass = sizeClass,
                navigationChrome = HorusNavigationChrome.NAVIGATION_RAIL,
                contentColumns = 2,
                horizontalMarginDp = 24,
                showDualPane = true,
                hingeGapDp = if (isHingedFold) 24 else 16,
                showPersistentMiniPlayer = true,
            )
            HorusWindowSizeClass.DESKTOP_EXPANDED -> HorusAdaptiveLayoutSpec(
                sizeClass = sizeClass,
                navigationChrome = HorusNavigationChrome.PERSISTENT_SIDEBAR,
                contentColumns = 3,
                horizontalMarginDp = 32,
                showDualPane = true,
                hingeGapDp = 24,
                showPersistentMiniPlayer = true,
            )
        }
    }
}
