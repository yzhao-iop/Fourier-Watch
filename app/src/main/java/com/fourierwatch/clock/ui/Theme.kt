package com.fourierwatch.clock.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** The app is the control panel for the plotting sheet: paper, ink, one signal. */
data class FourierColors(
    val background: Color,
    val surface: Color,
    val ink: Color,
    val inkMuted: Color,
    val rule: Color,
    val signal: Color,
    val success: Color,
    val warning: Color,
)

private val Paper = FourierColors(
    background = Color(0xFFF1F4EF),
    surface = Color(0xFFF9FAF7),
    ink = Color(0xFF18211D),
    inkMuted = Color(0xFF64716A),
    rule = Color(0xFFD8DED7),
    signal = Color(0xFFC2410C),
    success = Color(0xFF2F6B4F),
    warning = Color(0xFF9A5B12),
)

private val Night = FourierColors(
    background = Color(0xFF0A0F14),
    surface = Color(0xFF101820),
    ink = Color(0xFFE9EFF4),
    inkMuted = Color(0xFF7E8C99),
    rule = Color(0xFF26323D),
    signal = Color(0xFFFF8A5B),
    success = Color(0xFF7BE0C3),
    warning = Color(0xFFFFC078),
)

val LocalFourierColors = staticCompositionLocalOf { Paper }

val FourierTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 40.sp,
        lineHeight = 46.sp,
        letterSpacing = (-0.6).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 22.sp,
        lineHeight = 30.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 22.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 12.sp,
        lineHeight = 19.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        letterSpacing = 0.3.sp,
    ),
)

@Composable
fun FourierTheme(dark: Boolean, content: @Composable () -> Unit) {
    val colors = if (dark) Night else Paper
    val scheme = if (dark) {
        darkColorScheme(
            primary = colors.signal,
            onPrimary = Color(0xFF1A0F0A),
            secondary = colors.ink,
            onSecondary = colors.background,
            background = colors.background,
            onBackground = colors.ink,
            surface = colors.surface,
            onSurface = colors.ink,
            surfaceVariant = colors.surface,
            onSurfaceVariant = colors.inkMuted,
            outline = colors.rule,
            error = colors.signal,
        )
    } else {
        lightColorScheme(
            primary = colors.signal,
            onPrimary = Color.White,
            secondary = colors.ink,
            onSecondary = colors.background,
            background = colors.background,
            onBackground = colors.ink,
            surface = colors.surface,
            onSurface = colors.ink,
            surfaceVariant = colors.surface,
            onSurfaceVariant = colors.inkMuted,
            outline = colors.rule,
            error = colors.signal,
        )
    }
    CompositionLocalProvider(LocalFourierColors provides colors) {
        MaterialTheme(colorScheme = scheme, typography = FourierTypography, content = content)
    }
}
