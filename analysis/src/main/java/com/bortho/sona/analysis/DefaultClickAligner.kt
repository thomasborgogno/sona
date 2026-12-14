package com.bortho.sona.analysis

import com.bortho.sona.analysis.dsp.crossCorrelate
import com.bortho.sona.analysis.dsp.parabolicOffset
import com.bortho.sona.analysis.dsp.streamMono
import com.bortho.sona.audio.PcmFile
import com.bortho.sona.audio.SAMPLE_RATE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Aligns an in-ear click track to the live mix: onset envelopes (1 kHz, high band emphasized),
 * coarse FFT cross-correlation at 200 Hz over +-[MAX_OFFSET_S], then a windowed 1 ms refinement whose
 * weighted median is robust to the band drifting against the click.
 */
class DefaultClickAligner : ClickAligner {

    override suspend fun suggestOffset(mix: PcmFile, click: PcmFile): OffsetSuggestion =
        withContext(Dispatchers.Default) {
            val ctx = coroutineContext
            val check = { ctx.ensureActive() }
            val m1k = onsetEnvelope(mix, check)
            val c1k = onsetEnvelope(click, check)
            if (m1k.isEmpty() || c1k.isEmpty()) return@withContext OffsetSuggestion(0, 0f)

            // coarse: 200 Hz, smoothed, local mean removed
            val m200 = coarse(m1k)
            val c200 = coarse(c1k)
            val maxLag = MAX_OFFSET_S * 200
            val minL = -min(maxLag, c200.size - 1)
            val maxL = min(maxLag, m200.size - 1)
            if (maxL < minL) return@withContext OffsetSuggestion(0, 0f)
            val r = crossCorrelate(m200, c200, minL, maxL)
            check()

            // containment tie-break: favour lags where the mix activity lies inside the click span
            val act = DoubleArray(m200.size + 1)
            val rawAct = coarseRaw(m1k)
            for (i in rawAct.indices) act[i + 1] = act[i] + rawAct[i]
            val totalAct = act[rawAct.size].coerceAtLeast(1e-9)
            fun contained(l: Int): Double {
                val a = l.coerceIn(0, rawAct.size); val b = (l + c200.size).coerceIn(0, rawAct.size)
                return (act[b] - act[a]) / totalAct
            }
            val scored = DoubleArray(r.size) { i -> r[i] * (0.9 + 0.1 * contained(i + minL)) }
            var bi = 0
            for (i in scored.indices) if (scored[i] > scored[bi]) bi = i
            val coarseLag = bi + minL

            // confidence: peak z-score and margin over the best competitor outside +-60 ms
            val mean = r.average()
            var v = 0.0
            for (x in r) v += (x - mean) * (x - mean)
            val sd = sqrt(v / r.size).coerceAtLeast(1e-12)
            val z = (r[bi] - mean) / sd
            var second = Double.NEGATIVE_INFINITY
            for (i in r.indices) if (abs(i - bi) > 12 && i > 0 && i < r.size - 1 && r[i] >= r[i - 1] && r[i] >= r[i + 1]) second = max(second, r[i])
            val margin = if (second.isFinite() && r[bi] > 0) ((r[bi] - second) / r[bi]).coerceIn(0.0, 1.0) else 1.0
            val conf = ((z - 4.0) / 12.0).coerceIn(0.0, 1.0) * (0.4 + 0.6 * (margin / 0.2).coerceAtMost(1.0))
            check()

            val fineMs = refine(m1k, c1k, coarseLag * 5.0, check)
            OffsetSuggestion(fineMs.roundToLong(), conf.toFloat())
        }

    /** Windowed 1 kHz refinement around [centerMs]; weighted median of per-window peaks. */
    private fun refine(m: FloatArray, c: FloatArray, centerMs: Double, check: () -> Unit): Double {
        val ms = smooth3(m); val cs = smooth3(c)
        val range = 30
        val center = centerMs.toInt()
        val win = 20_000
        val hop = 10_000
        val est = ArrayList<Pair<Double, Double>>()
        var start = 0
        while (start < cs.size) {
            check()
            val end = min(cs.size, start + win)
            if (end - start < 4000) break
            val corr = DoubleArray(2 * range + 1)
            var energy = 0.0
            for (t in start until end) energy += cs[t]
            if (energy > 0) {
                for (li in 0..2 * range) {
                    val l = center - range + li
                    var acc = 0.0
                    val t0 = max(start, -l); val t1 = min(end, ms.size - l)
                    for (t in t0 until t1) acc += cs[t] * ms[t + l]
                    corr[li] = acc
                }
                var b = 0
                for (i in corr.indices) if (corr[i] > corr[b]) b = i
                val avg = corr.average()
                if (b in 1 until 2 * range && corr[b] > avg) {
                    val pos = center - range + b + parabolicOffset(corr[b - 1], corr[b], corr[b + 1])
                    est.add(pos to (corr[b] - avg))
                }
            }
            start += hop
        }
        if (est.isEmpty()) return centerMs
        val sorted = est.sortedBy { it.first }
        val total = sorted.sumOf { it.second }
        var acc = 0.0
        for ((p, w) in sorted) {
            acc += w
            if (acc >= total / 2) return p
        }
        return sorted.last().first
    }

    private fun smooth3(x: FloatArray) = FloatArray(x.size) { i ->
        val a = if (i > 0) x[i - 1] else 0f
        val b = if (i + 1 < x.size) x[i + 1] else 0f
        0.25f * a + 0.5f * x[i] + 0.25f * b
    }

    private fun coarseRaw(x: FloatArray): FloatArray = FloatArray(x.size / 5) { k ->
        var s = 0f
        for (j in 0 until 5) s += x[5 * k + j]
        s
    }

    private fun coarse(x: FloatArray): FloatArray {
        val s = coarseRaw(x)
        val tri = floatArrayOf(1f, 2f, 3f, 2f, 1f)
        val sm = FloatArray(s.size) { i ->
            var acc = 0f
            for (j in -2..2) { val k = i + j; if (k in s.indices) acc += tri[j + 2] * s[k] }
            acc / 9f
        }
        // remove 1 s moving average, normalize
        val half = 100
        val prefix = DoubleArray(sm.size + 1)
        for (i in sm.indices) prefix[i + 1] = prefix[i] + sm[i]
        val out = FloatArray(sm.size) { i ->
            val a = max(0, i - half); val b = min(sm.size, i + half + 1)
            (sm[i] - (prefix[b] - prefix[a]) / (b - a)).toFloat()
        }
        var v = 0.0
        for (q in out) v += q * q
        val sd = sqrt(v / max(1, out.size)).toFloat()
        if (sd > 0) for (i in out.indices) out[i] /= sd
        return out
    }

    /** 1 kHz onset envelope: rectified rise of compressed high-band (+ half of full-band) energy. */
    private fun onsetEnvelope(pcm: PcmFile, check: () -> Unit): FloatArray {
        val block = SAMPLE_RATE / 1000
        val n = (pcm.frames / block).toInt()
        if (n <= 4) return FloatArray(0)
        val eh = FloatArray(n); val ef = FloatArray(n)
        // 2nd-order Butterworth high-pass at 2 kHz
        val k = tan(PI * 2000.0 / SAMPLE_RATE)
        val q = 1 / sqrt(2.0)
        val norm = 1 / (1 + k / q + k * k)
        val b0 = norm; val b1 = -2 * norm; val b2 = norm
        val a1 = 2 * (k * k - 1) * norm; val a2 = (1 - k / q + k * k) * norm
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        var idx = 0L
        streamMono(pcm, 48_000, check) { buf, count ->
            for (i in 0 until count) {
                val x = buf[i].toDouble()
                val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
                x2 = x1; x1 = x; y2 = y1; y1 = y
                val bi = (idx / block).toInt()
                if (bi < n) {
                    eh[bi] += (y * y).toFloat()
                    ef[bi] += (x * x).toFloat()
                }
                idx++
            }
        }
        val out = FloatArray(n)
        val ch = compress(eh); val cf = compress(ef)
        for (i in 3 until n) {
            val ph = max(ch[i - 1], max(ch[i - 2], ch[i - 3]))
            val pf = max(cf[i - 1], max(cf[i - 2], cf[i - 3]))
            out[i] = max(0f, ch[i] - ph) + 0.5f * max(0f, cf[i] - pf)
        }
        return out
    }

    private fun compress(e: FloatArray): FloatArray {
        var mean = 0.0
        for (v in e) mean += v
        mean /= e.size
        val ref = (mean * 0.01).coerceAtLeast(1e-12)
        return FloatArray(e.size) { ln(1.0 + e[it] / ref).toFloat() }
    }

    private companion object {
        const val MAX_OFFSET_S = 90
    }
}
