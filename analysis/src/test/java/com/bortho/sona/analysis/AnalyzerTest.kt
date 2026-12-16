package com.bortho.sona.analysis

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.abs
import kotlin.time.Duration.Companion.minutes

class AnalyzerTest {
    @get:Rule val tmp = TemporaryFolder()

    // chords as MIDI notes (root position triads around C4) plus bass
    private val C = intArrayOf(36, 60, 64, 67)
    private val G = intArrayOf(43, 59, 62, 67)
    private val Am = intArrayOf(45, 60, 64, 69)
    private val F = intArrayOf(41, 60, 65, 69)
    private val D = intArrayOf(38, 62, 66, 69)
    private val Em = intArrayOf(40, 59, 64, 67)
    private val Dm = intArrayOf(38, 62, 65, 69)
    private val E = intArrayOf(40, 59, 64, 68)
    private val Bm = intArrayOf(47, 62, 66, 71)
    private val A = intArrayOf(45, 61, 64, 69)

    /** Rock pattern on [beats] (4/4, first beat is a downbeat), one chord per bar from [prog]. */
    private fun band(s: Synth, beats: DoubleArray, prog: List<IntArray>, bright: Boolean = false, loud: Double = 1.0, hats: Boolean = true) {
        for (i in beats.indices) {
            val t = beats[i]
            val next = if (i + 1 < beats.size) beats[i + 1] else t + (t - beats[i - 1])
            when (i % 4) {
                0 -> { s.kick(t, 0.8 * loud) }
                1, 3 -> s.snare(t, 0.45 * loud)
                2 -> s.kick(t, 0.6 * loud)
            }
            if (hats) { s.hat(t, 0.12 * loud); s.hat((t + next) / 2, 0.08 * loud) }
            if (i % 4 == 0) {
                val bar = i / 4
                val end = if (i + 4 < beats.size) beats[i + 4] else t + 4 * (next - t)
                val ch = prog[bar % prog.size]
                if (bright) s.chord(t, end - t, ch, 0.07 * loud, harmonics = 14, tilt = 0.6)
                else s.chord(t, end - t, ch, 0.07 * loud, harmonics = 5, tilt = 1.4)
            }
        }
    }

    private suspend fun analyze(s: Synth) = DefaultAudioAnalyzer().analyze(s.write(tmp.newFile()))

    private fun checkBeats(truth: DoubleArray, result: AnalysisResult) {
        val det = result.beats.map { it.timeMs / 1000.0 }
        var matched = 0; var downOk = 0; var downN = 0
        val errs = ArrayList<Double>()
        // skip the first and last bar (tracker may need a beat or two to lock)
        for (i in 4 until truth.size - 4) {
            val j = det.indices.minByOrNull { abs(det[it] - truth[i]) } ?: continue
            val err = det[j] - truth[i]
            errs.add(err)
            if (abs(err) <= 0.020) {
                matched++
                if (i % 4 == 0) { downN++; if (result.beats[j].beatInBar == 1) downOk++ }
                else if (result.beats[j].beatInBar == 1) downOk -= 1
            }
        }
        val total = truth.size - 8
        println("beats matched $matched/$total, downbeats $downOk/$downN, mean err ${errs.average() * 1000} ms, bpm ${result.bpm}")
        assertTrue("beat accuracy", matched >= total * 0.95)
        assertTrue("downbeat accuracy", downOk >= downN * 0.9)
    }

    @Test fun beats120() = runTest(timeout = 2.minutes) {
        val s = Synth(64.0)
        s.noise(0.002)
        val beats = rampBeats(2.0, 120, 120.0, 120.0)
        band(s, beats, listOf(C, G, Am, F))
        val r = analyze(s)
        assertEquals(120.0, r.bpm, 1.5)
        checkBeats(beats, r)
    }

    @Test fun beatsDrift() = runTest(timeout = 2.minutes) {
        val s = Synth(66.0, seed = 2)
        s.noise(0.002)
        val beats = rampBeats(1.5, 128, 118.0, 124.0)
        band(s, beats, listOf(G, D, Em, C))
        checkBeats(beats, analyze(s))
    }

    /** Tapped tempo: the beats lock onto the audio and follow the drift, at the tapped metric level. */
    @Test fun trackBeatsAroundTappedTempo() = runTest(timeout = 2.minutes) {
        val s = Synth(66.0, seed = 7)
        s.noise(0.002)
        val beats = rampBeats(1.5, 128, 118.0, 124.0)
        band(s, beats, listOf(G, D, Em, C))
        val pcm = s.write(tmp.newFile())
        fun matched(det: List<Long>, truth: List<Double>) = truth.count { t -> det.any { abs(it / 1000.0 - t) <= 0.020 } }

        val full = DefaultAudioAnalyzer().trackBeats(pcm, 121.0)
        val inner = beats.toList().subList(4, beats.size - 4)
        assertTrue("matched ${matched(full, inner)}/${inner.size}", matched(full, inner) >= inner.size * 0.9)

        // Tapping half notes: one beat every two, still on the audio.
        val half = DefaultAudioAnalyzer().trackBeats(pcm, 60.5)
        assertTrue("half count ${half.size}", half.size in beats.size / 2 - 4..beats.size / 2 + 4)
        assertTrue("half matched ${matched(half, inner)}", matched(half, inner) >= inner.size / 2 * 0.85)
    }

    @Test fun keyMajor() = runTest(timeout = 2.minutes) {
        val s = Synth(40.0, seed = 3)
        val beats = rampBeats(0.5, 76, 120.0, 120.0)
        band(s, beats, listOf(G, D, Em, C))
        assertEquals("Sol maggiore", analyze(s).key)
    }

    @Test fun keyMinor() = runTest(timeout = 2.minutes) {
        val s = Synth(40.0, seed = 4)
        val beats = rampBeats(0.5, 76, 120.0, 120.0)
        band(s, beats, listOf(Am, Dm, E, Am))
        assertEquals("La minore", analyze(s).key)
    }

    @Test fun sectionsABAB() = runTest(timeout = 2.minutes) {
        val s = Synth(67.0, seed = 5)
        s.noise(0.002)
        val start = 1.0
        val beats = rampBeats(start, 128, 120.0, 120.0)
        for (part in 0 until 4) {
            val b = beats.copyOfRange(part * 32, part * 32 + 32)
            if (part % 2 == 0) band(s, b, listOf(Am, F, C, G), bright = false, loud = 0.5, hats = false)
            else band(s, b, listOf(D, A, Bm, G), bright = true, loud = 1.2)
        }
        val r = analyze(s)
        println("sections: " + r.sections.joinToString { "${it.name} ${it.startMs}-${it.endMs}" })
        assertEquals(0L, r.sections.first().startMs)
        assertEquals(s.buf.size * 1000L / 48000, r.sections.last().endMs)
        for (i in 1 until r.sections.size) assertEquals(r.sections[i - 1].endMs, r.sections[i].startMs)
        val expected = listOf(17.0, 33.0, 49.0)
        val bounds = r.sections.drop(1).map { it.startMs / 1000.0 }
        for (e in expected) assertTrue("boundary near $e in $bounds", bounds.any { abs(it - e) < 0.6 })
        assertTrue("no spurious boundaries: $bounds", bounds.size <= 4)
    }

    @Test fun silenceAndTinyInputs() = runTest(timeout = 1.minutes) {
        for (sec in listOf(0.01, 3.0)) {
            val r = analyze(Synth(sec))
            assertTrue(r.beats.isEmpty())
            assertEquals(null, r.key)
            assertEquals(1, r.sections.size)
            assertEquals(0L, r.sections[0].startMs)
        }
    }

    @Test fun fiveMinuteTiming() = runTest(timeout = 5.minutes) {
        val s = Synth(300.0, seed = 6)
        s.noise(0.002)
        val beats = rampBeats(2.0, 590, 119.0, 121.0)
        val parts = listOf(0, 1, 0, 1, 2, 1, 1)
        val bars = 590 / 4
        var bar = 0
        var p = 0
        while (bar < bars) {
            val len = minOf(if (parts[p % parts.size] == 2) 8 else 16, bars - bar)
            val b = beats.copyOfRange(bar * 4, (bar + len) * 4)
            when (parts[p % parts.size]) {
                0 -> band(s, b, listOf(Am, F, C, G), loud = 0.6, hats = false)
                1 -> band(s, b, listOf(F, G, C, C), bright = true, loud = 1.1)
                else -> band(s, b, listOf(Dm, E), bright = true, loud = 0.9)
            }
            bar += len; p++
        }
        val f = s.write(tmp.newFile())
        val analyzer = DefaultAudioAnalyzer()
        analyzer.analyze(f) // warm-up JIT
        val t0 = System.nanoTime()
        val r = analyzer.analyze(f)
        val ms = (System.nanoTime() - t0) / 1e6
        println("5-min analysis: ${"%.0f".format(ms)} ms, beats=${r.beats.size}, bpm=${r.bpm}, key=${r.key}")
        println("sections: " + r.sections.joinToString { "${it.name} ${it.startMs / 1000.0}-${it.endMs / 1000.0}" })
        assertTrue(ms < 20_000)
    }
}
