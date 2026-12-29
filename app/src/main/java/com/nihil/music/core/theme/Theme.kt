package com.nihil.music.core.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import com.nihil.music.core.settings.AppTheme

private fun buildDarkColorScheme(p: AppColorPalette): ColorScheme = darkColorScheme(
    primary = p.primary,
    onPrimary = p.starlightWhite,
    primaryContainer = p.primaryDeep,
    onPrimaryContainer = p.starlightWhite,
    secondary = p.secondary,
    onSecondary = p.voidObsidian,
    secondaryContainer = p.surfaceElevated,
    onSecondaryContainer = p.secondarySoft,
    tertiary = p.tertiary,
    onTertiary = p.voidObsidian,
    background = p.voidObsidian,
    onBackground = p.starlightWhite,
    surface = p.midnightIndigo,
    onSurface = p.starlightWhite,
    surfaceVariant = p.surface,
    onSurfaceVariant = p.mistLavender,
    outline = p.glassBorder,
    outlineVariant = p.glassBorderSubtle,
    error = CrimsonAlert,
    onError = p.voidObsidian,
)

@Composable
fun NihilMusicTheme(
    appTheme: AppTheme = AppTheme.NIHIL,
    content: @Composable () -> Unit,
) {
    val palette = paletteFor(appTheme)
    if (activeAppTheme != appTheme) activeAppTheme = appTheme
    if (activeAppPalette != palette) activeAppPalette = palette

    MaterialTheme(
        colorScheme = buildDarkColorScheme(palette),
        typography = NihilTypography,
        content = content,
    )
}
