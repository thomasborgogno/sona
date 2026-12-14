package com.bortho.sona.analysis

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Beat-synchronous features. Arrays indexed by beat. */
internal class BeatFeatures(
    val chroma: Array<DoubleArray>, // L2-normalized
    val lowOnset: DoubleArray,
    val mel: Array<DoubleArray>, // mean log-mel (dB)
    val energyDb: DoubleArray,
    val centroid: DoubleArray,
)

internal fun cosine(a: DoubleArray, b: DoubleArray): Double {
    var d = 0.0; var na = 0.0; var nb = 0.0
    for (i in a.indices) { d += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
    return if (na <= 0 || nb <= 0) 0.0 else d / sqrt(na * nb)
}

internal fun zscore(x: DoubleArray): DoubleArray {
    if (x.isEmpty()) return x
    val m = x.average()
    var v = 0.0
    for (a in x) v += (a - m) * (a - m)
    val sd = sqrt(v / x.size).takeIf { it > 1e-9 } ?: 1.0
    return DoubleArray(x.size) { (x[it] - m) / sd }
}

internal fun median(x: DoubleArray): Double {
    if (x.isEmpty()) return 0.0
    val s = x.sorted()
    return if (s.size % 2 == 1) s[s.size / 2] else 0.5 * (s[s.size / 2 - 1] + s[s.size / 2])
}

/** Meter + bar phase. Returns beatInBar (1-based) per beat. */
internal object DownbeatDetector {

    fun detect(f: BeatFeatures): IntArray {
        val n = f.lowOnset.size
        if (n == 0) return IntArray(0)
        if (n < 8) return IntArray(n) { it % 4 + 1 }
        val change = DoubleArray(n) { i ->
            if (i < 1) 0.0 else {
                val a = DoubleArray(12); val b = DoubleArray(12)
                for (k in max(0, i - 2) until i) for (c in 0 until 12) a[c] += f.chroma[k][c]
                for (k in i until min(n, i + 2)) for (c in 0 until 12) b[c] += f.chroma[k][c]
                1.0 - cosine(a, b)
            }
        }
        val zl = zscore(f.lowOnset)
        val zc = zscore(change)
        val d = DoubleArray(n) { zl[it] + 1.5 * zc[it] }
        val (path4, c4) = viterbi(d, 4)
        val (path3, c3) = viterbi(d, 3)
        // 3/4 only when clearly better
        val path = if (c3 > 1.5 * c4 && c3 > 0.8) path3 else path4
        return IntArray(n) { path[it] + 1 }
    }

    /** States = position in bar; advancing is free, re-phasing costs. Returns path and downbeat contrast. */
    private fun viterbi(d: DoubleArray, m: Int): Pair<IntArray, Double> {
        val n = d.size
        val penalty = 6.0
        val score = Array(n) { DoubleArray(m) }
        val back = Array(n) { IntArray(m) }
        for (s in 0 until m) score[0][s] = if (s == 0) d[0] else 0.0
        for (i in 1 until n) {
            for (s in 0 until m) {
                val natural = (s - 1 + m) % m
                var best = score[i - 1][natural]; var bi = natural
                for (p in 0 until m) if (p != natural) {
                    val v = score[i - 1][p] - penalty
                    if (v > best) { best = v; bi = p }
                }
                score[i][s] = best + if (s == 0) d[i] else 0.0
                back[i][s] = bi
            }
        }
        var s = (0 until m).maxBy { score[n - 1][it] }
        val path = IntArray(n)
        for (i in n - 1 downTo 0) { path[i] = s; s = back[i][s] }
        var on = 0.0; var nOn = 0; var off = 0.0; var nOff = 0
        for (i in 0 until n) if (path[i] == 0) { on += d[i]; nOn++ } else { off += d[i]; nOff++ }
        val contrast = (if (nOn > 0) on / nOn else 0.0) - (if (nOff > 0) off / nOff else 0.0)
        return path to contrast
    }
}

/** Bar-level self-similarity segmentation and labelling. */
internal object SectionSegmenter {

    class Segment(val startBar: Int, val endBar: Int, var name: String = "")

    /**
     * [barBeats]: beat index of each downbeat (bar k spans barBeats[k] until barBeats[k+1]).
     * Returns segments in bar indices covering 0..barCount.
     */
    fun segment(f: BeatFeatures, barBeats: IntArray, check: () -> Unit): List<Segment> {
        val nb = barBeats.size - 1
        if (nb < 1) return emptyList()
        if (nb < 8) return listOf(Segment(0, nb, "Strofa"))
        // bar features
        val chroma = Array(nb) { DoubleArray(12) }
        val mel = Array(nb) { DoubleArray(f.mel[0].size) }
        val loud = DoubleArray(nb)
        val cent = DoubleArray(nb)
        for (k in 0 until nb) {
            val a = barBeats[k]; val b = barBeats[k + 1]
            for (i in a until b) {
                for (c in 0 until 12) chroma[k][c] += f.chroma[i][c]
                for (c in mel[k].indices) mel[k][c] += f.mel[i][c] / (b - a)
                loud[k] += f.energyDb[i] / (b - a)
                cent[k] += f.centroid[i] / (b - a)
            }
        }
        val mfcc = Array(nb) { dctMfcc(mel[it], 13) }
        // z-score each MFCC dimension across bars
        for (c in 0 until 13) {
            val z = zscore(DoubleArray(nb) { mfcc[it][c] })
            for (k in 0 until nb) mfcc[k][c] = z[k]
        }
        val zl = zscore(loud)
        check()
        // distance components
        val dc = Array(nb) { DoubleArray(nb) }
        val dt = Array(nb) { DoubleArray(nb) }
        val dl = Array(nb) { DoubleArray(nb) }
        for (i in 0 until nb) for (j in i + 1 until nb) {
            val c = 1.0 - cosine(chroma[i], chroma[j])
            var e = 0.0
            for (q in 0 until 13) { val x = mfcc[i][q] - mfcc[j][q]; e += x * x }
            val t = sqrt(e / 13)
            val l = abs(zl[i] - zl[j])
            dc[i][j] = c; dc[j][i] = c; dt[i][j] = t; dt[j][i] = t; dl[i][j] = l; dl[j][i] = l
        }
        fun medOff(m: Array<DoubleArray>): Double {
            val v = ArrayList<Double>()
            for (i in 0 until nb) for (j in i + 1 until nb) v.add(m[i][j])
            return median(v.toDoubleArray()).takeIf { it > 1e-9 } ?: 1.0
        }
        val mc = medOff(dc); val mt = medOff(dt); val ml = medOff(dl)
        val dist = Array(nb) { i -> DoubleArray(nb) { j -> (dc[i][j] / mc + dt[i][j] / mt + 0.5 * dl[i][j] / ml) / 2.5 } }
        check()

        // multi-scale Foote novelty at bar boundaries b = 1..nb-1 (boundary before bar b)
        val nov = DoubleArray(nb + 1)
        for (kHalf in intArrayOf(4, 8)) {
            val raw = DoubleArray(nb + 1)
            for (b in 1 until nb) {
                var cross = 0.0; var wc = 0.0; var same = 0.0; var ws = 0.0
                for (i in -kHalf until kHalf) {
                    val ii = b + i
                    if (ii < 0 || ii >= nb) continue
                    for (j in -kHalf until kHalf) {
                        val jj = b + j
                        if (jj < 0 || jj >= nb || ii == jj) continue
                        val g = gauss(i + 0.5, kHalf) * gauss(j + 0.5, kHalf)
                        if ((i < 0) != (j < 0)) { cross += g * dist[ii][jj]; wc += g } else { same += g * dist[ii][jj]; ws += g }
                    }
                }
                raw[b] = if (wc > 0 && ws > 0) cross / wc - same / ws else 0.0
            }
            val mx = raw.max()
            if (mx > 0) for (b in raw.indices) nov[b] += max(0.0, raw[b]) / mx * 0.5
        }
        // relative novelty above the median
        val inner = nov.copyOfRange(1, nb)
        val med = median(inner)
        val top = inner.maxOrNull() ?: 0.0
        val rel = DoubleArray(nb + 1) { if (it in 1 until nb && top > med) max(0.0, (nov[it] - med) / (top - med)) else 0.0 }
        // DP over boundaries with a length prior (multiples of 4 bars, min 4 bars)
        val lambda = 0.55
        fun lenScore(len: Int, edge: Boolean): Double {
            val minLen = if (edge) 2 else 4
            if (len < minLen) return Double.NEGATIVE_INFINITY
            var s = -lambda
            if (len % 4 == 0) s += 0.35
            if (len % 8 == 0) s += 0.15
            if (len < 4) s -= 0.2
            return s
        }
        val best = DoubleArray(nb + 1) { Double.NEGATIVE_INFINITY }
        val prev = IntArray(nb + 1) { -1 }
        best[0] = 0.0
        for (e in 1..nb) {
            for (s in 0 until e) {
                if (best[s] == Double.NEGATIVE_INFINITY) continue
                val ls = lenScore(e - s, s == 0 || e == nb)
                if (ls == Double.NEGATIVE_INFINITY) continue
                val v = best[s] + ls + (if (e < nb) rel[e] else 0.0)
                if (v > best[e]) { best[e] = v; prev[e] = s }
            }
        }
        val bounds = ArrayList<Int>()
        var e = nb
        if (prev[nb] < 0) return listOf(Segment(0, nb))
        while (e > 0) { bounds.add(e); e = prev[e] }
        bounds.add(0)
        bounds.reverse()
        val segs = (0 until bounds.size - 1).map { Segment(bounds[it], bounds[it + 1]) }
        check()
        name(segs, dist, loud, cent)
        return segs
    }

    private fun gauss(x: Double, half: Int): Double { val s = half / 2.0; return exp(-0.5 * (x / s) * (x / s)) }

    private fun dctMfcc(logMel: DoubleArray, n: Int): DoubleArray {
        val m = logMel.size
        // skip c0 (overall level, handled by loudness)
        return DoubleArray(n) { q ->
            var acc = 0.0
            for (k in 0 until m) acc += logMel[k] * cos(PI * (q + 1) * (k + 0.5) / m)
            acc
        }
    }

    private fun segDistance(a: Segment, b: Segment, dist: Array<DoubleArray>): Double {
        val la = a.endBar - a.startBar; val lb = b.endBar - b.startBar
        val len = min(la, lb)
        var bestD = Double.MAX_VALUE
        // align starts, align ends
        for (mode in 0..1) {
            val oa = if (mode == 0) a.startBar else a.endBar - len
            val ob = if (mode == 0) b.startBar else b.endBar - len
            var s = 0.0
            for (k in 0 until len) s += dist[oa + k][ob + k]
            bestD = min(bestD, s / len)
        }
        return bestD
    }

    private fun name(segs: List<Segment>, dist: Array<DoubleArray>, loud: DoubleArray, cent: DoubleArray) {
        val n = segs.size
        if (n == 1) { segs[0].name = "Strofa"; return }
        val nb = dist.size
        val all = ArrayList<Double>()
        for (i in 0 until nb) for (j in i + 2 until nb) all.add(dist[i][j])
        val thr = 0.6 * median(all.toDoubleArray())
        // greedy clustering with average linkage
        val label = IntArray(n) { -1 }
        val clusters = ArrayList<MutableList<Int>>()
        for (i in 0 until n) {
            var bestC = -1; var bestD = Double.MAX_VALUE
            for ((c, members) in clusters.withIndex()) {
                val d = members.map { segDistance(segs[i], segs[it], dist) }.average()
                if (d < bestD) { bestD = d; bestC = c }
            }
            if (bestC >= 0 && bestD < thr) { label[i] = bestC; clusters[bestC].add(i) } else {
                label[i] = clusters.size; clusters.add(mutableListOf(i))
            }
        }
        val segLoud = DoubleArray(n) { i -> (segs[i].startBar until segs[i].endBar).map { loud[it] }.average() }
        val zc = zscore(cent)
        val segCent = DoubleArray(n) { i -> (segs[i].startBar until segs[i].endBar).map { zc[it] }.average() }
        val medLoud = median(loud)
        val count = IntArray(clusters.size) { clusters[it].size }
        val names = arrayOfNulls<String>(n)
        val len0 = segs[0].endBar - segs[0].startBar
        if ((count[label[0]] == 1 || len0 <= 4) && segLoud[0] < medLoud) names[0] = "Intro"
        val lastLen = segs[n - 1].endBar - segs[n - 1].startBar
        if (n >= 3 && (count[label[n - 1]] == 1 || lastLen <= 4 || segLoud[n - 1] < medLoud - 3)) names[n - 1] = "Finale"
        val repeated = clusters.indices.filter { count[it] >= 2 }
        if (repeated.isNotEmpty()) {
            val chorus = repeated.maxBy { c -> clusters[c].map { segLoud[it] }.average() + 0.1 * count[c] }
            for (i in 0 until n) if (names[i] == null && count[label[i]] >= 2) {
                names[i] = if (label[i] == chorus) "Ritornello" else "Strofa"
            }
        }
        for (i in 0 until n) if (names[i] == null) {
            names[i] = when {
                segCent[i] > 0.6 && segLoud[i] >= medLoud - 1.0 -> "Assolo"
                repeated.isNotEmpty() -> "Bridge"
                segLoud[i] >= medLoud -> "Ritornello"
                else -> "Strofa"
            }
        }
        for (i in 0 until n) segs[i].name = names[i]!!
    }
}
