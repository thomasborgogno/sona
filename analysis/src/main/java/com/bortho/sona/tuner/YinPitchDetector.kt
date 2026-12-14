package com.bortho.sona.tuner

import com.bortho.sona.analysis.dsp.Fft
import com.bortho.sona.analysis.dsp.nextPow2
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * YIN pitch detector (de Cheveigné & Kawahara 2002) with FFT-based difference function
 * and parabolic refinement. Analyzes [windowSize] samples; integration window is windowSize/2.
 */
class YinPitchDetector(
    private val sampleRate: Int = 48_000,
    val windowSize: Int = 2048,
    private val minHz: Float = 65f,
    private val maxHz: Float = 1400f,
    private val threshold: Float = 0.15f,
) {
    private val w = windowSize / 2
    private val tauMin = (sampleRate / maxHz).toInt().coerceAtLeast(2)
    private val tauMax = (sampleRate / minHz).toInt().coerceAtMost(w - 2)
    private val n = nextPow2(windowSize + w)
    private val fft = Fft(n)
    private val ar = DoubleArray(n); private val ai = DoubleArray(n)
    private val br = DoubleArray(n); private val bi = DoubleArray(n)
    private val d = DoubleArray(tauMax + 2)

    /** Frequency in Hz of the first [windowSize] samples, or null if unvoiced. */
    fun detect(x: FloatArray): Float? {
        require(x.size >= windowSize)
        java.util.Arrays.fill(ar, 0.0); java.util.Arrays.fill(ai, 0.0)
        java.util.Arrays.fill(br, 0.0); java.util.Arrays.fill(bi, 0.0)
        for (i in 0 until windowSize) ar[i] = x[i].toDouble()
        for (i in 0 until w) br[i] = x[i].toDouble()
        fft.transform(ar, ai); fft.transform(br, bi)
        for (k in 0 until n) {
            val r = ar[k] * br[k] + ai[k] * bi[k]
            val im = ai[k] * br[k] - ar[k] * bi[k]
            ar[k] = r; ai[k] = im
        }
        fft.transform(ar, ai, inverse = true) // ar[tau]*n = sum_j x[j] x[j+tau], j < w
        // energy terms via prefix sums
        val pre = DoubleArray(windowSize + 1)
        for (i in 0 until windowSize) pre[i + 1] = pre[i] + x[i].toDouble() * x[i]
        val e0 = pre[w]
        if (e0 < 1e-9) return null
        d[0] = 0.0
        var running = 0.0
        val dn = DoubleArray(tauMax + 2)
        dn[0] = 1.0
        for (tau in 1..tauMax + 1) {
            val etau = pre[tau + w] - pre[tau]
            d[tau] = (e0 + etau - 2 * ar[tau] / n).coerceAtLeast(0.0)
            running += d[tau]
            dn[tau] = if (running > 0) d[tau] * tau / running else 1.0
        }
        var tau = tauMin
        var found = -1
        while (tau <= tauMax) {
            if (dn[tau] < threshold) {
                while (tau + 1 <= tauMax && dn[tau + 1] < dn[tau]) tau++
                found = tau
                break
            }
            tau++
        }
        if (found < 0) {
            // fall back to the global minimum if it is reasonably periodic
            var b = tauMin
            for (t in tauMin..tauMax) if (dn[t] < dn[b]) b = t
            if (dn[b] > 0.35) return null
            found = b
        }
        val t = found
        val shift = if (t in 1 until tauMax + 1) {
            val a = dn[t - 1]; val b = dn[t]; val c = dn[t + 1]
            val den = a - 2 * b + c
            if (den > 0) (0.5 * (a - c) / den).coerceIn(-0.5, 0.5) else 0.0
        } else 0.0
        return (sampleRate / (t + shift)).toFloat()
    }
}

/** Italian note naming (Do..Si, sharps as #, scientific octave: A4 = La4, low E = Mi2). */
object NoteNames {
    private val NAMES = arrayOf("Do", "Do#", "Re", "Re#", "Mi", "Fa", "Fa#", "Sol", "Sol#", "La", "La#", "Si")

    /** Returns (name with octave, cents from nearest note). */
    fun fromFrequency(hz: Float, a4: Float = 440f): Pair<String, Float> {
        val midiF = 69.0 + 12.0 * ln(hz.toDouble() / a4) / ln(2.0)
        val midi = midiF.roundToInt()
        val cents = ((midiF - midi) * 100).toFloat()
        val octave = floor(midi / 12.0).toInt() - 1
        return NAMES[((midi % 12) + 12) % 12] + octave to cents
    }
}
