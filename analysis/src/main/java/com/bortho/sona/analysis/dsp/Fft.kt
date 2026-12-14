package com.bortho.sona.analysis.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** In-place iterative radix-2 complex FFT of size [n] (power of two). Not thread-safe to share across threads only if mutated; tables are read-only. */
internal class Fft(val n: Int) {
    private val cosT = DoubleArray(n / 2)
    private val sinT = DoubleArray(n / 2)
    private val rev = IntArray(n)

    init {
        require(n >= 2 && n and (n - 1) == 0) { "FFT size must be a power of two: $n" }
        for (i in 0 until n / 2) {
            val a = -2.0 * PI * i / n
            cosT[i] = cos(a)
            sinT[i] = sin(a)
        }
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) rev[i] = Integer.reverse(i) ushr (32 - bits)
    }

    /** Forward transform (e^-i). With [inverse] uses e^+i and does NOT scale by 1/n. */
    fun transform(re: DoubleArray, im: DoubleArray, inverse: Boolean = false) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        val sign = if (inverse) -1.0 else 1.0
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var start = 0
            while (start < n) {
                var k = 0
                for (j in start until start + half) {
                    val wr = cosT[k]
                    val wi = sign * sinT[k]
                    val l = j + half
                    val tr = re[l] * wr - im[l] * wi
                    val ti = re[l] * wi + im[l] * wr
                    re[l] = re[j] - tr
                    im[l] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    k += step
                }
                start += size
            }
            size *= 2
        }
    }
}

/** Real-input FFT of size [n] computed with an n/2 complex FFT. Single-threaded use (owns scratch buffers). */
internal class RealFft(val n: Int) {
    private val half = n / 2
    private val fft = Fft(half)
    private val re = DoubleArray(half)
    private val im = DoubleArray(half)
    private val wr = DoubleArray(half + 1) { cos(-2.0 * PI * it / n) }
    private val wi = DoubleArray(half + 1) { sin(-2.0 * PI * it / n) }

    /** Writes |X[k]|^2 for k in 0..n/2 into [out] (size >= n/2+1). [x] has n samples. */
    fun powerSpectrum(x: FloatArray, out: FloatArray) {
        for (k in 0 until half) {
            re[k] = x[2 * k].toDouble()
            im[k] = x[2 * k + 1].toDouble()
        }
        fft.transform(re, im)
        for (k in 0..half) {
            val a = if (k == half) 0 else k
            val b = if (k == 0) 0 else half - k
            val zr = re[a]; val zi = im[a]
            val cr = re[b]; val ci = -im[b] // conj(Z[half-k])
            val er = (zr + cr) * 0.5; val ei = (zi + ci) * 0.5
            // (Z - conj)/(2i)
            val dr = zr - cr; val di = zi - ci
            val or = di * 0.5; val oi = -dr * 0.5
            val xr = er + wr[k] * or - wi[k] * oi
            val xi = ei + wr[k] * oi + wi[k] * or
            out[k] = (xr * xr + xi * xi).toFloat()
        }
    }
}

internal fun nextPow2(v: Int): Int {
    var n = 1
    while (n < v) n = n shl 1
    return n
}

internal fun hann(n: Int): FloatArray = FloatArray(n) { (0.5 - 0.5 * cos(2.0 * PI * it / n)).toFloat() }

/** Cross-correlation r[L] = sum_t b[t] * a[t+L] for L in [minLag, maxLag], via FFT. */
internal fun crossCorrelate(a: FloatArray, b: FloatArray, minLag: Int, maxLag: Int): DoubleArray {
    val n = nextPow2(a.size + b.size + 1)
    val ar = DoubleArray(n); val ai = DoubleArray(n)
    val br = DoubleArray(n); val bi = DoubleArray(n)
    for (i in a.indices) ar[i] = a[i].toDouble()
    for (i in b.indices) br[i] = b[i].toDouble()
    val fft = Fft(n)
    fft.transform(ar, ai)
    fft.transform(br, bi)
    for (k in 0 until n) {
        // A * conj(B)
        val r = ar[k] * br[k] + ai[k] * bi[k]
        val i = ai[k] * br[k] - ar[k] * bi[k]
        ar[k] = r; ai[k] = i
    }
    fft.transform(ar, ai, inverse = true)
    val out = DoubleArray(maxLag - minLag + 1)
    for (l in minLag..maxLag) {
        val idx = ((l % n) + n) % n
        out[l - minLag] = ar[idx] / n
    }
    return out
}

/** Parabolic interpolation of the peak at index i; returns fractional offset in [-0.5, 0.5]. */
internal fun parabolicOffset(ym: Double, y0: Double, yp: Double): Double {
    val d = ym - 2 * y0 + yp
    if (d >= 0.0) return 0.0
    return (0.5 * (ym - yp) / d).coerceIn(-0.5, 0.5)
}
