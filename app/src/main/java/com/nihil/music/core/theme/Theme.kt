package com.nihil.music.core.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val NihilDarkColorScheme = darkColorScheme(
    primary = ArcaneAmethyst,
    onPrimary = StarlightWhite,
    primaryContainer = ArcaneAmethystDeep,
    onPrimaryContainer = StarlightWhite,
    secondary = AstralCyan,
    onSecondary = VoidObsidian,
    secondaryContainer = ArcaneSurfaceElevated,
    onSecondaryContainer = AstralCyanSoft,
    tertiary = CelestialGold,
    onTertiary = VoidObsidian,
    background = VoidObsidian,
    onBackground = StarlightWhite,
    surface = MidnightIndigo,
    onSurface = StarlightWhite,
    surfaceVariant = ArcaneSurface,
    onSurfaceVariant = MistLavender,
    outline = ArcaneGlassBorder,
    outlineVariant = ArcaneGlassBorderSubtle,
    error = CrimsonAlert,
    onError = VoidObsidian,
)

@Composable
fun NihilMusicTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NihilDarkColorScheme,
        typography = NihilTypography,
        content = content,
    )
}
