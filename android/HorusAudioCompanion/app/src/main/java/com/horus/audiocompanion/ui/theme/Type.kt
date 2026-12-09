package com.horus.audiocompanion.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Bilingual Arabic/English typography aligned with Google Stitch tokens:
 * - Generous line-height (+10% breathing room for Arabic script).
 * - Tabular numerals (`tnum`) on telemetry/display styles to prevent numeric jitter.
 */
@Composable
fun horusTypography(isArabic: Boolean = false): Typography {
    val font = FontFamily.SansSerif
    val lineBoost = if (isArabic) 1.10f else 1.0f
    return Typography(
        displayLarge = TextStyle(
            fontFamily = font,
            fontWeight = FontWeight.SemiBold,
            fontSize = 32.sp,
            lineHeight = (40f * lineBoost).sp,
            letterSpacing = (-0.5).sp,
            fontFeatureSettings = "tnum",
        ),
        headlineMedium = TextStyle(
            fontFamily = font,
            fontWeight = FontWeight.SemiBold,
            fontSize = 26.sp,
            lineHeight = (34f * lineBoost).sp,
            letterSpacing = (-0.2).sp,
            fontFeatureSettings = "tnum",
        ),
        titleLarge = TextStyle(
            fontFamily = font,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            lineHeight = (28f * lineBoost).sp,
        ),
        titleMedium = TextStyle(
            fontFamily = font,
            fontWeight = FontWeight.Medium,
            fontSize = 17.sp,
            lineHeight = (24f * lineBoost).sp,
        ),
        bodyLarge = TextStyle(
            fontFamily = font,
            fontWeight = FontWeight.Normal,
            fontSize = 16.sp,
            lineHeight = (24f * lineBoost).sp,
        ),
        bodyMedium = TextStyle(
            fontFamily = font,
            fontWeight = FontWeight.Normal,
            fontSize = 14.sp,
            lineHeight = (21f * lineBoost).sp,
        ),
        bodySmall = TextStyle(
            fontFamily = font,
            fontWeight = FontWeight.Normal,
            fontSize = 13.sp,
            lineHeight = (19f * lineBoost).sp,
        ),
        labelLarge = TextStyle(
            fontFamily = font,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            lineHeight = (20f * lineBoost).sp,
            fontFeatureSettings = "tnum",
        ),
        labelMedium = TextStyle(
            fontFamily = font,
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            lineHeight = (18f * lineBoost).sp,
            fontFeatureSettings = "tnum",
        ),
        labelSmall = TextStyle(
            fontFamily = font,
            fontWeight = FontWeight.Medium,
            fontSize = 12.sp,
            lineHeight = (16f * lineBoost).sp,
            fontFeatureSettings = "tnum",
        ),
    )
}
