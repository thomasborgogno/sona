package com.bortho.sona.analysis

import com.bortho.sona.analysis.dsp.Fft
import com.bortho.sona.analysis.dsp.nextPow2
import com.bortho.sona.analysis.dsp.parabolicOffset
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Tempo estimation + Ellis-style dynamic-programming beat tracking with a time-varying period. */
internal object BeatTracker {

    class Result(val beatFrames: DoubleArray, val globalPeriod: Double)

    /** [periodHint]: beat period in frames when the tempo is known (tapped); otherwise estimated. */
    fun track(onset: FloatArray, frameRate: Double, check: () -> Unit, periodHint: Double? = null): Result {
        val n = onset.size
        if (n < frameRate * 4) return Result(DoubleArray(0), frameRate * 0.5)
        // normalize by std
        val o = DoubleArray(n)
        var m = 0.0
        for (v in onset) m += v
        m /= n
        var v2 = 0.0
        for (v in onset) v2 += (v - m) * (v - m)
        val sd = sqrt(v2 / n).takeIf { it > 1e-9 } ?: return Result(DoubleArray(0), frameRate * 0.5)
        for (i in 0 until n) o[i] = onset[i] / sd

        val period = periodHint ?: globalPeriod(o, frameRate)
        check()
        val local = localPeriods(o, period, frameRate, check)
        check()

        // local score: onset smoothed with a gaussian of width period/32
        val gHalf = period.roundToInt()
        val g = DoubleArray(2 * gHalf + 1) { val x = (it - gHalf) * 32.0 / period; exp(-0.5 * x * x) }
        val score = DoubleArray(n)
        for (i in 0 until n) {
            var acc = 0.0
            val a = max(0, i - gHalf); val b = min(n - 1, i + gHalf)
            for (j in a..b) acc += o[j] * g[j - i + gHalf]
            score[i] = acc
        }
        check()

        val tightness = 100.0
        val cum = DoubleArray(n)
        val back = IntArray(n) { -1 }
        for (t in 0 until n) {
            if (t and 4095 == 0) check()
            val p = local[t]
            val lo = t - (2 * p).roundToInt()
            val hi = t - (p / 2).roundToInt()
            var best = Double.NEGATIVE_INFINITY
            var bi = -1
            if (hi >= 0) {
                for (tau in max(0, lo)..hi) {
                    val r = ln((t - tau) / p)
                    val s = cum[tau] - tightness * r * r
                    if (s > best) { best = s; bi = tau }
                }
            }
            cum[t] = score[t] + if (bi >= 0) best else 0.0
            back[t] = bi
        }
        // final beat: best cumulative score among the last period
        val p0 = local[n - 1]
        var end = n - 1
        var bestEnd = Double.NEGATIVE_INFINITY
        for (t in max(0, n - 1 - p0.roundToInt())..n - 1) if (cum[t] > bestEnd) { bestEnd = cum[t]; end = t }
        val beats = ArrayList<Int>()
        var t = end
        while (t >= 0) { beats.add(t); t = back[t] }
        beats.reverse()

        // trim weak beats at both ends (silence / applause)
        var rms = 0.0
        for (b in beats) rms += score[b] * score[b]
        rms = sqrt(rms / max(1, beats.size))
        val thr = 0.15 * rms
        var first = 0
        var last = beats.size - 1
        // require a few consecutive strong-ish beats to start/stop
        fun strongAround(i: Int): Boolean {
            var c = 0
            for (k in i until min(beats.size, i + 4)) if (score[beats[k]] >= thr) c++
            return c >= 2 && score[beats[i]] >= thr * 0.5
        }
        fun strongBefore(i: Int): Boolean {
            var c = 0
            for (k in max(0, i - 3)..i) if (score[beats[k]] >= thr) c++
            return c >= 2 && score[beats[i]] >= thr * 0.5
        }
        while (first < beats.size && !strongAround(first)) first++
        while (last > first && !strongBefore(last)) last--
        if (first > last) return Result(DoubleArray(0), period)
        val out = DoubleArray(last - first + 1)
        for (i in first..last) {
            val b = beats[i]
            val frac = if (b in 1 until n - 1) parabolicOffset(score[b - 1], score[b], score[b + 1]) else 0.0
            out[i - first] = b + frac
        }
        return Result(out, period)
    }

    private fun autocorr(o: DoubleArray, maxLag: Int): DoubleArray {
        val n = o.size
        val size = nextPow2(n + maxLag + 1)
        val re = DoubleArray(size); val im = DoubleArray(size)
        for (i in 0 until n) re[i] = o[i]
        val fft = Fft(size)
        fft.transform(re, im)
        for (k in 0 until size) { re[k] = re[k] * re[k] + im[k] * im[k]; im[k] = 0.0 }
        fft.transform(re, im, inverse = true)
        return DoubleArray(maxLag + 1) { re[it] / size / (n - it).coerceAtLeast(1) }
    }

    /** Global beat period in frames (fractional), 60..200 BPM, log-gaussian prior centred on 120 BPM. */
    fun globalPeriod(o: DoubleArray, frameRate: Double): Double {
        val minLag = (frameRate * 60 / 200).toInt()
        val maxLag = (frameRate * 60 / 60).toInt() + 1
        val ac = autocorr(o, 2 * maxLag + 2)
        // remove the mean bias (onsets are non-negative)
        val base = ac.copyOfRange(minLag, 2 * maxLag + 2).sorted()[(2 * maxLag + 2 - minLag) / 4]
        fun a(l: Int) = max(0.0, ac[l] - base)
        val s = DoubleArray(maxLag + 2)
        for (l in minLag..maxLag) {
            val bpm = 60.0 * frameRate / l
            val w = exp(-0.5 * (log2(bpm / 120.0) / 0.9).let { it * it })
            s[l] = w * (a(l) + 0.5 * a(2 * l) + 0.25 * a(2 * l - 1) + 0.25 * a(2 * l + 1))
        }
        var best = minLag
        for (l in minLag..maxLag) if (s[l] > s[best]) best = l
        val frac = if (best in minLag + 1 until maxLag) parabolicOffset(s[best - 1], s[best], s[best + 1]) else 0.0
        return best + frac
    }

    /** Per-frame beat period following slow tempo drift (windowed autocorrelation around the global period). */
    private fun localPeriods(o: DoubleArray, period: Double, frameRate: Double, check: () -> Unit): DoubleArray {
        val n = o.size
        val win = (frameRate * 10).toInt()
        val hop = (frameRate * 1).toInt().coerceAtLeast(1)
        val lo = max(2, (period * 0.86).toInt())
        val hi = (period * 1.16).toInt() + 1
        val centers = ArrayList<Int>()
        val vals = ArrayList<Double>()
        var c = 0
        while (c < n) {
            check()
            val a = max(0, c - win / 2); val b = min(n, c + win / 2)
            if (b - a > 3 * hi) {
                val s = DoubleArray(hi + 2)
                for (l in lo..hi + 1) {
                    var acc = 0.0
                    for (i in a until b - l) acc += o[i] * (o[i + l] + 0.5 * (if (i + 2 * l < b) o[i + 2 * l] else 0.0))
                    val r = ln(l / period) / 0.06
                    s[l] = acc / (b - a - l) * exp(-0.5 * r * r)
                }
                var best = lo
                for (l in lo..hi) if (s[l] > s[best]) best = l
                val frac = if (best > lo) parabolicOffset(s[best - 1], s[best], s[best + 1]) else 0.0
                if (s[best] > 0) {
                    centers.add(c); vals.add(best + frac)
                }
            }
            c += hop
        }
        if (vals.isEmpty()) return DoubleArray(n) { period }
        // median smoothing
        val sm = DoubleArray(vals.size) { i ->
            val a = max(0, i - 3); val b = min(vals.size - 1, i + 3)
            vals.subList(a, b + 1).sorted()[(b - a) / 2]
        }
        val out = DoubleArray(n)
        var j = 0
        for (t in 0 until n) {
            while (j + 1 < centers.size && centers[j + 1] <= t) j++
            out[t] = when {
                t <= centers[0] -> sm[0]
                j + 1 >= centers.size -> sm[centers.size - 1]
                else -> {
                    val f = (t - centers[j]).toDouble() / (centers[j + 1] - centers[j])
                    sm[j] * (1 - f) + sm[j + 1] * f
                }
            }
        }
        return out
    }
}
