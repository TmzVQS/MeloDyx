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
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import app.melo.data.ThemeMode

/** Couleurs propres à Mélo, en plus du schéma Material : fond gris clair (noir en sombre), cartes blanches sans contour. */
@Immutable
data class MeloColors(
    val accent: Color,
    val onAccent: Color,
    val background: Color,
    val surface: Color,        // cartes et boutons clairs
    val fill: Color,           // gris : champs, sélecteurs, pochettes vides, pistes des barres
    val separator: Color,
    val text: Color,
    val textSecondary: Color,
    val iconMuted: Color,
    val isDark: Boolean,
)

private val Dark = MeloColors(
    accent = Color(0xFFFF6B81),
    onAccent = Color(0xFF1A0A0E),
    background = Color.Black,
    surface = Color(0xFF1C1C1E),
    fill = Color(0xFF2C2C2E),
    separator = Color(0x5C787880),
    text = Color.White,
    textSecondary = Color(0xFFAEAEB6),
    iconMuted = Color(0xFF8E8E96),
    isDark = true,
)

private val Light = MeloColors(
    accent = Color(0xFFC4263F),   // contraste ≥ 4,5:1, même sur le fond gris et les boutons teintés
    onAccent = Color.White,
    background = Color(0xFFF2F2F7),
    surface = Color.White,
    fill = Color(0xFFE5E5EA),
    separator = Color(0x2B3C3C43),
    text = Color.Black,
    textSecondary = Color(0xFF64646B),
    iconMuted = Color(0xFF85858B),
    isDark = false,
)

val LocalMelo = staticCompositionLocalOf { Dark }

private fun MeloColors.toMaterial(): ColorScheme =
    if (isDark) darkColorScheme(
        primary = accent, onPrimary = onAccent, background = background, onBackground = text,
        surface = background, onSurface = text, surfaceVariant = Color(0xFF3A3A3C), onSurfaceVariant = textSecondary,
        surfaceContainerLowest = surface, surfaceContainerLow = Color(0xFF232326), surfaceContainer = Color(0xFF2A2A2D),
        surfaceContainerHigh = fill, surfaceContainerHighest = Color(0xFF3F3F43), surfaceTint = Color.Transparent,
        outline = Color(0xFF7C7C82), outlineVariant = separator, error = Color(0xFFFF7A73), onError = Color(0xFF3A0604),
    ) else lightColorScheme(
        primary = accent, onPrimary = onAccent, background = background, onBackground = text,
        surface = background, onSurface = text, surfaceVariant = fill, onSurfaceVariant = textSecondary,
        surfaceContainerLowest = surface, surfaceContainerLow = Color(0xFFF7F7FA), surfaceContainer = Color(0xFFECECF1),
        surfaceContainerHigh = Color(0xFFEAEAEF), surfaceContainerHighest = Color(0xFFDDDDE3), surfaceTint = Color.Transparent,
        outline = Color(0xFF8A8A90), outlineVariant = separator, error = Color(0xFFC6001A), onError = Color.White,
    )

private val MeloType = Typography(
    displaySmall = TextStyle(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.025).em),
    headlineSmall = TextStyle(fontSize = 21.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 1.32.em, fontWeight = FontWeight.Medium, letterSpacing = (-0.01).em),
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 1.32.em, letterSpacing = (-0.012).em),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 1.32.em, letterSpacing = (-0.01).em),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 17.sp, lineHeight = 1.32.em, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.012).em),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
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
    androidx.compose.runtime.CompositionLocalProvider(LocalMelo provides colors, androidx.compose.material3.LocalContentColor provides colors.text) {
        MaterialTheme(colorScheme = colors.toMaterial(), typography = MeloType, content = content)
    }
}

object Melo {
    val colors: MeloColors @Composable get() = LocalMelo.current
}
