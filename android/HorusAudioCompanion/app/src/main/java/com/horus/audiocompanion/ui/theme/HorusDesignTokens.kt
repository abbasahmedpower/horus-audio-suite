package com.horus.audiocompanion.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * HORUS Audio Design System Tokens (Google Stitch specification):
 * Strict 4dp baseline grid, >= 48dp accessible touch targets, zero sharp corners.
 */
object HorusDesignTokens {
    // Spacing scale (4dp grid)
    val SpaceXs = 4.dp
    val SpaceSm = 8.dp
    val SpaceMd = 12.dp
    val SpaceLg = 16.dp
    val SpaceXl = 20.dp
    val Space2xl = 24.dp
    val Space3xl = 32.dp
    val PageMargin = 20.dp
    val SectionGap = 24.dp

    // Squircle radii (zero sharp corners anywhere)
    val RadiusChip = 12.dp
    val RadiusButton = 16.dp
    val RadiusTile = 20.dp
    val RadiusArt = 24.dp
    val RadiusCard = 28.dp
    val RadiusSheet = 32.dp
    val RadiusPill = 999.dp

    // Accessibility & switch geometry
    val MinTouchTarget = 48.dp
    val SwitchWidth = 52.dp
    val SwitchHeight = 32.dp
    val SwitchThumbSize = 26.dp
    val SwitchThumbOffOffset = 3.dp
    val SwitchThumbOnOffset = 23.dp

    // Elevation hierarchy (tonal surface first, soft ambient shadows only for floating chrome)
    val ElevationFlat = 0.dp
    val ElevationCard = 2.dp
    val ElevationFloating = 6.dp

    // Motion timings (ms) aligned with Stitch spec
    const val MotionSwitchThumbMs = 200
    const val MotionSwitchTrackMs = 180
    const val MotionSurfaceEnterMs = 240
    const val MotionSurfaceExitMs = 160
}

val HorusShapes = Shapes(
    extraSmall = RoundedCornerShape(HorusDesignTokens.RadiusChip),
    small = RoundedCornerShape(HorusDesignTokens.RadiusButton),
    medium = RoundedCornerShape(HorusDesignTokens.RadiusTile),
    large = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    extraLarge = RoundedCornerShape(HorusDesignTokens.RadiusSheet),
)
