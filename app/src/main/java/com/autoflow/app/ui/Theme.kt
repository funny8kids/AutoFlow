package com.autoflow.app.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/** 品牌色板：深空蓝底 + 电光紫 + 薄荷青。 */
object Brand {
    val Primary = Color(0xFF6C7CFF)
    val Secondary = Color(0xFF33E1C4)
    val Tertiary = Color(0xFFFFB86B)
    val Danger = Color(0xFFFF6B81)

    val DarkBg = Color(0xFF080C18)
    val DarkSurface = Color(0xFF101627)
    val DarkSurfaceHigh = Color(0xFF182036)
    val DarkOutline = Color(0xFF2A3450)
    val OnDark = Color(0xFFECEEFA)
    val OnDarkMuted = Color(0xFF9AA5C4)

    val LightBg = Color(0xFFF5F6FC)
    val LightSurface = Color(0xFFFFFFFF)
    val OnLight = Color(0xFF11142A)
    val OnLightMuted = Color(0xFF5C6380)

    val accents = listOf(
        Primary,
        Secondary,
        Tertiary,
        Danger,
        Color(0xFFB57BFF),
        Color(0xFF4FC3F7),
    )
}

private val DarkScheme = darkColorScheme(
    primary = Brand.Primary,
    onPrimary = Color(0xFF070B18),
    primaryContainer = Color(0xFF2B3577),
    onPrimaryContainer = Color(0xFFE0E3FF),
    inversePrimary = Color(0xFF4C5AE0),
    secondary = Brand.Secondary,
    onSecondary = Color(0xFF04231D),
    secondaryContainer = Color(0xFF0E4A3E),
    onSecondaryContainer = Color(0xFFB8F5E8),
    tertiary = Brand.Tertiary,
    onTertiary = Color(0xFF2E1800),
    tertiaryContainer = Color(0xFF5A3A16),
    onTertiaryContainer = Color(0xFFFFE0BD),
    background = Brand.DarkBg,
    onBackground = Brand.OnDark,
    surface = Brand.DarkSurface,
    onSurface = Brand.OnDark,
    surfaceVariant = Brand.DarkSurfaceHigh,
    onSurfaceVariant = Brand.OnDarkMuted,
    surfaceTint = Brand.Primary,
    inverseSurface = Color(0xFFECEEFA),
    inverseOnSurface = Color(0xFF1A2035),
    error = Brand.Danger,
    onError = Color(0xFF2B0710),
    errorContainer = Color(0xFF4A1B27),
    onErrorContainer = Color(0xFFFFD9DF),
    outline = Brand.DarkOutline,
    outlineVariant = Color(0xFF202A42),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF222B44),
    surfaceDim = Color(0xFF070B15),
    surfaceContainerLowest = Color(0xFF060913),
    surfaceContainerLow = Color(0xFF0C1120),
    surfaceContainer = Brand.DarkSurface,
    surfaceContainerHigh = Brand.DarkSurfaceHigh,
    surfaceContainerHighest = Color(0xFF202A42),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF4C5AE0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E3FF),
    onPrimaryContainer = Color(0xFF11164A),
    inversePrimary = Brand.Primary,
    secondary = Color(0xFF00897B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFC9F3EB),
    onSecondaryContainer = Color(0xFF03332D),
    tertiary = Color(0xFFC77612),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE5C4),
    onTertiaryContainer = Color(0xFF3F2200),
    background = Brand.LightBg,
    onBackground = Brand.OnLight,
    surface = Brand.LightSurface,
    onSurface = Brand.OnLight,
    surfaceVariant = Color(0xFFECEEF7),
    onSurfaceVariant = Brand.OnLightMuted,
    surfaceTint = Color(0xFF4C5AE0),
    inverseSurface = Color(0xFF23283D),
    inverseOnSurface = Color(0xFFF2F3FA),
    error = Color(0xFFD33A4E),
    onError = Color.White,
    errorContainer = Color(0xFFFFDDE2),
    onErrorContainer = Color(0xFF4A0714),
    outline = Color(0xFFD3D7E6),
    outlineVariant = Color(0xFFE6E8F2),
    scrim = Color(0xFF000000),
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFE7E9F2),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFAFBFE),
    surfaceContainer = Color(0xFFF2F4FA),
    surfaceContainerHigh = Color(0xFFECEEF6),
    surfaceContainerHighest = Color(0xFFE6E9F2),
)

private val AppTypography = Typography(
    displaySmall = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp),
    headlineLarge = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
    headlineMedium = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    headlineSmall = TextStyle(fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 23.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

@Composable
fun AutoFlowTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val dark = when (ThemeSettings.darkMode) {
        "on" -> true
        "off" -> false
        else -> darkTheme
    }
    val scheme = if (dark) {
        if (ThemeSettings.amoled) {
            DarkScheme.copy(
                background = Color.Black,
                surface = Color(0xFF090909),
                surfaceContainerLowest = Color.Black,
                surfaceContainerLow = Color(0xFF070707),
                surfaceContainer = Color(0xFF0D0D0D),
                surfaceContainerHigh = Color(0xFF151515),
                surfaceContainerHighest = Color(0xFF1C1C1C),
            )
        } else DarkScheme
    } else LightScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }

    MaterialTheme(
        colorScheme = scheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}
