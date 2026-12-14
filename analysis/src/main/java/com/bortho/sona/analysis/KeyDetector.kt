package com.bortho.sona.analysis

import kotlin.math.sqrt

/** Krumhansl-Kessler key-finding on a 12-bin chroma vector. */
internal object KeyDetector {
    private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)
    val NOTE_NAMES = arrayOf("Do", "Do#", "Re", "Mib", "Mi", "Fa", "Fa#", "Sol", "Lab", "La", "Sib", "Si")

    class KeyEstimate(val tonic: Int, val minor: Boolean, val correlation: Double, val margin: Double) {
        val name: String get() = NOTE_NAMES[tonic] + if (minor) " minore" else " maggiore"
    }

    fun estimate(chroma: DoubleArray): KeyEstimate? {
        if (chroma.sum() <= 1e-9) return null
        val scores = DoubleArray(24)
        for (k in 0 until 12) {
            scores[k] = pearson(chroma, MAJOR, k)
            scores[12 + k] = pearson(chroma, MINOR, k)
        }
        val order = scores.indices.sortedByDescending { scores[it] }
        val b = order[0]
        return KeyEstimate(b % 12, b >= 12, scores[b], scores[b] - scores[order[1]])
    }

    /** Correlation of chroma with profile rotated so that profile[0] sits on [tonic]. */
    private fun pearson(c: DoubleArray, profile: DoubleArray, tonic: Int): Double {
        val mc = c.average(); val mp = profile.average()
        var num = 0.0; var dc = 0.0; var dp = 0.0
        for (i in 0 until 12) {
            val a = c[(i + tonic) % 12] - mc
            val b = profile[i] - mp
            num += a * b; dc += a * a; dp += b * b
        }
        return if (dc <= 0 || dp <= 0) 0.0 else num / sqrt(dc * dp)
    }
}
