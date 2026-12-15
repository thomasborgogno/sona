package com.bortho.sona.ui.common

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ButtonShapes
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconButtonShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButtonColors
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.material3.ToggleButtonSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/** Keeps the screen on while this composable is shown (practice and show screens). */
@Composable
fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

fun formatTime(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0) / 1000)
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

fun formatDuration(ms: Long): String {
    val totalMin = (ms + 30_000) / 60_000
    return when {
        totalMin >= 60 -> "%d h %02d min".format(totalMin / 60, totalMin % 60)
        ms < 60_000 -> "${ms / 1000} s"
        else -> "$totalMin min"
    }
}

// ---- Material 3 Expressive helpers shared by the screens ----

/** Play/pause glyph that swaps with a quick scale and fade. */
@Composable
fun PlayPauseIcon(playing: Boolean, modifier: Modifier = Modifier) {
    val motion = MaterialTheme.motionScheme
    AnimatedContent(
        targetState = playing,
        transitionSpec = {
            (scaleIn(motion.fastSpatialSpec(), initialScale = 0.6f) + fadeIn(motion.fastEffectsSpec()))
                .togetherWith(scaleOut(motion.fastSpatialSpec(), targetScale = 0.6f) + fadeOut(motion.fastEffectsSpec()))
        },
        contentAlignment = Alignment.Center,
        label = "playPause",
    ) { isPlaying ->
        Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, if (isPlaying) "Pausa" else "Play", modifier)
    }
}

/** Top-bar back arrow; the expressive icon-button shape morphs while pressed. */
@Composable
fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Indietro") }
}

/** Standard top-bar / row action with the expressive press-morphing shape. */
@Composable
fun ActionIcon(icon: ImageVector, description: String?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    IconButton(onClick = onClick, shapes = IconButtonDefaults.shapes(), modifier = modifier) { Icon(icon, description) }
}

/** Text button for dialogs, with the expressive press-morphing shape. */
@Composable
fun DialogButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, shapes = ButtonDefaults.shapes(), enabled = enabled) { Text(text) }
}

/** Toggle-button shapes for item [index] of [count] in a connected button group. */
@Composable
fun connectedToggleShapes(index: Int, count: Int): ToggleButtonShapes = when {
    count <= 1 -> ToggleButtonDefaults.shapesFor(ToggleButtonSize.Small)
    index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
    index == count - 1 -> ButtonGroupDefaults.connectedTrailingButtonShapes()
    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
}

/** Plain-button shapes for item [index] of [count] in a connected button group (morph while pressed). */
@Composable
fun connectedButtonShapes(index: Int, count: Int): ButtonShapes = when {
    count <= 1 -> ButtonDefaults.shapes()
    index == 0 -> ButtonDefaults.shapes(ButtonGroupDefaults.connectedLeadingButtonShape, ButtonGroupDefaults.connectedLeadingButtonPressShape)
    index == count - 1 -> ButtonDefaults.shapes(ButtonGroupDefaults.connectedTrailingButtonShape, ButtonGroupDefaults.connectedTrailingButtonPressShape)
    else -> ButtonDefaults.shapes(ShapeDefaults.Small, ButtonGroupDefaults.connectedMiddleButtonPressShape)
}

/** Icon-button shapes for item [index] of [count] in a connected button group. */
@Composable
fun connectedIconShapes(index: Int, count: Int): IconButtonShapes = when {
    count <= 1 -> IconButtonDefaults.shapes()
    index == 0 -> IconButtonDefaults.shapes(ButtonGroupDefaults.connectedLeadingButtonShape, ButtonGroupDefaults.connectedLeadingButtonPressShape)
    index == count - 1 -> IconButtonDefaults.shapes(ButtonGroupDefaults.connectedTrailingButtonShape, ButtonGroupDefaults.connectedTrailingButtonPressShape)
    else -> IconButtonDefaults.shapes(ShapeDefaults.Small, ButtonGroupDefaults.connectedMiddleButtonPressShape)
}

/** Toggle colours readable on pitch black: unchecked buttons sit on the highest container grey. */
@Composable
fun sonaToggleColors(): ToggleButtonColors = ToggleButtonDefaults.colors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    contentColor = MaterialTheme.colorScheme.onSurface,
)

/** Segmented-list look: large outer corners on the first and last item of a group, small inner corners. */
fun segmentedShape(index: Int, count: Int, outer: Int = 20, inner: Int = 4): Shape {
    val top = if (index == 0) outer else inner
    val bottom = if (index == count - 1) outer else inner
    return RoundedCornerShape(topStart = top.dp, topEnd = top.dp, bottomStart = bottom.dp, bottomEnd = bottom.dp)
}

@Composable
fun TextInputDialog(title: String, initial: String, label: String = "", numeric: Boolean = false, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, label = { if (label.isNotEmpty()) Text(label) }, singleLine = !numeric || true,
                    keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
                )
                Spacer(Modifier.height(4.dp))
            }
        },
        confirmButton = { DialogButton("OK") { onConfirm(text) } },
        dismissButton = { DialogButton("Annulla", onClick = onDismiss) },
    )
}

@Composable
fun ConfirmDialog(title: String, message: String, confirm: String = "Elimina", onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { DialogButton(confirm, onClick = onConfirm) },
        dismissButton = { DialogButton("Annulla", onClick = onDismiss) },
    )
}
