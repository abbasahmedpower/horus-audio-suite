package com.horus.audiocompanion.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val HorusDarkScheme = darkColorScheme(
    primary              = DarkColors.Primary,
    onPrimary            = DarkColors.OnPrimary,
    primaryContainer     = DarkColors.PrimaryContainer,
    onPrimaryContainer   = DarkColors.OnPrimaryContainer,
    secondary            = DarkColors.Secondary,
    onSecondary          = DarkColors.OnSecondary,
    secondaryContainer   = DarkColors.SecondaryContainer,
    onSecondaryContainer = DarkColors.OnSecondaryContainer,
    tertiary             = DarkColors.Tertiary,
    onTertiary           = DarkColors.OnTertiary,
    background           = DarkColors.Background,
    onBackground         = DarkColors.OnBackground,
    surface              = DarkColors.Surface,
    onSurface            = DarkColors.OnSurface,
    surfaceVariant       = DarkColors.SurfaceVariant,
    onSurfaceVariant     = DarkColors.OnSurfaceVariant,
    outline              = DarkColors.Outline,
    outlineVariant       = DarkColors.OutlineVariant,
    error                = DarkColors.Error,
    onError              = DarkColors.OnError,
    errorContainer       = DarkColors.ErrorContainer,
    onErrorContainer     = DarkColors.OnErrorContainer,
)

private val HorusLightScheme = lightColorScheme(
    primary              = LightColors.Primary,
    onPrimary            = LightColors.OnPrimary,
    primaryContainer     = LightColors.PrimaryContainer,
    onPrimaryContainer   = LightColors.OnPrimaryContainer,
    secondary            = LightColors.Secondary,
    onSecondary          = LightColors.OnSecondary,
    secondaryContainer   = LightColors.SecondaryContainer,
    onSecondaryContainer = LightColors.OnSecondaryContainer,
    tertiary             = LightColors.Tertiary,
    onTertiary           = LightColors.OnTertiary,
    background           = LightColors.Background,
    onBackground         = LightColors.OnBackground,
    surface              = LightColors.Surface,
    onSurface            = LightColors.OnSurface,
    surfaceVariant       = LightColors.SurfaceVariant,
    onSurfaceVariant     = LightColors.OnSurfaceVariant,
    outline              = LightColors.Outline,
    error                = LightColors.Error,
    onError              = LightColors.OnError,
)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Composable
fun HorusAudioTheme(themeMode: ThemeMode = ThemeMode.DARK, content: @Composable () -> Unit) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK   -> true
        ThemeMode.LIGHT  -> false
    }
    MaterialTheme(
        colorScheme = if (darkTheme) HorusDarkScheme else HorusLightScheme,
        typography  = horusTypography(),
        content     = content,
    )
}
