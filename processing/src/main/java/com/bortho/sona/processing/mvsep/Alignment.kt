package com.bortho.sona.processing.mvsep

import com.bortho.sona.audio.PcmFile
import com.bortho.sona.processing.pcm.PcmRandomAccess
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Estimates a constant time offset between a separated stem and the mix it came from, by FFT cross-correlation
 * of mono downmixes over a few windows. A stem is part of the mix, so the correlation peaks at the true lag.
 */
object Alignment {
    private const val WINDOW = 1 shl 17 // ~2.7 s at 48 kHz

    /**
     * Returns d such that stem[n + d] lines up with mix[n] (d > 0: stem is late), or 0 when no consistent offset
     * is found. Searches |d| <= [maxLag].
     */
    fun estimateOffset(mix: PcmFile, stem: PcmFile, maxLag: Int = 4800): Int {
        val total = minOf(mix.frames, stem.frames)
        if (total < WINDOW + 2L * maxLag) return 0
        val lags = mutableListOf<Int>()
        for (pos in listOf(0.2, 0.35, 0.5, 0.65, 0.8)) {
            val start = ((total - WINDOW) * pos).toLong()
            val x = mono(PcmRandomAccess.readFloats(mix.file, mix.channels, start, WINDOW), mix.channels)
            val y = mono(PcmRandomAccess.readFloats(stem.file, stem.channels, start - maxLag, WINDOW + 2 * maxLag), stem.channels)
            val lag = bestLag(x, y, maxLag) ?: continue
            lags += lag
        }
        if (lags.size < 2) return 0
        // Require a clear majority agreeing within 1 frame.
        val mode = lags.groupingBy { it }.eachCount().maxBy { it.value }.key
        val agreeing = lags.count { abs(it - mode) <= 1 }
        return if (agreeing * 2 > lags.size && agreeing >= 2) mode else 0
    }

    /**
     * x: reference window (length N); y: stem window starting maxLag frames earlier (length N + 2 maxLag).
     * Returns the lag d in [-maxLag, maxLag] maximizing sum x[n] * y[n + maxLag + d], or null if weak.
     */
    internal fun bestLag(x: FloatArray, y: FloatArray, maxLag: Int, minCorrelation: Double = 0.2): Int? {
        val n = x.size
        var size = 1
        while (size < y.size + n) size = size shl 1
        val ar = DoubleArray(size); val ai = DoubleArray(size)
        val br = DoubleArray(size); val bi = DoubleArray(size)
        var ex = 0.0
        for (i in x.indices) { ar[i] = x[i].toDouble(); ex += ar[i] * ar[i] }
        for (i in y.indices) br[i] = y[i].toDouble()
        if (ex < 1e-6) return null
        fft(ar, ai, false); fft(br, bi, false)
        // corr[k] = sum_n x[n] y[n + k]  ->  IFFT(conj(X) * Y)
        for (i in 0 until size) {
            val re = ar[i] * br[i] + ai[i] * bi[i]
            val im = ar[i] * bi[i] - ai[i] * br[i]
            ar[i] = re; ai[i] = im
        }
        fft(ar, ai, true)
        var best = Double.NEGATIVE_INFINITY
        var bestK = -1
        for (k in 0..2 * maxLag) {
            val v = ar[k]
            if (v > best) { best = v; bestK = k }
        }
        if (bestK < 0) return null
        var ey = 0.0
        for (i in bestK until bestK + n) ey += y[i].toDouble() * y[i]
        if (ey < 1e-9) return null
        val norm = best / sqrt(ex * ey)
        return if (norm >= minCorrelation) bestK - maxLag else null
    }

    private fun mono(a: FloatArray, channels: Int): FloatArray {
        if (channels == 1) return a
        val n = a.size / channels
        return FloatArray(n) { i -> var s = 0f; for (c in 0 until channels) s += a[i * channels + c]; s / channels }
    }

    /** In-place iterative radix-2 FFT; inverse is scaled by 1/n. */
    internal fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = 2 * PI / len * (if (inverse) 1 else -1)
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val xr = re[b] * cr - im[b] * ci
                    val xi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) for (i in 0 until n) { re[i] /= n; im[i] /= n }
    }
}
