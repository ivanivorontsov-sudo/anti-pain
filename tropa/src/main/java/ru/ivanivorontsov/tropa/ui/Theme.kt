package ru.ivanivorontsov.tropa.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

@Immutable
data class TropaColors(
    val canvas: Color,
    val surface: Color,
    val elevated: Color,
    val border: Color,
    val text: Color,
    val secondary: Color,
    val muted: Color,
    val warning: Color,
    val danger: Color,
    val ok: Color,
    val accent: Color,
    val onAccent: Color,
)

private val DarkTropa = TropaColors(
    canvas = Color(0xFF0D0D0F),
    surface = Color(0xFF18181B),
    elevated = Color(0xFF202024),
    border = Color(0xFF2A2A2F),
    text = Color(0xFFFFFFFF),
    secondary = Color(0xFF9A9AA0),
    muted = Color(0xFF68686F),
    warning = Color(0xFFFFB74D),
    danger = Color(0xFFFF8A80),
    ok = Color(0xFFD6F58A),
    accent = Color(0xFFFFFFFF),
    onAccent = Color(0xFF0D0D0F),
)

private val LightTropa = TropaColors(
    canvas = Color(0xFFF4F4F5),
    surface = Color(0xFFFFFFFF),
    elevated = Color(0xFFF7F7F8),
    border = Color(0xFFE4E4E7),
    text = Color(0xFF0D0D0F),
    secondary = Color(0xFF52525B),
    muted = Color(0xFFA1A1AA),
    warning = Color(0xFFB45309),
    danger = Color(0xFFDC2626),
    ok = Color(0xFF3F6212),
    accent = Color(0xFF0D0D0F),
    onAccent = Color(0xFFFFFFFF),
)

val LocalTropaColors = staticCompositionLocalOf { DarkTropa }

private val Type = Typography(
    headlineLarge = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.6).sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun TropaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) DarkTropa else LightTropa
    val scheme = if (dark) {
        darkColorScheme(
            background = colors.canvas,
            onBackground = colors.text,
            surface = colors.surface,
            onSurface = colors.text,
            surfaceVariant = colors.elevated,
            onSurfaceVariant = colors.secondary,
            primary = colors.accent,
            onPrimary = colors.onAccent,
            outline = colors.border,
            error = colors.danger,
        )
    } else {
        lightColorScheme(
            background = colors.canvas,
            onBackground = colors.text,
            surface = colors.surface,
            onSurface = colors.text,
            surfaceVariant = colors.elevated,
            onSurfaceVariant = colors.secondary,
            primary = colors.accent,
            onPrimary = colors.onAccent,
            outline = colors.border,
            error = colors.danger,
        )
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    CompositionLocalProvider(LocalTropaColors provides colors) {
        MaterialTheme(colorScheme = scheme, typography = Type, content = content)
    }
}
