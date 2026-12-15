package com.bortho.sona.ui.practice

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bortho.sona.player.StudyStep
import com.bortho.sona.ui.common.formatTime

/** Fraction (0..1) of [step] played at song position [pos]; 0 when the position is clearly outside the step. */
private fun StudyStep.fractionAt(pos: Long): Float {
    // Right after a step change the engine may still report the previous step's position for a moment.
    if (pos < startMs - 100 || pos > endMs + 100) return 0f
    return ((pos - startMs).toFloat() / (endMs - startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
}

/**
 * Segmented bar with one rounded segment per step of the session, as wide as the step is long (with a minimum).
 * Completed steps are filled, the current one fills live and is taller, upcoming ones show the track colour.
 * Tapping or dragging over the bar previews a step in the label above; releasing jumps to it ([onSelect]).
 *
 * [position] is read only while drawing, so the live fill redraws the canvas without recomposing.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SegmentedStepBar(
    steps: List<StudyStep>,
    current: Int,
    position: () -> Long,
    live: Boolean,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    var widthPx by remember { mutableIntStateOf(0) }
    var hover by remember { mutableStateOf<Int?>(null) }
    val layout = remember(steps, widthPx) {
        with(density) { layoutSteps(steps.map { it.durationMs }, widthPx.toFloat(), 4.dp.toPx(), 10.dp.toPx()) }
    }
    // Per-segment emphasis (0 = plain, 1 = current or pressed): the segment grows taller with a spring.
    val emphasis: List<State<Float>> = steps.indices.map { i ->
        animateFloatAsState(if (i == current || i == hover) 1f else 0f, motion.fastSpatialSpec(), label = "step$i")
    }
    val currentPosition by rememberUpdatedState(position)
    val isLive by rememberUpdatedState(live)
    val clipPath = remember { Path() }
    val select by rememberUpdatedState(onSelect)

    Column(modifier) {
        // Label: the current step, or the one under the finger while choosing.
        val shown = hover ?: current.coerceIn(0, (steps.size - 1).coerceAtLeast(0))
        AnimatedContent(
            targetState = shown,
            transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                (slideInVertically(motion.fastSpatialSpec()) { it / 2 * dir } + fadeIn(motion.fastEffectsSpec()))
                    .togetherWith(slideOutVertically(motion.fastSpatialSpec()) { -it / 2 * dir } + fadeOut(motion.fastEffectsSpec()))
            },
            label = "stepLabel",
        ) { i ->
            val step = steps.getOrNull(i)
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${i + 1} / ${steps.size}", style = MaterialTheme.typography.labelLargeEmphasized,
                    color = if (i == current) cs.primary else cs.tertiary,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    step?.title ?: "", style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (i == current) cs.onSurface else cs.tertiary, modifier = Modifier.weight(1f, fill = false),
                )
                if (!step?.subtitle.isNullOrBlank()) {
                    Text(
                        " · ${step.subtitle}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = cs.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Spacer(Modifier.weight(0.001f))
                Spacer(Modifier.width(12.dp))
                Text(formatTime(step?.durationMs ?: 0), style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(6.dp))
        val done = cs.primary
        val currentTrack = cs.primaryContainer
        val upcoming = cs.outlineVariant
        val hoverTrack = cs.tertiaryContainer
        val hovered = hover
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(28.dp)
                .onSizeChanged { widthPx = it.width }
                .semantics { contentDescription = "Passi della sessione" }
                .pointerInput(layout) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        var idx = layout.indexAt(down.position.x)
                        hover = idx
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        var released = false
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) { released = true; break }
                            val i = layout.indexAt(change.position.x)
                            if (i != idx) { idx = i; hover = i; haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick) }
                        }
                        hover = null
                        if (released && idx >= 0) select(idx)
                    }
                },
        ) {
            if (layout.count != steps.size) return@Canvas
            val thin = 8.dp.toPx()
            val thick = 16.dp.toPx()
            val fraction = if (isLive) steps.getOrNull(current)?.fractionAt(currentPosition()) ?: 0f else 0f
            for (i in 0 until layout.count) {
                val h = thin + (thick - thin) * emphasis[i].value
                val top = (size.height - h) / 2
                val x0 = layout.starts[i]
                val w = layout.widths[i]
                val r = CornerRadius(minOf(h, w) / 2)
                when {
                    i < current -> drawRoundRect(done, Offset(x0, top), Size(w, h), r)
                    i == current -> {
                        drawRoundRect(if (hovered == i) hoverTrack else currentTrack, Offset(x0, top), Size(w, h), r)
                        val fw = w * fraction
                        // The fill is clipped to the segment's pill so that it starts thin and follows its curve.
                        if (fw > 0.5f) {
                            clipPath.reset()
                            clipPath.addRoundRect(RoundRect(x0, top, x0 + w, top + h, r))
                            clipPath(clipPath) { drawRect(done, Offset(x0, top), Size(fw, h)) }
                        }
                        // Stop indicator at the end of the current step, as on Material 3 Expressive progress bars.
                        val dot = 4.dp.toPx()
                        if (w - fw > dot * 3) drawCircle(done, dot / 2, Offset(x0 + w - h / 2, size.height / 2))
                    }
                    else -> drawRoundRect(if (hovered == i) hoverTrack else upcoming, Offset(x0, top), Size(w, h), r)
                }
            }
        }
    }
}

/**
 * Playback bar of the current step, in the style of a Material 3 Expressive slider: active track, a tall handle
 * with gaps around it, inactive track. The pre-roll and post-roll parts of a segment
 * ([startMs, mainStartMs) and [mainEndMs, endMs)) are drawn in a dimmer tone. Tap or drag seeks within the step. Elapsed and remaining time are listening times.
 *
 * [position] (smooth) is read only while drawing; [positionMs] is the coarse position for the time labels.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun StepProgressBar(
    step: StudyStep,
    position: () -> Long,
    positionMs: Long,
    live: Boolean,
    speed: Float,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val currentPosition by rememberUpdatedState(position)
    val isLive by rememberUpdatedState(live)
    val path = remember { Path() }
    val span = (step.endMs - step.startMs).coerceAtLeast(1)
    fun msAt(x: Float, width: Int): Long = (step.startMs + (x / width.coerceAtLeast(1)) * span).toLong().coerceIn(step.startMs, step.endMs - 1)
    val active = cs.primary
    val activePre = cs.primary.copy(alpha = 0.45f)
    val inactive = cs.outlineVariant
    val inactivePre = cs.surfaceContainerHighest
    Column(modifier) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(40.dp)
                .semantics { contentDescription = "Avanzamento del passo" }
                .pointerInput(step) { detectTapGestures { onSeek(msAt(it.x, size.width)) } }
                .pointerInput(step) { detectHorizontalDragGestures { change, _ -> onSeek(msAt(change.position.x, size.width)) } },
        ) {
            val fraction = if (isLive) step.fractionAt(currentPosition()) else 0f
            val trackH = 14.dp.toPx()
            val top = (size.height - trackH) / 2
            val handleW = 4.dp.toPx()
            val handleGap = 6.dp.toPx()
            val inner = 2.dp.toPx()
            val outer = trackH / 2
            val splitGap = 3.dp.toPx()
            val w = size.width
            val hx = handleW / 2 + (w - handleW) * fraction
            val px = (step.mainStartMs - step.startMs).toFloat() / span * w
            val qx = (step.mainEndMs - step.startMs).toFloat() / span * w
            // Draws [x0, x1] of the track, split at the pre-roll and post-roll boundaries: dim outside the section.
            fun track(x0: Float, x1: Float, rLeft: Float, rRight: Float, pre: Color, main: Color) {
                val cuts = listOf(px, qx).filter { it > x0 + 0.5f && it < x1 - 0.5f }
                val edges = listOf(x0) + cuts + listOf(x1)
                for (i in 0 until edges.size - 1) {
                    val a = if (i == 0) edges[i] else edges[i] + splitGap / 2
                    val b = if (i == edges.size - 2) edges[i + 1] else edges[i + 1] - splitGap / 2
                    val mid = (edges[i] + edges[i + 1]) / 2
                    val color = if (mid < px || mid > qx) pre else main
                    piece(path, a, b, top, trackH, if (i == 0) rLeft else inner, if (i == edges.size - 2) rRight else inner, color)
                }
            }
            track(0f, hx - handleW / 2 - handleGap, outer, inner, activePre, active)
            track(hx + handleW / 2 + handleGap, w, inner, outer, inactivePre, inactive)
            drawRoundRect(active, Offset(hx - handleW / 2, 0f), Size(handleW, size.height), CornerRadius(handleW / 2))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            val inStep = if (positionMs in step.startMs..step.endMs) positionMs else step.startMs
            val s = speed.coerceAtLeast(0.1f)
            Text(formatTime(((inStep - step.startMs) / s).toLong()), style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text("-" + formatTime(((step.endMs - inStep) / s).toLong()), style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
        }
    }
}

/** A horizontal track piece with separate left/right corner radii (clamped to the piece). */
private fun DrawScope.piece(path: Path, x0: Float, x1: Float, top: Float, h: Float, rLeft: Float, rRight: Float, color: Color) {
    val w = x1 - x0
    if (w < 1f) return
    val l = CornerRadius(minOf(rLeft, w / 2, h / 2))
    val r = CornerRadius(minOf(rRight, w / 2, h / 2))
    path.reset()
    path.addRoundRect(RoundRect(x0, top, x1, top + h, topLeftCornerRadius = l, topRightCornerRadius = r, bottomRightCornerRadius = r, bottomLeftCornerRadius = l))
    drawPath(path, color)
}
