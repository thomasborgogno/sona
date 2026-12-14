package com.bortho.sona.analysis

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes

class ClickAlignerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Click: 4-beat count-in + 24 bars at 120 + 24 bars at 132 BPM. Returns click beat times (click time). */
    private fun clickBeats(): DoubleArray {
        val a = rampBeats(0.5, 4 + 96, 120.0, 120.0)
        val b = rampBeats(a.last() + 0.5, 96, 132.0, 132.0)
        return a + b
    }

    private fun run(offsetS: Double, mixSeconds: Double, seed: Int) = runTest(timeout = 2.minutes) {
        val cb = clickBeats()
        val click = Synth(cb.last() + 2.0, seed)
        cb.forEachIndexed { i, t -> click.click(t, if (i % 4 == 0) 1500.0 else 1000.0, if (i % 4 == 0) 0.6 else 0.4) }
        val mix = Synth(mixSeconds, seed + 100)
        mix.noise(0.01) // crowd
        val rnd = Random(seed)
        for (i in 4 until cb.size) {
            val t = cb[i] + offsetS + rnd.nextDouble(-0.002, 0.002)
            if (t < 0 || t > mixSeconds) continue
            when (i % 4) {
                0 -> mix.kick(t)
                1, 3 -> mix.snare(t)
                2 -> mix.kick(t, 0.5)
            }
            mix.hat(t, 0.1)
            if (i % 4 == 0 && t + 2.0 < mixSeconds) mix.chord(t, 1.8, intArrayOf(40, 52, 59, 64), 0.05)
        }
        val res = DefaultClickAligner().suggestOffset(mix.write(tmp.newFile()), click.write(tmp.newFile(), channels = 1))
        println("offset expected ${offsetS * 1000} got ${res.offsetMs} conf ${res.confidence}")
        assertTrue("offset ${res.offsetMs} vs ${offsetS * 1000}", abs(res.offsetMs - offsetS * 1000) <= 5.0)
    }

    @Test fun positiveOffset() = run(12.345, 110.0, 1)

    @Test fun negativeOffset() = run(-7.891, 90.0, 2)
}
