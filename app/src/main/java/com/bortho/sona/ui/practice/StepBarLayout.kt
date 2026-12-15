package com.bortho.sona.ui.practice

/**
 * Horizontal layout of the segmented step bar: one segment per step, widths proportional to the durations but
 * never below a minimum (so short sections stay visible and tappable), separated by gaps.
 *
 * [starts] and [widths] are in the same unit as the total width passed to [layoutSteps] (pixels).
 */
class StepBarLayout(val starts: FloatArray, val widths: FloatArray, val gap: Float) {
    val count: Int get() = widths.size

    fun end(i: Int): Float = starts[i] + widths[i]

    /**
     * Index of the segment under [x]; a point in a gap belongs to the nearest segment, points outside the bar to
     * the first/last one. -1 when there are no segments.
     */
    fun indexAt(x: Float): Int {
        if (count == 0) return -1
        for (i in 0 until count) {
            // Each segment owns half of the gap on both sides.
            if (x < end(i) + gap / 2) return i
        }
        return count - 1
    }
}

/**
 * Lays out [durations] over [totalWidth]. The gap is [maxGap] but shrinks when there are many steps, so gaps never
 * take more than a fifth of the bar; the minimum width is [minWidth], or less when the steps would not fit.
 * Widths are computed by giving every step its proportional share, pinning the ones below the minimum to it and
 * sharing the remaining space among the others, until no more steps need pinning.
 */
fun layoutSteps(durations: List<Long>, totalWidth: Float, maxGap: Float, minWidth: Float): StepBarLayout {
    val n = durations.size
    if (n == 0 || totalWidth <= 0f) return StepBarLayout(FloatArray(0), FloatArray(0), 0f)
    val gap = if (n > 1) minOf(maxGap, totalWidth * 0.2f / (n - 1)) else 0f
    val available = totalWidth - gap * (n - 1)
    val min = minOf(minWidth, available / n)
    val weights = DoubleArray(n) { durations[it].coerceAtLeast(1L).toDouble() }
    val widths = FloatArray(n)
    val pinned = BooleanArray(n)
    while (true) {
        val freeSpace = available - min * pinned.count { it }
        val freeWeight = (0 until n).filter { !pinned[it] }.sumOf { weights[it] }
        var changed = false
        for (i in 0 until n) {
            if (pinned[i]) { widths[i] = min; continue }
            widths[i] = (weights[i] / freeWeight * freeSpace).toFloat()
            if (widths[i] < min) { pinned[i] = true; changed = true }
        }
        if (!changed) break
    }
    val starts = FloatArray(n)
    var x = 0f
    for (i in 0 until n) { starts[i] = x; x += widths[i] + gap }
    return StepBarLayout(starts, widths, gap)
}
