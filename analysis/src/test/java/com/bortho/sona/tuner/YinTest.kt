package com.bortho.sona.tuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class YinTest {
    private fun sine(hz: Double, n: Int, harmonics: Int = 1) = FloatArray(n) { i ->
        var v = 0.0
        for (h in 1..harmonics) v += 0.5 / h * sin(2 * PI * hz * h * i / 48_000 + h)
        v.toFloat()
    }

    @Test fun lowE() {
        val hz = YinPitchDetector(windowSize = 4096).detect(sine(82.41, 4096))
        assertNotNull(hz)
        val (name, cents) = NoteNames.fromFrequency(hz!!)
        assertEquals("Mi2", name)
        assertEquals(0f, cents, 2f)
    }

    @Test fun guitarLikeTones() {
        val det = YinPitchDetector(windowSize = 4096)
        for ((hz, expected) in listOf(73.42 to "Re2", 110.0 to "La2", 196.0 to "Sol3", 329.63 to "Mi4", 1318.5 to "Mi6")) {
            val f = det.detect(sine(hz, 4096, harmonics = 6))!!
            val (name, cents) = NoteNames.fromFrequency(f)
            assertEquals(expected, name)
            assertEquals("cents for $expected", 0f, cents, 2f)
        }
    }

    @Test fun noiseIsUnvoiced() {
        val r = Random(1)
        assertNull(YinPitchDetector(windowSize = 4096).detect(FloatArray(4096) { r.nextFloat() - 0.5f }))
    }

    @Test fun names() {
        assertEquals("La4", NoteNames.fromFrequency(440f).first)
        assertEquals("Do4", NoteNames.fromFrequency(261.63f).first)
        assertEquals("Si3", NoteNames.fromFrequency(246.94f).first)
        assertEquals("La#4", NoteNames.fromFrequency(466.16f).first)
    }
}
