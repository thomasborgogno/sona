package com.bortho.sona.processing.codec

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class ResamplerTest {
    private fun sine(freq: Double, rate: Int, frames: Int, channels: Int = 1, amp: Double = 0.5) =
        FloatArray(frames * channels) { i -> (amp * sin(2 * PI * freq * (i / channels) / rate)).toFloat() }

    /** SNR in dB of [actual] against the ideal sine, skipping [skip] frames at both ends. */
    private fun snr(actual: FloatArray, freq: Double, rate: Int, skip: Int, amp: Double = 0.5): Double {
        var sig = 0.0; var err = 0.0
        for (i in skip until actual.size - skip) {
            val ideal = amp * sin(2 * PI * freq * i / rate)
            sig += ideal * ideal
            val e = actual[i] - ideal
            err += e * e
        }
        return 10 * log10(sig / err)
    }

    @Test
    fun upsample44to48_lengthAndAccuracy() {
        val inFrames = 44_100
        val input = sine(1000.0, 44_100, inFrames)
        val out = Resampler.resampleAll(input, inFrames, 44_100, 48_000, 1)
        assertEquals(48_000, out.size)
        assertTrue(snr(out, 1000.0, 48_000, 200) > 80)
        // High passband frequency still accurate.
        val hi = Resampler.resampleAll(sine(18_000.0, 44_100, inFrames), inFrames, 44_100, 48_000, 1)
        assertTrue("18 kHz SNR", snr(hi, 18_000.0, 48_000, 200) > 60)
    }

    @Test
    fun downsample48to44_lengthAndAccuracy() {
        val out = Resampler.resampleAll(sine(5000.0, 48_000, 48_000), 48_000, 48_000, 44_100, 1)
        assertEquals(44_100, out.size)
        assertTrue(snr(out, 5000.0, 44_100, 200) > 80)
    }

    @Test
    fun downsample_rejectsAboveNyquist() {
        // 30 kHz at 96 kHz must vanish when going to 48 kHz (Nyquist 24 kHz).
        val out = Resampler.resampleAll(sine(30_000.0, 96_000, 96_000), 96_000, 96_000, 48_000, 1)
        assertEquals(48_000, out.size)
        var e = 0.0
        for (i in 500 until out.size - 500) e += out[i].toDouble() * out[i]
        val rms = sqrt(e / (out.size - 1000))
        assertTrue("alias rms $rms", 20 * log10(rms / 0.3535) < -70)
    }

    @Test
    fun streamingMatchesOneShot_stereo_oddRatio() {
        val inRate = 22_050; val outRate = 48_000
        val frames = 10_007
        val input = FloatArray(frames * 2) { i -> sin(i * 0.013).toFloat() * if (i % 2 == 0) 0.5f else -0.3f }
        val oneShot = Resampler.resampleAll(input, frames, inRate, outRate, 2)
        val r = Resampler(inRate, outRate, 2)
        val collected = ArrayList<Float>()
        val sink = Resampler.Sink { d, f -> for (i in 0 until f * 2) collected += d[i] }
        var pos = 0
        val sizes = intArrayOf(1, 7, 333, 4096, 13)
        var k = 0
        while (pos < frames) {
            val n = minOf(sizes[k++ % sizes.size], frames - pos)
            r.process(input.copyOfRange(pos * 2, (pos + n) * 2), n, sink)
            pos += n
        }
        r.flush(sink)
        assertEquals(r.outputFrames(frames.toLong()).toInt() * 2, collected.size)
        assertArrayEquals(oneShot, collected.toFloatArray(), 1e-6f)
    }

    @Test
    fun arbitraryRate_usesTableAndStaysAccurate() {
        val inRate = 44_056 // reduced ratio numerator > 2048 -> table interpolation path
        val out = Resampler.resampleAll(sine(1000.0, inRate, inRate), inRate, inRate, 48_000, 1)
        assertEquals(48_000, out.size)
        assertTrue(snr(out, 1000.0, 48_000, 200) > 80)
    }

    @Test
    fun noDelay_impulseCentered() {
        // A step-free check: the resampled signal is not shifted (phase of a low sine preserved).
        val out = Resampler.resampleAll(sine(200.0, 44_100, 44_100), 44_100, 44_100, 48_000, 1)
        assertTrue(snr(out, 200.0, 48_000, 300) > 90)
    }

    @Test
    fun passthrough() {
        val input = sine(440.0, 48_000, 1000)
        assertArrayEquals(input, Resampler.resampleAll(input, 1000, 48_000, 48_000, 1), 0f)
    }
}
