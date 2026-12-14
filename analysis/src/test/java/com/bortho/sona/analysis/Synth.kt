package com.bortho.sona.analysis

import com.bortho.sona.audio.PcmFile
import com.bortho.sona.audio.SAMPLE_RATE
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** Tiny synthesizer for test signals (48 kHz mono buffer). */
class Synth(seconds: Double, seed: Int = 1) {
    val sr = SAMPLE_RATE
    val buf = FloatArray((seconds * sr).toInt())
    private val rnd = Random(seed)

    private fun idx(t: Double) = (t * sr).toInt()

    fun kick(t: Double, amp: Double = 0.8) {
        val s = idx(t)
        var phase = 0.0
        for (i in 0 until (0.25 * sr).toInt()) {
            val k = s + i
            if (k !in buf.indices) break
            val tt = i.toDouble() / sr
            val f = 50 + 90 * exp(-tt * 30)
            phase += 2 * PI * f / sr
            buf[k] += (amp * sin(phase) * exp(-tt * 12)).toFloat()
        }
    }

    fun snare(t: Double, amp: Double = 0.5) {
        val s = idx(t)
        for (i in 0 until (0.18 * sr).toInt()) {
            val k = s + i
            if (k !in buf.indices) break
            val tt = i.toDouble() / sr
            val noise = rnd.nextDouble(-1.0, 1.0)
            buf[k] += (amp * (0.7 * noise * exp(-tt * 25) + 0.4 * sin(2 * PI * 190 * tt) * exp(-tt * 30))).toFloat()
        }
    }

    fun hat(t: Double, amp: Double = 0.15) {
        val s = idx(t)
        var prev = 0.0
        for (i in 0 until (0.05 * sr).toInt()) {
            val k = s + i
            if (k !in buf.indices) break
            val tt = i.toDouble() / sr
            val n = rnd.nextDouble(-1.0, 1.0)
            val hp = n - prev; prev = n
            buf[k] += (amp * hp * exp(-tt * 80)).toFloat()
        }
    }

    /** Harmonic tone (sum of [harmonics] partials with 1/h^[tilt] rolloff). */
    fun tone(t0: Double, dur: Double, hz: Double, amp: Double, harmonics: Int = 6, tilt: Double = 1.0, attack: Double = 0.01) {
        val s = idx(t0)
        val n = (dur * sr).toInt()
        for (h in 1..harmonics) {
            val f = hz * h
            if (f > sr / 2.2) break
            val a = amp / h.toDouble().pow(tilt)
            val w = 2 * PI * f / sr
            for (i in 0 until n) {
                val k = s + i
                if (k !in buf.indices) break
                val env = minOf(1.0, i / (attack * sr)) * minOf(1.0, (n - i) / (0.02 * sr))
                buf[k] += (a * env * sin(w * i)).toFloat()
            }
        }
    }

    fun chord(t0: Double, dur: Double, midis: IntArray, amp: Double, harmonics: Int = 6, tilt: Double = 1.0) {
        for (m in midis) tone(t0, dur, midiHz(m), amp, harmonics, tilt)
    }

    fun click(t: Double, hz: Double, amp: Double = 0.5) {
        val s = idx(t)
        for (i in 0 until (0.03 * sr).toInt()) {
            val k = s + i
            if (k !in buf.indices) break
            val tt = i.toDouble() / sr
            buf[k] += (amp * sin(2 * PI * hz * tt) * exp(-tt * 150)).toFloat()
        }
    }

    fun noise(amp: Double) {
        for (i in buf.indices) buf[i] += (amp * rnd.nextDouble(-1.0, 1.0)).toFloat()
    }

    fun write(file: File, channels: Int = 2): PcmFile {
        var peak = 0f
        for (v in buf) peak = maxOf(peak, kotlin.math.abs(v))
        val g = if (peak > 0.95f) 0.95f / peak else 1f
        BufferedOutputStream(FileOutputStream(file), 1 shl 16).use { out ->
            for (v in buf) {
                val s = (v * g * 32767).toInt().coerceIn(-32768, 32767)
                repeat(channels) {
                    out.write(s and 0xFF); out.write((s shr 8) and 0xFF)
                }
            }
        }
        return PcmFile(file, channels)
    }

    companion object {
        fun midiHz(m: Int) = 440.0 * 2.0.pow((m - 69) / 12.0)
    }
}

/** Beat times (s) for a tempo ramp from [bpm0] to [bpm1] over [beats] beats starting at [start]. */
fun rampBeats(start: Double, beats: Int, bpm0: Double, bpm1: Double): DoubleArray {
    val out = DoubleArray(beats)
    var t = start
    for (i in 0 until beats) {
        out[i] = t
        val bpm = bpm0 + (bpm1 - bpm0) * i / (beats - 1).coerceAtLeast(1)
        t += 60.0 / bpm
    }
    return out
}
