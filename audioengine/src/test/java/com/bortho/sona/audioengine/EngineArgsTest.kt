package com.bortho.sona.audioengine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class EngineArgsTest {
    @Test
    fun speedAndPitchAreClamped() {
        assertEquals(0.25f, EngineArgs.clampSpeed(0.1f))
        assertEquals(2f, EngineArgs.clampSpeed(3f))
        assertEquals(1f, EngineArgs.clampSpeed(Float.NaN))
        assertEquals(0.8f, EngineArgs.clampSpeed(0.8f))
        assertEquals(-24f, EngineArgs.clampPitch(-30f))
        assertEquals(0f, EngineArgs.clampPitch(Float.NaN))
    }

    @Test
    fun automationIsSortedAndTruncated() {
        val (s, g) = EngineArgs.sortedAutomation(longArrayOf(300, 100, 200, 400), floatArrayOf(0.3f, 0.1f, 0.2f))
        assertArrayEquals(longArrayOf(100, 200, 300), s)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f), g, 0f)
    }

    @Test
    fun loopIsNormalized() {
        assertEquals(100L to 5000L, EngineArgs.normalizedLoop(5000, 100))
        assertEquals(0L to EngineArgs.MIN_LOOP_FRAMES, EngineArgs.normalizedLoop(-10, 10))
    }
}
