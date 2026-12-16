package com.bortho.sona.data

import com.bortho.sona.analysis.Beat
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Manual corrections of a song's beat grid (the metronome, bar navigation, pre/post-roll all follow it).
 * Pure functions: each returns a new list of beats, sorted, inside [0, durationMs).
 */
object BeatGrid {
    /** Beats per bar of the grid (largest beat number, 4 without a grid). */
    fun beatsPerBar(beats: List<Beat>): Int = (beats.maxOfOrNull { it.beatInBar } ?: 4).coerceIn(1, 12)

    fun medianIntervalMs(beats: List<Beat>): Double? {
        if (beats.size < 2) return null
        val d = beats.zipWithNext { a, b -> (b.timeMs - a.timeMs).toDouble() }.sorted()
        return d[d.size / 2]
    }

    fun bpm(beats: List<Beat>): Double? = medianIntervalMs(beats)?.takeIf { it > 0 }?.let { 60_000.0 / it }

    /** True when the beats are evenly spaced (a constant-tempo grid, e.g. after [regular]). */
    fun isRegular(beats: List<Beat>): Boolean {
        val m = medianIntervalMs(beats) ?: return false
        return beats.zipWithNext { a, b -> b.timeMs - a.timeMs }.all { abs(it - m) <= 2.0 }
    }

    /** Numbers the beats so that the beat nearest [atMs] is beat 1, keeping the beat positions. */
    fun setDownbeat(beats: List<Beat>, atMs: Long, beatsPerBar: Int = beatsPerBar(beats)): List<Beat> {
        if (beats.isEmpty()) return beats
        val j = beats.indices.minBy { abs(beats[it].timeMs - atMs) }
        return renumber(beats, j, beatsPerBar)
    }

    /** Changes the beats per bar, keeping the first downbeat where it is. */
    fun withBeatsPerBar(beats: List<Beat>, beatsPerBar: Int): List<Beat> =
        renumber(beats, firstDownbeat(beats), beatsPerBar.coerceIn(1, 12))

    /** Twice as many beats (a beat in the middle of each interval); downbeats stay. For a tempo detected at half speed. */
    fun doubleTempo(beats: List<Beat>): List<Beat> {
        if (beats.size < 2) return beats
        val anchor = beats[firstDownbeat(beats)].timeMs
        val times = buildList {
            for (i in beats.indices) {
                add(beats[i].timeMs)
                if (i + 1 < beats.size) add((beats[i].timeMs + beats[i + 1].timeMs) / 2)
            }
        }
        val out = times.map { Beat(it, 0) }
        return renumber(out, out.indexOfFirst { it.timeMs == anchor }.coerceAtLeast(0), beatsPerBar(beats))
    }

    /** Every other beat (keeping the downbeats). For a tempo detected at double speed. */
    fun halveTempo(beats: List<Beat>): List<Beat> {
        if (beats.size < 4) return beats
        val j = firstDownbeat(beats)
        val kept = beats.filterIndexed { i, _ -> (i - j) % 2 == 0 }
        return renumber(kept, kept.indexOfFirst { it.timeMs == beats[j].timeMs }.coerceAtLeast(0), beatsPerBar(beats))
    }

    /** Moves the whole grid by [deltaMs] (beats pushed outside the song are dropped). */
    fun shift(beats: List<Beat>, deltaMs: Long, durationMs: Long): List<Beat> =
        beats.map { it.copy(timeMs = it.timeMs + deltaMs) }.filter { it.timeMs in 0 until durationMs }

    /** Constant-tempo grid: a beat every [periodMs] through [anchorMs] (a downbeat), over the whole song. */
    fun regular(periodMs: Double, anchorMs: Double, beatsPerBar: Int, durationMs: Long): List<Beat> {
        require(periodMs > 0)
        val first = kotlin.math.ceil(-anchorMs / periodMs).toLong()
        val out = mutableListOf<Beat>()
        var k = first
        while (true) {
            val t = (anchorMs + k * periodMs).roundToLong()
            if (t >= durationMs) break
            if (t >= 0) out += Beat(t, Math.floorMod(k, beatsPerBar.toLong()).toInt() + 1)
            k++
        }
        return out
    }

    /**
     * Fits a constant tempo to detected beats, robust to jitter and to missed or extra beats: each beat gets its slot
     * number from the interval to the previous one (so one error doesn't shift the rest), then least squares
     * t = t0 + slot * period. Returns (periodMs, anchorMs) with the anchor on the slot most detected downbeats fall
     * on, or null with too few beats.
     */
    fun fitRegular(beats: List<Beat>): Pair<Double, Double>? {
        var period = medianIntervalMs(beats) ?: return null
        if (beats.size < 4 || period <= 0) return null
        var slots = LongArray(0); var used = emptyList<Beat>(); var t0 = beats.first().timeMs.toDouble()
        repeat(3) {
            val ks = ArrayList<Long>(); val bs = ArrayList<Beat>()
            var k = 0L; var prev = beats.first()
            ks += 0; bs += prev
            for (b in beats.drop(1)) {
                val step = Math.round((b.timeMs - prev.timeMs) / period)
                if (step <= 0) continue  // an extra beat right after the previous one: skip it
                k += step; ks += k; bs += b; prev = b
            }
            val mk = ks.average(); val mt = bs.map { it.timeMs.toDouble() }.average()
            var sxy = 0.0; var sxx = 0.0
            for (i in ks.indices) { val dk = ks[i] - mk; sxy += dk * (bs[i].timeMs - mt); sxx += dk * dk }
            if (sxx <= 0) return null
            period = sxy / sxx; t0 = mt - period * mk
            slots = ks.toLongArray(); used = bs
        }
        val bpb = beatsPerBar(beats)
        val votes = IntArray(bpb)
        used.forEachIndexed { i, b -> if (b.beatInBar == 1) votes[Math.floorMod(slots[i], bpb.toLong()).toInt()]++ }
        val r = votes.indices.maxBy { votes[it] }
        return period to (t0 + r * period)
    }

    /**
     * Steadier grid that still follows the band's tempo changes (songs played without a click): each beat is moved
     * onto a straight line fitted to its [window] neighbours on each side. Missed beats are filled in, extra ones
     * dropped; the downbeat goes where most detected downbeats fall (fix it with [setDownbeat] if needed).
     */
    fun smooth(beats: List<Beat>, durationMs: Long, window: Int = 8): List<Beat> {
        val period = medianIntervalMs(beats) ?: return beats
        if (beats.size < 4 || period <= 0) return beats
        val ks = ArrayList<Long>(); val ts = ArrayList<Double>(); val down = ArrayList<Boolean>()
        var k = 0L; var prev = beats.first()
        ks += 0; ts += prev.timeMs.toDouble(); down += prev.beatInBar == 1
        for (b in beats.drop(1)) {
            val step = Math.round((b.timeMs - prev.timeMs) / period)
            if (step <= 0) continue
            k += step; ks += k; ts += b.timeMs.toDouble(); down += b.beatInBar == 1; prev = b
        }
        val bpb = beatsPerBar(beats)
        val votes = IntArray(bpb)
        ks.indices.filter { down[it] }.forEach { votes[Math.floorMod(ks[it], bpb.toLong()).toInt()]++ }
        val r = votes.indices.maxBy { votes[it] }
        val out = ArrayList<Beat>()
        var i = 0
        for (slot in 0..ks.last()) {
            while (i + 1 < ks.size && kotlin.math.abs(ks[i + 1] - slot) <= kotlin.math.abs(ks[i] - slot)) i++
            val lo = (i - window).coerceAtLeast(0); val hi = (i + window).coerceAtMost(ks.lastIndex)
            var mk = 0.0; var mt = 0.0
            for (j in lo..hi) { mk += ks[j]; mt += ts[j] }
            val n = hi - lo + 1; mk /= n; mt /= n
            var sxy = 0.0; var sxx = 0.0
            for (j in lo..hi) { val dk = ks[j] - mk; sxy += dk * (ts[j] - mt); sxx += dk * dk }
            val p = if (sxx > 0) sxy / sxx else period
            val t = (mt + p * (slot - mk)).roundToLong()
            if (t in 0 until durationMs) out += Beat(t, Math.floorMod(slot - r, bpb.toLong()).toInt() + 1)
        }
        return out
    }

    /** Standard deviation of the beat intervals (ms): how far the detected grid is from a steady tempo. */
    fun jitterMs(beats: List<Beat>): Double {
        val d = beats.zipWithNext { a, b -> (b.timeMs - a.timeMs).toDouble() }
        if (d.size < 2) return 0.0
        val m = d.average()
        return sqrt(d.sumOf { (it - m) * (it - m) } / d.size)
    }

    private fun firstDownbeat(beats: List<Beat>): Int = beats.indexOfFirst { it.beatInBar == 1 }.coerceAtLeast(0)

    private fun renumber(beats: List<Beat>, downbeatIndex: Int, beatsPerBar: Int): List<Beat> =
        beats.mapIndexed { i, b -> b.copy(beatInBar = Math.floorMod(i - downbeatIndex, beatsPerBar) + 1) }
}
