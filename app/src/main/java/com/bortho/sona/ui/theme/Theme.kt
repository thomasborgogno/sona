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
// Section colours: clearly different hues, so the parts of a song are told apart at a glance on the timeline.
// The usual section types always get the same colour (every "Ritornello" is red, in every song); other names get one
// of the remaining hues from their name.
private val sectionTypes = listOf(
    listOf("intro") to Color(0xFF4FC3F7),                                   // sky blue
    listOf("pre-rit", "prerit", "pre rit", "pre-chorus", "prechorus", "pre chorus") to Color(0xFFFF9800), // orange
    listOf("strofa", "verse", "verso") to Color(0xFFFFD54F),                 // amber
    listOf("ritornello", "chorus", "refrain", "rit.") to Color(0xFFFF5252),  // red
    listOf("bridge", "ponte", "special") to Color(0xFFB388FF),               // violet
    listOf("assolo", "solo") to Color(0xFF00E5FF),                           // cyan
    listOf("interludio", "interlude", "break", "stacco", "riff") to Color(0xFFF06292), // pink
    listOf("finale", "outro", "coda", "fine") to Color(0xFF7986CB),          // indigo
)

val sectionPalette = listOf(
    Color(0xFFA1887F), Color(0xFFFFAB91), Color(0xFF90A4AE), Color(0xFFCE93D8),
    Color(0xFF80DEEA), Color(0xFFE6EE9C),
)

fun sectionColor(name: String): Color {
    val n = name.lowercase().trim()
    sectionTypes.firstOrNull { (keys, _) -> keys.any { n.startsWith(it) || n.contains(" $it") } }?.let { return it.second }
    return sectionPalette[(n.trimEnd { it.isDigit() || it == ' ' }.hashCode() and 0x7fffffff) % sectionPalette.size]
}

/** Material 3 Expressive: expressive motion (spring-based) and the expressive component shapes. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SonaTheme(content: @Composable () -> Unit) {
    MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive(), content = content)
}
