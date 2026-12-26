package com.nexo.ai4k.core.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.nexo.ai4k.core.model.ThemeMode

@Immutable
data class NexoExtendedColors(
    val primaryStart: Color,
    val primaryEnd: Color,
    val outlineActive: Color,
    val outlineSubtle: Color,
    val surfaceElevated: Color,
    val success: Color,
    val danger: Color,
    val sloganGold: Color,
    val isDark: Boolean,
) {
    val primaryGradient: Brush
        get() = Brush.horizontalGradient(listOf(primaryStart, primaryEnd))
}

private val DarkExtended = NexoExtendedColors(
    primaryStart = NexoColors.PrimaryStart,
    primaryEnd = NexoColors.PrimaryEnd,
    outlineActive = NexoColors.OutlineActive,
    outlineSubtle = NexoColors.OutlineSubtleDark,
    surfaceElevated = NexoColors.SurfaceElevatedDark,
    success = NexoColors.Success,
    danger = NexoColors.Danger,
    sloganGold = NexoColors.SloganGold,
    isDark = true,
)

private val LightExtended = NexoExtendedColors(
    primaryStart = NexoColors.PrimaryStart,
    primaryEnd = NexoColors.PrimaryEnd,
    outlineActive = NexoColors.OutlineActive,
    outlineSubtle = NexoColors.OutlineSubtleLight,
    surfaceElevated = NexoColors.SurfaceElevatedLight,
    success = NexoColors.Success,
    danger = NexoColors.Danger,
    sloganGold = NexoColors.SloganGoldLight,
    isDark = false,
)

val LocalNexoColors = staticCompositionLocalOf { DarkExtended }

private val NexoDarkScheme = darkColorScheme(
    primary = NexoColors.PrimaryStart,
    onPrimary = Color.White,
    secondary = NexoColors.PrimaryEnd,
    onSecondary = Color.White,
    tertiary = NexoColors.OutlineActive,
    background = NexoColors.BackgroundDark,
    onBackground = NexoColors.TextPrimaryDark,
    surface = NexoColors.SurfaceDark,
    onSurface = NexoColors.TextPrimaryDark,
    surfaceVariant = NexoColors.SurfaceElevatedDark,
    onSurfaceVariant = NexoColors.TextSecondaryDark,
    outline = NexoColors.OutlineSubtleDark,
    outlineVariant = NexoColors.OutlineActive,
    error = NexoColors.Danger,
    onError = Color.White,
)

private val NexoLightScheme = lightColorScheme(
    primary = NexoColors.PrimaryStart,
    onPrimary = Color.White,
    secondary = NexoColors.PrimaryEnd,
    onSecondary = Color.White,
    tertiary = NexoColors.OutlineActive,
    background = NexoColors.BackgroundLight,
    onBackground = NexoColors.TextPrimaryLight,
    surface = NexoColors.SurfaceLight,
    onSurface = NexoColors.TextPrimaryLight,
    surfaceVariant = NexoColors.SurfaceElevatedLight,
    onSurfaceVariant = NexoColors.TextSecondaryLight,
    outline = NexoColors.OutlineSubtleLight,
    outlineVariant = NexoColors.OutlineActive,
    error = NexoColors.Danger,
    onError = Color.White,
)

val NexoShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
)

@Composable
fun Nexo4KTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit,
) {
    val useDark = when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme = if (useDark) NexoDarkScheme else NexoLightScheme
    val extended = if (useDark) DarkExtended else LightExtended

    CompositionLocalProvider(LocalNexoColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = NexoTypography,
            shapes = NexoShapes,
            content = content,
        )
    }
}

object NexoTheme {
    val extended: NexoExtendedColors
        @Composable get() = LocalNexoColors.current
}
