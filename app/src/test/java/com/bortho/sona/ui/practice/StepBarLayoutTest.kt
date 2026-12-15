package com.bortho.sona.ui.practice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StepBarLayoutTest {
    private fun StepBarLayout.totalWidth() = if (count == 0) 0f else end(count - 1)

    @Test
    fun emptyAndZeroWidth() {
        assertEquals(0, layoutSteps(emptyList(), 300f, 4f, 10f).count)
        assertEquals(0, layoutSteps(listOf(1000L), 0f, 4f, 10f).count)
        assertEquals(-1, layoutSteps(emptyList(), 300f, 4f, 10f).indexAt(5f))
    }

    @Test
    fun singleStepFillsTheBar() {
        val l = layoutSteps(listOf(5000L), 300f, 4f, 10f)
        assertEquals(0f, l.starts[0], 0.001f)
        assertEquals(300f, l.widths[0], 0.001f)
    }

    @Test
    fun widthsAreProportionalWithGaps() {
        val l = layoutSteps(listOf(1000L, 3000L), 404f, 4f, 10f)
        assertEquals(100f, l.widths[0], 0.01f)
        assertEquals(300f, l.widths[1], 0.01f)
        assertEquals(104f, l.starts[1], 0.01f)
        assertEquals(404f, l.totalWidth(), 0.01f)
    }

    @Test
    fun shortStepsGetTheMinimumWidth() {
        val l = layoutSteps(listOf(100L, 100_000L, 100_000L), 408f, 4f, 20f)
        assertEquals(20f, l.widths[0], 0.01f)
        assertEquals(190f, l.widths[1], 0.01f)
        assertEquals(190f, l.widths[2], 0.01f)
        assertEquals(408f, l.totalWidth(), 0.01f)
    }

    @Test
    fun pinningCascades() {
        // After pinning the tiny step, the 2nd one falls below the minimum too.
        val l = layoutSteps(listOf(1L, 900L, 9000L), 100f, 0f, 10f)
        assertEquals(10f, l.widths[0], 0.01f)
        assertEquals(10f, l.widths[1], 0.01f)
        assertEquals(80f, l.widths[2], 0.01f)
    }

    @Test
    fun manyStepsStillFit() {
        val durations = List(60) { if (it % 3 == 0) 5_000L else 240_000L }
        val l = layoutSteps(durations, 312f, 4f, 12f)
        assertEquals(312f, l.totalWidth(), 0.05f)
        assertTrue(l.gap <= 4f)
        assertTrue(l.gap * 59 <= 312f * 0.2f + 0.01f)
        assertTrue(l.widths.all { it > 0f })
    }

    @Test
    fun indexAtSplitsGapsAndClampsOutside() {
        val l = layoutSteps(listOf(1000L, 1000L), 210f, 10f, 10f)
        // Segments: [0,100] and [110,210]; the gap is split at 105.
        assertEquals(0, l.indexAt(-20f))
        assertEquals(0, l.indexAt(50f))
        assertEquals(0, l.indexAt(104f))
        assertEquals(1, l.indexAt(106f))
        assertEquals(1, l.indexAt(500f))
    }
}
