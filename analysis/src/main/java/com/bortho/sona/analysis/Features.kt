package com.bortho.sona.analysis

import com.bortho.sona.analysis.dsp.RealFft
import com.bortho.sona.analysis.dsp.hann
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Frame-rate spectral features from the short STFT (onsets, timbre, loudness). */
internal class SpectralFeatures(
    val sampleRate: Int,
    val hop: Int,
    val winSize: Int,
    val frames: Int,
    val melBands: Int,
    /** frames x melBands, dB. */
    val logMel: FloatArray,
    /** Onset strength (log-mel spectral flux), detrended, >= 0. */
    val onset: FloatArray,
    /** Low-band (< ~150 Hz) flux. */
    val lowOnset: FloatArray,
    /** Frame energy in dB. */
    val energyDb: FloatArray,
    /** Spectral centroid in Hz. */
    val centroid: FloatArray,
) {
    val frameRate: Double get() = sampleRate.toDouble() / hop

    /** Time (s) associated with onset frame [t] (flux between frames t-1 and t). */
    fun frameTime(t: Double): Double = (t * hop + winSize / 2.0 - hop / 2.0) / sampleRate + ONSET_LATENCY_S

    fun timeToFrame(s: Double): Double = ((s - ONSET_LATENCY_S) * sampleRate - winSize / 2.0 + hop / 2.0) / hop

    companion object {
        /** Empirical calibration of the flux peak vs. true attack time. */
        const val ONSET_LATENCY_S = 0.011
    }
}

internal fun melToHz(m: Double) = 700.0 * (10.0.pow(m / 2595.0) - 1.0)
internal fun hzToMel(f: Double) = 2595.0 * log10(1.0 + f / 700.0)

/** Triangular mel filterbank: per band (startBin, weights). */
internal class MelBank(nFft: Int, sampleRate: Int, val bands: Int, fMin: Double, fMax: Double) {
    val start = IntArray(bands)
    val weights = arrayOfNulls<FloatArray>(bands)
    val centers = DoubleArray(bands)

    init {
        val mMin = hzToMel(fMin); val mMax = hzToMel(fMax)
        val edges = DoubleArray(bands + 2) { melToHz(mMin + (mMax - mMin) * it / (bands + 1)) }
        val binHz = sampleRate.toDouble() / nFft
        for (b in 0 until bands) {
            val lo = edges[b]; val c = edges[b + 1]; val hi = edges[b + 2]
            centers[b] = c
            val k0 = max(1, floor(lo / binHz).toInt())
            val k1 = min(nFft / 2, (hi / binHz).toInt() + 1)
            val w = FloatArray(max(1, k1 - k0 + 1))
            for (k in k0..k1) {
                val f = k * binHz
                val v = when {
                    f <= lo || f >= hi -> 0.0
                    f <= c -> (f - lo) / (c - lo)
                    else -> (hi - f) / (hi - c)
                }
                if (k - k0 < w.size) w[k - k0] = v.toFloat()
            }
            // guarantee at least the nearest bin contributes for very narrow low bands
            if (w.all { it == 0f }) w[min(w.size - 1, max(0, (c / binHz).roundToInt() - k0))] = 1f
            start[b] = k0
            weights[b] = w
        }
    }
}

internal fun computeSpectralFeatures(
    x: FloatArray,
    sampleRate: Int,
    check: () -> Unit,
    progress: (Float) -> Unit,
): SpectralFeatures {
    val n = 512
    val hop = 128
    val frames = max(0, (x.size - n) / hop + 1)
    val bands = 40
    val mel = MelBank(n, sampleRate, bands, 30.0, min(5800.0, sampleRate / 2.0 - 100))
    val lowBands = mel.centers.count { it < 160.0 }.coerceAtLeast(2)
    val fft = RealFft(n)
    val win = hann(n)
    val frame = FloatArray(n)
    val pow = FloatArray(n / 2 + 1)
    val logMel = FloatArray(frames * bands)
    val energyDb = FloatArray(frames)
    val centroid = FloatArray(frames)
    val binHz = sampleRate.toDouble() / n
    var maxDb = -200f
    for (t in 0 until frames) {
        if (t and 255 == 0) {
            check(); progress(t.toFloat() / frames)
        }
        val off = t * hop
        for (i in 0 until n) frame[i] = x[off + i] * win[i]
        fft.powerSpectrum(frame, pow)
        var e = 0.0; var ce = 0.0
        for (k in 1..n / 2) {
            e += pow[k]; ce += pow[k] * k * binHz
        }
        energyDb[t] = (10 * log10(e + 1e-10)).toFloat()
        centroid[t] = if (e > 1e-9) (ce / e).toFloat() else 0f
        for (b in 0 until bands) {
            val w = mel.weights[b]!!
            val s = mel.start[b]
            var acc = 0.0
            for (j in w.indices) acc += w[j] * pow[s + j]
            val db = (10 * log10(acc + 1e-10)).toFloat()
            logMel[t * bands + b] = db
            if (db > maxDb) maxDb = db
        }
    }
    // top_db = 80 floor, as in librosa's power_to_db
    val floorDb = maxDb - 80f
    for (i in logMel.indices) if (logMel[i] < floorDb) logMel[i] = floorDb
    val flux = FloatArray(frames)
    val low = FloatArray(frames)
    for (t in 1 until frames) {
        var s = 0f; var sl = 0f
        val a = t * bands; val b = (t - 1) * bands
        for (k in 0 until bands) {
            val d = logMel[a + k] - logMel[b + k]
            if (d > 0) {
                s += d
                if (k < lowBands) sl += d
            }
        }
        flux[t] = s / bands
        low[t] = sl / lowBands
    }
    val fr = sampleRate.toDouble() / hop
    return SpectralFeatures(
        sampleRate, hop, n, frames, bands, logMel,
        detrend(flux, (fr * 0.5).toInt()), detrend(low, (fr * 0.5).toInt()), energyDb, centroid,
    )
}

/** Subtracts a centered moving average of half-width [half] and half-wave rectifies. */
internal fun detrend(x: FloatArray, half: Int): FloatArray {
    val n = x.size
    val prefix = DoubleArray(n + 1)
    for (i in 0 until n) prefix[i + 1] = prefix[i] + x[i]
    return FloatArray(n) { i ->
        val a = max(0, i - half); val b = min(n, i + half + 1)
        val m = (prefix[b] - prefix[a]) / (b - a)
        max(0.0, x[i] - m).toFloat()
    }
}

/** Frame-rate chroma (12 bins per frame, unnormalized) from spectral peaks, tuning corrected. */
internal class ChromaFeatures(val hop: Int, val winSize: Int, val sampleRate: Int, val frames: Int, val chroma: FloatArray, val tuningSemis: Double) {
    fun frameCenterTime(t: Int): Double = (t * hop + winSize / 2.0) / sampleRate
}

internal fun computeChroma(
    x: FloatArray,
    sampleRate: Int,
    check: () -> Unit,
    progress: (Float) -> Unit,
): ChromaFeatures {
    val n = 4096
    val hop = 1024
    val frames = max(0, (x.size - n) / hop + 1)
    val fft = RealFft(n)
    val win = hann(n)
    val frame = FloatArray(n)
    val pow = FloatArray(n / 2 + 1)
    val binHz = sampleRate.toDouble() / n
    val kMin = (60.0 / binHz).toInt().coerceAtLeast(2)
    val kMax = min(n / 2 - 2, (2200.0 / binHz).toInt())
    // peaks: (frame, midi pitch, amplitude)
    var cap = 1 shl 16
    var pf = IntArray(cap); var pp = FloatArray(cap); var pa = FloatArray(cap)
    var np = 0
    val mag = FloatArray(n / 2 + 1)
    for (t in 0 until frames) {
        if (t and 63 == 0) {
            check(); progress(t.toFloat() / frames)
        }
        val off = t * hop
        for (i in 0 until n) frame[i] = x[off + i] * win[i]
        fft.powerSpectrum(frame, pow)
        var mx = 0f
        for (k in kMin - 1..kMax + 1) {
            mag[k] = sqrt(pow[k]); if (mag[k] > mx) mx = mag[k]
        }
        if (mx <= 1e-6f) continue
        val thr = mx * 0.01f
        for (k in kMin..kMax) {
            val m = mag[k]
            if (m > thr && m > mag[k - 1] && m >= mag[k + 1]) {
                // parabolic interpolation on log magnitude
                val a = ln(mag[k - 1] + 1e-12); val b = ln(m + 1e-12); val c = ln(mag[k + 1] + 1e-12)
                val den = a - 2 * b + c
                val delta = if (den < 0) (0.5 * (a - c) / den).coerceIn(-0.5, 0.5) else 0.0
                val f = (k + delta) * binHz
                val midi = 69.0 + 12.0 * log2(f / 440.0)
                if (np == cap) {
                    cap *= 2
                    pf = pf.copyOf(cap); pp = pp.copyOf(cap); pa = pa.copyOf(cap)
                }
                pf[np] = t; pp[np] = midi.toFloat(); pa[np] = m; np++
            }
        }
    }
    // tuning: circular mean of the fractional semitone deviation
    var sx = 0.0; var sy = 0.0
    for (i in 0 until np) {
        val frac = pp[i] - floor(pp[i].toDouble())
        val ang = 2 * PI * frac
        sx += pa[i] * cos(ang); sy += pa[i] * kotlin.math.sin(ang)
    }
    var tuning = if (np > 0) kotlin.math.atan2(sy, sx) / (2 * PI) else 0.0 // in (-0.5, 0.5]
    if (abs(tuning) > 0.5) tuning = 0.0
    val chroma = FloatArray(frames * 12)
    for (i in 0 until np) {
        val p = pp[i] - tuning
        val r = p.roundToInt()
        val dist = abs(p - r)
        val w = pa[i] * (1.0 - dist).toFloat() // soft weight: peaks between semitones count less
        val pc = ((r % 12) + 12) % 12
        chroma[pf[i] * 12 + pc] += w
    }
    return ChromaFeatures(hop, n, sampleRate, frames, chroma, tuning)
}
