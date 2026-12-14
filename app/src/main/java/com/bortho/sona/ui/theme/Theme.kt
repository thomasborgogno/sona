package com.bortho.sona.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Amber = Color(0xFFFFB300)

/** Dark only: the app is used in rehearsal rooms and on stage. */
private val colors = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF1A1200),
    primaryContainer = Color(0xFF4A3500),
    onPrimaryContainer = Color(0xFFFFDFA0),
    secondary = Color(0xFF80CBC4),
    onSecondary = Color(0xFF00201D),
    secondaryContainer = Color(0xFF1F4D49),
    onSecondaryContainer = Color(0xFFA6F2EA),
    tertiary = Color(0xFFEF9A9A),
    background = Color(0xFF121212),
    surface = Color(0xFF121212),
    surfaceContainer = Color(0xFF1E1E1E),
    surfaceContainerHigh = Color(0xFF262626),
    surfaceContainerHighest = Color(0xFF303030),
    error = Color(0xFFFF6E6E),
)

/** Colours cycled by section name, so equal names (e.g. every "Ritornello") share a colour. */
val sectionPalette = listOf(
    Color(0xFF5C6BC0), Color(0xFF26A69A), Color(0xFFEF6C00), Color(0xFFAB47BC),
    Color(0xFF66BB6A), Color(0xFFEC407A), Color(0xFF29B6F6), Color(0xFF8D6E63),
)

fun sectionColor(name: String): Color = sectionPalette[(name.lowercase().trim().hashCode() and 0x7fffffff) % sectionPalette.size]

@Composable
fun SonaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}
