package com.bortho.sona.ui.song

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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

/**
 * Waveform of [startMs, endMs) with coloured sections, bar lines (when [showBars]), loop range and playhead.
 * Tap or horizontal drag seeks.
 */
@Composable
fun Waveform(
    peaks: ByteArray,
    sections: List<SectionEntity>,
    beats: List<Beat>,
    durationMs: Long,
    positionMs: Long,
    startMs: Long,
    endMs: Long,
    loop: Pair<Long, Long>?,
    showBars: Boolean,
    showLabels: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val span = (endMs - startMs).coerceAtLeast(1)
    Canvas(
        modifier
            .pointerInput(startMs, endMs) { detectTapGestures { onSeek(startMs + (it.x / size.width * span).toLong()) } }
            .pointerInput(startMs, endMs, showBars) {
                // In the zoomed view dragging scrubs relative to the current position; in the overview it jumps.
                var anchorMs = 0L
                var anchorX = 0f
                detectHorizontalDragGestures(
                    onDragStart = { anchorX = it.x; anchorMs = if (showBars) positionMs else startMs + (it.x / size.width * span).toLong() },
                    onHorizontalDrag = { change, _ ->
                        val dx = change.position.x - anchorX
                        val ms = if (showBars) anchorMs - (dx / size.width * span).toLong() else startMs + (change.position.x / size.width * span).toLong()
                        onSeek(ms.coerceIn(0, durationMs))
                    },
                )
            },
    ) {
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
            val mid = size.height / 2
            val cols = size.width.toInt().coerceAtLeast(1)
            for (col in 0 until cols step 2) {
                val t0 = startMs + span * col / cols
                val t1 = startMs + span * (col + 2) / cols
                if (t1 < 0 || t0 > durationMs) continue
                val i0 = (t0 / SongFiles.PEAK_WINDOW_MS).toInt().coerceIn(0, peaks.size - 1)
                val i1 = (t1 / SongFiles.PEAK_WINDOW_MS).toInt().coerceIn(i0 + 1, peaks.size)
                var p = 0
                for (i in i0 until i1) p = maxOf(p, peaks[i].toInt() and 0xff)
                val h = p / 255f * mid * 0.9f
                drawLine(Color.White.copy(alpha = 0.7f), Offset(col.toFloat(), mid - h), Offset(col.toFloat(), mid + h), strokeWidth = 1.5f)
            }
        }
        // playhead
        val px = x(positionMs)
        drawLine(Amber, Offset(px, 0f), Offset(px, size.height), strokeWidth = 3f)
    }
}

private fun DrawScope.drawLabel(measurer: TextMeasurer, text: String, x: Float, y: Float, color: Color) {
    drawText(measurer, text, Offset(x, y), style = TextStyle(color = color, fontSize = 11.sp))
}
