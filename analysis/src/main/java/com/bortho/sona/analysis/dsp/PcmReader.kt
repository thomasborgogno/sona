package com.bortho.sona.analysis.dsp

import com.bortho.sona.audio.PcmFile
import java.io.BufferedInputStream
import java.io.FileInputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Streams a PCM file as mono float blocks (downmixed, [-1, 1]).
 * [onBlock] receives (samples, count); the array is reused between calls.
 */
internal fun streamMono(
    pcm: PcmFile,
    blockFrames: Int = 16384,
    check: () -> Unit = {},
    onBlock: (FloatArray, Int) -> Unit,
) {
    val ch = pcm.channels.coerceAtLeast(1)
    val frameBytes = 2 * ch
    val bytes = ByteArray(blockFrames * frameBytes)
    val out = FloatArray(blockFrames)
    val scale = 1f / (32768f * ch)
    BufferedInputStream(FileInputStream(pcm.file), 1 shl 16).use { input ->
        var carry = 0
        while (true) {
            check()
            var n = carry
            while (n < bytes.size) {
                val r = input.read(bytes, n, bytes.size - n)
                if (r < 0) break
                n += r
            }
            val frames = n / frameBytes
            if (frames == 0) break
            var p = 0
            for (f in 0 until frames) {
                var acc = 0
                for (c in 0 until ch) {
                    acc += ((bytes[p].toInt() and 0xFF) or (bytes[p + 1].toInt() shl 8)).toShort().toInt()
                    p += 2
                }
                out[f] = acc * scale
            }
            onBlock(out, frames)
            carry = n - frames * frameBytes
            if (carry > 0) System.arraycopy(bytes, frames * frameBytes, bytes, 0, carry)
            if (n < bytes.size) break
        }
    }
}

/** Blackman-windowed sinc low-pass; [cutoff] normalized to the sample rate (0..0.5). */
internal fun lowPassTaps(numTaps: Int, cutoff: Double): FloatArray {
    val m = numTaps - 1
    val h = DoubleArray(numTaps) { i ->
        val x = i - m / 2.0
        val sinc = if (x == 0.0) 2 * cutoff else sin(2 * PI * cutoff * x) / (PI * x)
        val w = 0.42 - 0.5 * cos(2 * PI * i / m) + 0.08 * cos(4 * PI * i / m)
        sinc * w
    }
    val s = h.sum()
    return FloatArray(numTaps) { (h[it] / s).toFloat() }
}

/**
 * Reads [pcm] as mono and decimates by integer [factor] with an anti-alias FIR (zero-phase: group delay compensated).
 * Memory: only the output plus small buffers.
 */
internal fun readMonoDecimated(
    pcm: PcmFile,
    factor: Int,
    check: () -> Unit = {},
    progress: (Float) -> Unit = {},
): FloatArray {
    val totalFrames = pcm.frames
    val outLen = (totalFrames / factor).toInt()
    val out = FloatArray(outLen)
    if (outLen == 0) return out
    val h = lowPassTaps(24 * factor + 1, 0.45 / factor)
    val t = h.size
    val d = (t - 1) / 2
    val chunk = 16384
    val buf = FloatArray(t + chunk + d + 1)
    var bufStart = -t.toLong() // global index of buf[0]; buf initially holds zeros for x[-t..-1]
    var bufLen = t
    var n = 0
    var consumed = 0L

    fun drain() {
        val lastAvail = bufStart + bufLen - 1
        while (n < outLen) {
            val center = n.toLong() * factor + d
            if (center > lastAvail) break
            val end = (center - bufStart).toInt()
            var acc = 0f
            var k = 0
            var j = end
            while (k < t) {
                acc += h[k] * buf[j]
                k++; j--
            }
            out[n++] = acc
        }
        // keep the last t samples
        System.arraycopy(buf, bufLen - t, buf, 0, t)
        bufStart += (bufLen - t)
        bufLen = t
    }

    streamMono(pcm, chunk, check) { block, count ->
        System.arraycopy(block, 0, buf, bufLen, count)
        bufLen += count
        consumed += count
        drain()
        progress((consumed.toDouble() / totalFrames).toFloat().coerceAtMost(1f))
    }
    // flush with zeros to cover the filter delay
    java.util.Arrays.fill(buf, bufLen, bufLen + d + 1, 0f)
    bufLen += d + 1
    drain()
    return out
}
