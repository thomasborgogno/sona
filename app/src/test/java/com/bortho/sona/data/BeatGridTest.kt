package com.bortho.sona.data

import com.bortho.sona.analysis.Beat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BeatGridTest {
    private fun grid(n: Int, period: Long = 500, start: Long = 100, bpb: Int = 4) = List(n) { Beat(start + it * period, it % bpb + 1) }

    @Test fun setDownbeatRenumbersAroundTheNearestBeat() {
        val g = BeatGrid.setDownbeat(grid(8), atMs = 1_120)   // nearest beat: index 2 (1100 ms)
        assertEquals(listOf(3, 4, 1, 2, 3, 4, 1, 2), g.map { it.beatInBar })
        assertEquals(grid(8).map { it.timeMs }, g.map { it.timeMs })
    }

    @Test fun beatsPerBarKeepsTheFirstDownbeat() {
        val g = BeatGrid.withBeatsPerBar(grid(7), 3)
        assertEquals(listOf(1, 2, 3, 1, 2, 3, 1), g.map { it.beatInBar })
    }

    @Test fun doubleAndHalveTempo() {
        val d = BeatGrid.doubleTempo(grid(5))
        assertEquals(listOf(100L, 350, 600, 850, 1100, 1350, 1600, 1850, 2100), d.map { it.timeMs })
        assertEquals(1, d.first().beatInBar)
        assertEquals(240.0, BeatGrid.bpm(d)!!, 0.01)
        val h = BeatGrid.halveTempo(grid(9))
        assertEquals(listOf(100L, 1100, 2100, 3100, 4100), h.map { it.timeMs })
        assertEquals(listOf(1, 2, 3, 4, 1), h.map { it.beatInBar })
    }

    @Test fun shiftDropsBeatsOutsideTheSong() {
        val g = BeatGrid.shift(grid(4), -150, 10_000)
        assertEquals(listOf(450L, 950, 1450), g.map { it.timeMs })
    }

    @Test fun regularGridCoversTheSongThroughTheAnchor() {
        val g = BeatGrid.regular(500.0, 1_250.0, 4, 3_000)
        assertEquals(listOf(250L, 750, 1250, 1750, 2250, 2750), g.map { it.timeMs })
        assertEquals(listOf(3, 4, 1, 2, 3, 4), g.map { it.beatInBar })
        assertTrue(BeatGrid.isRegular(g))
    }

    @Test fun fitRegularIgnoresJitterMissedBeatsAndWanderingDownbeats() {
        // 130 BPM from 361 ms, ±40 ms jitter, two missed beats, downbeat on slot 0 mostly (one wrong).
        val period = 60_000.0 / 130
        val beats = (0 until 200).filter { it != 50 && it != 120 }.map { k ->
            val jitter = ((k * 37) % 81 - 40).toLong()
            val bib = if (k in 100..103) (k + 1) % 4 + 1 else k % 4 + 1
            Beat((361 + k * period).toLong() + jitter, bib)
        }
        assertFalse(BeatGrid.isRegular(beats))
        val (p, anchor) = BeatGrid.fitRegular(beats)!!
        assertEquals(period, p, 0.5)
        assertTrue("anchor $anchor", abs(Math.floorMod((anchor - 361).toLong(), (4 * period).toLong())) < 30 ||
            abs(Math.floorMod((anchor - 361).toLong(), (4 * period).toLong()) - 4 * period) < 30)
    }

    @Test fun smoothKeepsTempoDriftRemovesJitterAndFillsMissedBeats() {
        // Tempo drifting from 500 to 450 ms per beat, ±60 ms jitter, beat 30 missed.
        var t = 0.0
        val truth = List(120) { k -> t.also { t += 500 - 50.0 * k / 120 } }
        val detected = truth.indices.filter { it != 30 }.map { k -> Beat(truth[k].toLong() + 1000 + (if (k % 2 == 0) 60 else -60), k % 4 + 1) }
        val s = BeatGrid.smooth(detected, 100_000)
        assertEquals(120, s.size)
        val err = s.indices.map { abs(s[it].timeMs - (truth[it] + 1000)) }
        assertTrue("max error ${err.max()}", err.max() < 25)
        assertEquals(listOf(1, 2, 3, 4), s.take(4).map { it.beatInBar })
    }
}
