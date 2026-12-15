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
    secondary = Color(0xFF80CBC4),
    onSecondary = Color(0xFF00201D),
    secondaryContainer = Color(0xFF1F4D49),
    onSecondaryContainer = Color(0xFFA6F2EA),
    tertiary = Color(0xFFEF9A9A),
    onTertiary = Color(0xFF3B0A0A),
    tertiaryContainer = Color(0xFF5C1F1F),
    onTertiaryContainer = Color(0xFFFFDAD6),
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
val sectionPalette = listOf(
    Color(0xFF5C6BC0), Color(0xFF26A69A), Color(0xFFEF6C00), Color(0xFFAB47BC),
    Color(0xFF66BB6A), Color(0xFFEC407A), Color(0xFF29B6F6), Color(0xFF8D6E63),
)

fun sectionColor(name: String): Color = sectionPalette[(name.lowercase().trim().hashCode() and 0x7fffffff) % sectionPalette.size]

/** Material 3 Expressive: expressive motion (spring-based) and the expressive component shapes. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SonaTheme(content: @Composable () -> Unit) {
    MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive(), content = content)
}
