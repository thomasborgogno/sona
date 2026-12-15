package com.bortho.sona.ui.theme

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Amber = Color(0xFFFFB300)

/**
 * Dark only, pitch black (the app is used in rehearsal rooms and on stage; black also saves battery on OLED).
 * Surfaces are pure black; containers step up in small greys so cards and sheets stay readable.
 */
private val colors = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF1A1200),
    primaryContainer = Color(0xFF4A3500),
    onPrimaryContainer = Color(0xFFFFDFA0),
    inversePrimary = Color(0xFF7A5900),
    // Amber only: secondary and tertiary are softer/deeper ambers instead of other hues (no teal or pink accents).
    secondary = Color(0xFFFFD27A),
    onSecondary = Color(0xFF2A1F00),
    secondaryContainer = Color(0xFF3A2C08),
    onSecondaryContainer = Color(0xFFFFE2A8),
    tertiary = Color(0xFFFFB74D),
    onTertiary = Color(0xFF2E1800),
    tertiaryContainer = Color(0xFF4A2F00),
    onTertiaryContainer = Color(0xFFFFDDB3),
    background = Color.Black,
    onBackground = Color(0xFFECE6DD),
    surface = Color.Black,
    onSurface = Color(0xFFECE6DD),
    surfaceVariant = Color(0xFF26231E),
    onSurfaceVariant = Color(0xFFCFC5B6),
    surfaceDim = Color.Black,
    surfaceBright = Color(0xFF2A2824),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0B0A),
    surfaceContainer = Color(0xFF131312),
    surfaceContainerHigh = Color(0xFF1C1B19),
    surfaceContainerHighest = Color(0xFF262522),
    outline = Color(0xFF8A8174),
    outlineVariant = Color(0xFF3A362F),
    error = Color(0xFFFF6E6E),
)

/** Colours cycled by section name, so equal names (e.g. every "Ritornello") share a colour. */
// Section colours stay in the amber family (lemon to burnt orange, plus a warm grey) so the app keeps a single hue,
// while neighbouring sections are still told apart by lightness.
val sectionPalette = listOf(
    Color(0xFFFFC107), Color(0xFFB8860B), Color(0xFFFFE082), Color(0xFFE65100),
    Color(0xFFFFA000), Color(0xFF8D7B5A), Color(0xFFFFD54F), Color(0xFFC77800),
)

fun sectionColor(name: String): Color = sectionPalette[(name.lowercase().trim().hashCode() and 0x7fffffff) % sectionPalette.size]

/** Material 3 Expressive: expressive motion (spring-based) and the expressive component shapes. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SonaTheme(content: @Composable () -> Unit) {
    MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive(), content = content)
}
