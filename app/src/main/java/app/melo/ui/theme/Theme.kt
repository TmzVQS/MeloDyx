package app.melo.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import app.melo.data.ThemeMode

/** Couleurs propres à Mélo, en plus du schéma Material. */
@Immutable
data class MeloColors(
    val accent: Color,
    val onAccent: Color,
    val background: Color,
    val surface: Color,        // champs, boutons secondaires
    val elevated: Color,       // mini-lecteur
    val separator: Color,
    val text: Color,
    val textSecondary: Color,
    val iconMuted: Color,
    val isDark: Boolean,
)

private val Dark = MeloColors(
    accent = Color(0xFFFF6B81),
    onAccent = Color(0xFF1A0A0E),
    background = Color(0xFF0B0B0F),
    surface = Color(0xFF1E1E25),
    elevated = Color(0xFF26262E),
    separator = Color(0xFF26262D),
    text = Color(0xFFF5F5F7),
    textSecondary = Color(0xFFA1A1AA),
    iconMuted = Color(0xFF8E8E98),
    isDark = true,
)

private val Light = MeloColors(
    accent = Color(0xFFD6304F),   // contraste ≥ 4,5:1 sur fond blanc
    onAccent = Color(0xFFFFFFFF),
    background = Color(0xFFFFFFFF),
    surface = Color(0xFFF0F0F3),
    elevated = Color(0xFFF7F7F9),
    separator = Color(0xFFE3E3E8),
    text = Color(0xFF111114),
    textSecondary = Color(0xFF6B6B74),
    iconMuted = Color(0xFF8A8A93),
    isDark = false,
)

val LocalMelo = staticCompositionLocalOf { Dark }

private fun MeloColors.toMaterial(): ColorScheme =
    if (isDark) darkColorScheme(
        primary = accent, onPrimary = onAccent, background = background, onBackground = text,
        surface = background, onSurface = text, surfaceVariant = surface, onSurfaceVariant = textSecondary,
        outline = separator, surfaceContainer = elevated, surfaceContainerHigh = elevated,
    ) else lightColorScheme(
        primary = accent, onPrimary = onAccent, background = background, onBackground = text,
        surface = background, onSurface = text, surfaceVariant = surface, onSurfaceVariant = textSecondary,
        outline = separator, surfaceContainer = elevated, surfaceContainerHigh = elevated,
    )

private val MeloType = Typography(
    displaySmall = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.8).sp),
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 17.sp),
    bodyMedium = TextStyle(fontSize = 15.sp),
    bodySmall = TextStyle(fontSize = 13.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun MeloTheme(mode: ThemeMode, dynamic: Boolean = false, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val base = if (dark) Dark else Light
    // Couleurs du fond d'écran (Android 12+) : seule la couleur d'accent change, les fonds restent neutres
    val context = androidx.compose.ui.platform.LocalContext.current
    val colors = if (dynamic && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        val scheme = if (dark) androidx.compose.material3.dynamicDarkColorScheme(context) else androidx.compose.material3.dynamicLightColorScheme(context)
        base.copy(accent = scheme.primary, onAccent = scheme.onPrimary)
    } else base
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
    androidx.compose.runtime.CompositionLocalProvider(LocalMelo provides colors) {
        MaterialTheme(colorScheme = colors.toMaterial(), typography = MeloType, content = content)
    }
}

object Melo {
    val colors: MeloColors @Composable get() = LocalMelo.current
}
