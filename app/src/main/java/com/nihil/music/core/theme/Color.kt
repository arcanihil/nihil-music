package com.nihil.music.core.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.nihil.music.core.settings.AppTheme

data class AppColorPalette(
    val voidObsidian: Color,
    val midnightIndigo: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val glassFill: Color,
    val glassBorder: Color,
    val glassBorderSubtle: Color,
    val primary: Color,
    val primaryGlow: Color,
    val primaryDeep: Color,
    val secondary: Color,
    val secondarySoft: Color,
    val tertiary: Color,
    val tertiaryBright: Color,
    val roseNebula: Color,
    val starlightWhite: Color,
    val mistLavender: Color,
    val duskSlate: Color,
    val bottomBarBg: Color,
    val miniPlayerBg: Color,
)

val NihilPalette = AppColorPalette(
    voidObsidian = Color(0xFF070D0E),
    midnightIndigo = Color(0xFF0C1618),
    surface = Color(0xFF111F22),
    surfaceElevated = Color(0xFF172A2E),
    glassFill = Color(0xD9101D20),
    glassBorder = Color(0x332BA8A0),
    glassBorderSubtle = Color(0x16FFFFFF),
    primary = Color(0xFF147D7B),
    primaryGlow = Color(0xFF2AB3AB),
    primaryDeep = Color(0xFF0C4F4E),
    secondary = Color(0xFF4FD1C5),
    secondarySoft = Color(0xFF99E6DC),
    tertiary = Color(0xFFD9C08C),
    tertiaryBright = Color(0xFFEEDCB5),
    roseNebula = Color(0xFF68C3BA),
    starlightWhite = Color(0xFFEAF4F3),
    mistLavender = Color(0xFF9EB5B3),
    duskSlate = Color(0xFF607A79),
    bottomBarBg = Color(0xFF0A1315),
    miniPlayerBg = Color(0xFF0D181B),
)

val PrimaryPalette = AppColorPalette(
    voidObsidian = Color(0xFF040207),
    midnightIndigo = Color(0xFF0F061D),
    surface = Color(0xFF160B2A),
    surfaceElevated = Color(0xFF22123E),
    glassFill = Color(0xD9130923),
    glassBorder = Color(0x449B5CFF),
    glassBorderSubtle = Color(0x1AFFFFFF),
    primary = Color(0xFF7B2FF7),
    primaryGlow = Color(0xFFA86BFF),
    primaryDeep = Color(0xFF3A1078),
    secondary = Color(0xFFC084FC),
    secondarySoft = Color(0xFFE3C8FF),
    tertiary = Color(0xFFD4A5FF),
    tertiaryBright = Color(0xFFEFDCFF),
    roseNebula = Color(0xFFB56CFF),
    starlightWhite = Color(0xFFF3ECFF),
    mistLavender = Color(0xFFB49ACE),
    duskSlate = Color(0xFF6F578E),
    bottomBarBg = Color(0xFF080310),
    miniPlayerBg = Color(0xFF110720),
)

fun paletteFor(theme: AppTheme): AppColorPalette = when (theme) {
    AppTheme.NIHIL -> NihilPalette
    AppTheme.PRIMARY -> PrimaryPalette
}

// Snapshot-backed active palette so every Composable updates live when the user switches theme.
var activeAppTheme: AppTheme by mutableStateOf(AppTheme.NIHIL)
var activeAppPalette: AppColorPalette by mutableStateOf(NihilPalette)

// Dynamic semantic tokens used across all screens
val VoidObsidian: Color get() = activeAppPalette.voidObsidian
val MidnightIndigo: Color get() = activeAppPalette.midnightIndigo
val ArcaneSurface: Color get() = activeAppPalette.surface
val ArcaneSurfaceElevated: Color get() = activeAppPalette.surfaceElevated
val ArcaneGlassFill: Color get() = activeAppPalette.glassFill
val ArcaneGlassBorder: Color get() = activeAppPalette.glassBorder
val ArcaneGlassBorderSubtle: Color get() = activeAppPalette.glassBorderSubtle

val ArcaneAmethyst: Color get() = activeAppPalette.primary
val ArcaneAmethystGlow: Color get() = activeAppPalette.primaryGlow
val ArcaneAmethystDeep: Color get() = activeAppPalette.primaryDeep
val AstralCyan: Color get() = activeAppPalette.secondary
val AstralCyanSoft: Color get() = activeAppPalette.secondarySoft
val CelestialGold: Color get() = activeAppPalette.tertiary
val CelestialGoldBright: Color get() = activeAppPalette.tertiaryBright
val RoseNebula: Color get() = activeAppPalette.roseNebula
val EmeraldRune = Color(0xFF34D399)
val CrimsonAlert = Color(0xFFF2747E)

val StarlightWhite: Color get() = activeAppPalette.starlightWhite
val MistLavender: Color get() = activeAppPalette.mistLavender
val DuskSlate: Color get() = activeAppPalette.duskSlate
val BottomBarBackground: Color get() = activeAppPalette.bottomBarBg
val MiniPlayerBackground: Color get() = activeAppPalette.miniPlayerBg
