package com.bortho.sona.ui.song

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.bortho.sona.analysis.Beat
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SongFiles
import com.bortho.sona.ui.theme.Amber
import com.bortho.sona.ui.theme.sectionColor
import kotlin.math.abs
import kotlinx.coroutines.flow.StateFlow

/**
 * Playback position for drawing, advanced every display frame between the player's ~30 Hz position updates so
 * that the scrolling view moves smoothly. [source] is the engine position, [rate] the playback speed. Small
 * differences are corrected gradually; seeks and loop jumps snap immediately. The result is meant to be read
 * only in draw code: updating it redraws the canvas without recomposing the screen.
 */
@Composable
fun rememberSmoothPosition(source: StateFlow<Long>, playing: Boolean, rate: Float): State<Long> {
    val display = remember { mutableLongStateOf(source.value) }
    val sample = remember { longArrayOf(source.value, System.nanoTime()) }
    val isPlaying by rememberUpdatedState(playing)
    LaunchedEffect(source) {
        source.collect { ms ->
            sample[0] = ms; sample[1] = System.nanoTime()
            if (!isPlaying) display.longValue = ms
        }
    }
    LaunchedEffect(playing, rate) {
        if (!playing) { display.longValue = source.value; return@LaunchedEffect }
        var last = withFrameNanos { it }
        var shown = display.longValue.toDouble()
        while (true) {
            val now = withFrameNanos { it }
            val dtMs = (now - last) / 1e6
            last = now
            // Extrapolate from the last sample, but not for long: during the count-in the position stands still.
            val sinceSampleMs = ((System.nanoTime() - sample[1]) / 1e6).coerceAtMost(150.0)
            val predicted = sample[0] + sinceSampleMs * rate
            val err = predicted - shown
            shown = if (abs(err) > 250) predicted else shown + (dtMs * rate + 0.15 * err).coerceAtLeast(0.0)
            display.longValue = shown.toLong()
        }
    }
    return display
}

/**
 * Waveform of [startMs, endMs) with coloured sections, bar lines (when [showBars]), loop range and playhead.
 * With [followWindowMs] > 0 the view is a window of that length centred on the playhead and scrolls with it
 * ([startMs]/[endMs] are ignored). [position] is read only while drawing, so a moving playhead redraws the
 * canvas without recomposing. Tap or horizontal drag seeks.
 */
@Composable
fun Waveform(
    peaks: ByteArray,
    sections: List<SectionEntity>,
    beats: List<Beat>,
    durationMs: Long,
    position: () -> Long,
    startMs: Long,
    endMs: Long,
    loop: Pair<Long, Long>?,
    showBars: Boolean,
    showLabels: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    followWindowMs: Long = 0,
) {
    val measurer = rememberTextMeasurer()
    val span = if (followWindowMs > 0) followWindowMs else (endMs - startMs).coerceAtLeast(1)
    val currentPosition by rememberUpdatedState(position)
    fun viewStart(): Long = if (followWindowMs > 0) currentPosition() - followWindowMs / 2 else startMs
    Canvas(
        modifier
            .pointerInput(startMs, endMs, followWindowMs) { detectTapGestures { onSeek((viewStart() + (it.x / size.width * span).toLong()).coerceIn(0, durationMs)) } }
            .pointerInput(startMs, endMs, showBars, followWindowMs) {
                // In the zoomed view dragging scrubs relative to the current position; in the overview it jumps.
                var anchorMs = 0L
                var anchorX = 0f
                detectHorizontalDragGestures(
                    onDragStart = { anchorX = it.x; anchorMs = if (showBars) currentPosition() else startMs + (it.x / size.width * span).toLong() },
                    onHorizontalDrag = { change, _ ->
                        val dx = change.position.x - anchorX
                        val ms = if (showBars) anchorMs - (dx / size.width * span).toLong() else startMs + (change.position.x / size.width * span).toLong()
                        onSeek(ms.coerceIn(0, durationMs))
                    },
                )
            },
    ) {
        val positionMs = currentPosition()
        val startMs = viewStart()
        val endMs = startMs + span
        fun x(ms: Long) = ((ms - startMs).toFloat() / span) * size.width
        // sections
        sections.forEachIndexed { i, s ->
            val sEnd = sections.getOrNull(i + 1)?.startMs ?: durationMs
            if (sEnd < startMs || s.startMs > endMs) return@forEachIndexed
            val x0 = x(s.startMs).coerceAtLeast(0f)
            val x1 = x(sEnd).coerceAtMost(size.width)
            val c = sectionColor(s.name)
            drawRect(c.copy(alpha = 0.22f), Offset(x0, 0f), Size(x1 - x0, size.height))
            if (s.difficult) drawRect(Color(0xFFFF5252), Offset(x0, 0f), Size(x1 - x0, 4f))
            drawLine(c, Offset(x0, 0f), Offset(x0, size.height), strokeWidth = 2f)
            if (showLabels && x1 - x0 > 40f) drawLabel(measurer, s.name, x0 + 6f, 8f, c)
        }
        // bars and beats
        if (showBars) {
            for (b in beats) {
                if (b.timeMs < startMs || b.timeMs > endMs) continue
                val bx = x(b.timeMs)
                drawLine(
                    Color.White.copy(alpha = if (b.beatInBar == 1) 0.45f else 0.12f),
                    Offset(bx, if (b.beatInBar == 1) 0f else size.height * 0.75f), Offset(bx, size.height),
                    strokeWidth = if (b.beatInBar == 1) 2f else 1f,
                )
            }
        }
        // loop
        loop?.let { (a, b) -> drawRect(Amber.copy(alpha = 0.18f), Offset(x(a), 0f), Size(x(b) - x(a), size.height)) }
        // peaks
        if (peaks.isNotEmpty()) {
            // All bars in one drawPoints(Lines) call: hundreds of drawLine calls per frame were too slow at 144 Hz.
            val mid = size.height / 2
            // Buckets are anchored to absolute time (not to screen columns), so the waveform slides rigidly
            // while scrolling instead of reshaping on every frame.
            val bucketMs = (span * 2.0 / size.width.coerceAtLeast(1f)).coerceAtLeast(1.0)
            val pts = ArrayList<Offset>((size.width / 2).toInt() * 2 + 4)
            var k = kotlin.math.floor(startMs / bucketMs).toLong()
            while (true) {
                val t0 = (k * bucketMs).toLong()
                val t1 = ((k + 1) * bucketMs).toLong()
                k++
                val bx = x(t0)
                if (bx > size.width) break
                if (t1 < 0 || t0 > durationMs || bx < 0f) continue
                val i0 = (t0 / SongFiles.PEAK_WINDOW_MS).toInt().coerceIn(0, peaks.size - 1)
                val i1 = (t1 / SongFiles.PEAK_WINDOW_MS).toInt().coerceIn(i0 + 1, peaks.size)
                var p = 0
                for (i in i0 until i1) p = maxOf(p, peaks[i].toInt() and 0xff)
                val h = (p / 255f * mid * 0.9f).coerceAtLeast(0.5f)
                pts.add(Offset(bx, mid - h)); pts.add(Offset(bx, mid + h))
            }
            drawPoints(pts, PointMode.Lines, Color.White.copy(alpha = 0.7f), strokeWidth = 1.5f)
        }
        // playhead
        val px = x(positionMs)
        drawLine(Amber, Offset(px, 0f), Offset(px, size.height), strokeWidth = 3f)
    }
}

private fun DrawScope.drawLabel(measurer: TextMeasurer, text: String, x: Float, y: Float, color: Color) {
    drawText(measurer, text, Offset(x, y), style = TextStyle(color = color, fontSize = 11.sp))
}
