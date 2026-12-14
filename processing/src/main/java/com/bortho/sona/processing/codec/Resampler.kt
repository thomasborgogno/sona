package com.bortho.sona.processing.codec

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Streaming band-limited resampler (Kaiser-windowed sinc, zero phase), interleaved float input/output.
 *
 * Output frame n is the input signal evaluated at time n * inRate / outRate (tracked exactly with integers, no
 * drift), so the output has no delay and its length is round(inFrames * outRate / inRate).
 * When the reduced ratio has a small numerator a polyphase coefficient bank is precomputed, otherwise the
 * kernel is interpolated from a finely sampled table.
 *
 * Defaults (64 zero crossings, Kaiser beta 8.6, cutoff 0.955 of the lower Nyquist) give ~-90 dB stopband,
 * passband flat to ~20 kHz for 44.1 <-> 48 kHz.
 */
class Resampler(
    val inRate: Int,
    val outRate: Int,
    val channels: Int,
    zeroCrossings: Int = 64,
    private val beta: Double = 8.6,
    rolloff: Double = 0.955,
) {
    fun interface Sink {
        fun accept(data: FloatArray, frames: Int)
    }

    private val passthrough = inRate == outRate
    private val step: Long    // input advance per output, numerator (over den)
    private val den: Long     // reduced output rate
    private val fc: Double = min(1.0, outRate.toDouble() / inRate) * rolloff
    private val halfTaps: Int // K: taps on each side
    private val taps: Int
    private val zc = zeroCrossings

    // Polyphase bank [phase][tap] or null when computed from the table.
    private val bank: Array<FloatArray>?
    private val table: FloatArray
    private val tablePerUnit = 512

    // Input history, per channel. buf[c][i] holds input frame (bufStart + i).
    private var buf = Array(channels) { FloatArray(4096) }
    private var bufLen = 0
    private var bufStart = 0L
    private var outIndex = 0L      // next output frame
    private var inTotal = 0L       // input frames received
    private var outBuf = FloatArray(4096 * channels)
    private var flushed = false

    init {
        require(inRate > 0 && outRate > 0 && channels > 0)
        val g = gcd(inRate.toLong(), outRate.toLong())
        step = inRate / g
        den = outRate / g
        halfTaps = ceil(zeroCrossings / fc).toInt() + 1
        taps = 2 * halfTaps
        table = FloatArray(zeroCrossings * tablePerUnit + 2)
        val i0b = besselI0(beta)
        for (k in table.indices) {
            val u = k.toDouble() / tablePerUnit
            if (u >= zeroCrossings) {
                table[k] = 0f; continue
            }
            val r = u / zeroCrossings
            val w = besselI0(beta * sqrt(1 - r * r)) / i0b
            val s = if (u == 0.0) 1.0 else sin(PI * u) / (PI * u)
            table[k] = (s * w).toFloat()
        }
        bank = if (!passthrough && den <= 2048) Array(den.toInt()) { p -> coefficients(p.toDouble() / den) } else null
        // Virtual zeros before the first sample keep the filter centered at t = 0.
        bufStart = -halfTaps.toLong()
        bufLen = halfTaps
    }

    /** Expected number of output frames for [inFrames] input frames. */
    fun outputFrames(inFrames: Long): Long = (inFrames * outRate + inRate / 2) / inRate

    fun process(input: FloatArray, frames: Int, sink: Sink) {
        check(!flushed)
        if (frames == 0) return
        if (passthrough) {
            sink.accept(input, frames); inTotal += frames; return
        }
        append(input, frames)
        inTotal += frames
        produce(limit = Long.MAX_VALUE, sink)
    }

    /** Emits the remaining output; the resampler cannot be used afterwards. */
    fun flush(sink: Sink) {
        if (flushed) return
        flushed = true
        if (passthrough) return
        val target = outputFrames(inTotal)
        append(FloatArray((halfTaps + 2) * channels), halfTaps + 2)
        produce(limit = target, sink)
    }

    private fun append(input: FloatArray, frames: Int) {
        if (bufLen + frames > buf[0].size) {
            val newSize = maxOf(buf[0].size * 2, bufLen + frames)
            buf = Array(channels) { c -> buf[c].copyOf(newSize) }
        }
        for (c in 0 until channels) {
            val b = buf[c]
            var j = c
            for (i in 0 until frames) {
                b[bufLen + i] = input[j]; j += channels
            }
        }
        bufLen += frames
    }

    private fun produce(limit: Long, sink: Sink) {
        var count = 0
        val lastAvailable = bufStart + bufLen - 1
        while (outIndex < limit) {
            val num = outIndex * step
            val ip = num / den
            val phase = (num % den).toInt()
            if (ip + halfTaps > lastAvailable) break
            val coef = bank?.get(phase) ?: coefficients(phase.toDouble() / den)
            val first = (ip - halfTaps + 1 - bufStart).toInt()
            if (count == outBuf.size / channels) {
                sink.accept(outBuf, count); count = 0
            }
            for (c in 0 until channels) {
                val b = buf[c]
                var acc = 0f
                for (t in 0 until taps) acc += coef[t] * b[first + t]
                outBuf[count * channels + c] = acc
            }
            count++
            outIndex++
        }
        if (count > 0) sink.accept(outBuf, count)
        // Discard history no longer needed by future outputs.
        val nextIp = (outIndex * step) / den
        val keepFrom = nextIp - halfTaps + 1
        val drop = (keepFrom - bufStart).toInt()
        if (drop > 0 && drop <= bufLen) {
            for (c in 0 until channels) buf[c].copyInto(buf[c], 0, drop, bufLen)
            bufLen -= drop
            bufStart += drop
        }
    }

    /** Taps for fractional position [frac] in [0,1): tap t multiplies input (ip - K + 1 + t). */
    private fun coefficients(frac: Double): FloatArray {
        val c = FloatArray(taps)
        for (t in 0 until taps) {
            val dist = abs(frac + halfTaps - 1 - t) // |T - j| in input samples
            val u = dist * fc * tablePerUnit
            val i = u.toInt()
            c[t] = if (i >= table.size - 1) 0f else {
                val f = (u - i).toFloat()
                (table[i] + (table[i + 1] - table[i]) * f) * fc.toFloat()
            }
        }
        return c
    }

    companion object {
        /** Resamples a whole interleaved buffer in one go. Output has exactly [outputFrames] frames. */
        fun resampleAll(input: FloatArray, frames: Int, inRate: Int, outRate: Int, channels: Int): FloatArray {
            if (inRate == outRate) return input.copyOf(frames * channels)
            val r = Resampler(inRate, outRate, channels)
            val n = r.outputFrames(frames.toLong()).toInt()
            val out = FloatArray(n * channels)
            var pos = 0
            val sink = Sink { data, f ->
                val copy = min(f, n - pos)
                if (copy > 0) data.copyInto(out, pos * channels, 0, copy * channels)
                pos += copy
            }
            r.process(input, frames, sink)
            r.flush(sink)
            return out
        }

        private fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)

        private fun besselI0(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            val q = x * x / 4
            var k = 1
            while (term > 1e-12 * sum) {
                term *= q / (k.toDouble() * k)
                sum += term
                k++
            }
            return sum
        }
    }
}
