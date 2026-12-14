package com.bortho.sona.processing.codec

import com.bortho.sona.audio.PcmFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import kotlin.random.Random

class FlacEncoderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun pcm(channels: Int, samples: ShortArray): PcmFile {
        val f = tmp.newFile()
        val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { bb.putShort(it) }
        f.writeBytes(bb.array())
        return PcmFile(f, channels)
    }

    private fun roundTrip(channels: Int, samples: ShortArray) {
        val src = pcm(channels, samples)
        val out = tmp.newFile("x.flac")
        FlacEncoder.encode(src, out)
        val decoded = MiniFlacDecoder(out.readBytes())
        assertEquals(channels, decoded.channels)
        assertEquals(48_000, decoded.sampleRate)
        assertEquals(samples.size / channels.toLong(), decoded.totalSamples)
        assertArrayEquals(samples, decoded.samples)
        out.delete()
    }

    @Test
    fun stereoMusicLike_roundTripAndCompresses() {
        val n = 48_000 * 3 + 123 // partial last block
        val rnd = Random(3)
        val s = ShortArray(n * 2) { i ->
            val t = i / 2
            val base = 9000 * sin(t * 0.031) + 4000 * sin(t * 0.0071) + rnd.nextInt(-200, 200)
            (if (i % 2 == 0) base else base * 0.8 + 300 * sin(t * 0.2)).toInt().toShort()
        }
        roundTrip(2, s)
        val out = tmp.newFile("y.flac")
        FlacEncoder.encode(pcm(2, s), out)
        assertTrue("size ${out.length()}", out.length() < s.size * 2 * 0.7)
    }

    @Test
    fun extremes_noiseSilenceAndClipping() {
        val rnd = Random(5)
        val n = 4096 * 2 + 17
        val s = ShortArray(n * 2) { i ->
            when {
                i < 4096 * 2 -> rnd.nextInt(-32768, 32768).toShort() // white noise full scale -> verbatim
                i < 8192 * 2 -> 0                                      // silence -> constant
                else -> if (i % 4 < 2) 32767 else -32768               // square at full scale
            }
        }
        roundTrip(2, s)
    }

    @Test
    fun mono_roundTrip() {
        roundTrip(1, ShortArray(10_000) { (it * 37 % 2000 - 1000).toShort() })
    }
}

/** Test-only FLAC decoder for the subset written by [FlacEncoder] (fixed block size, CONSTANT/VERBATIM/FIXED). */
private class MiniFlacDecoder(private val data: ByteArray) {
    var channels = 0; var sampleRate = 0; var totalSamples = 0L
    var samples: ShortArray = ShortArray(0)
    private var pos = 0L // bit position

    private fun bits(n: Int): Long {
        var v = 0L
        repeat(n) {
            val byte = data[(pos ushr 3).toInt()].toInt()
            v = (v shl 1) or ((byte shr (7 - (pos and 7).toInt())) and 1).toLong()
            pos++
        }
        return v
    }

    private fun signed(n: Int): Int { val v = bits(n); return ((v shl (64 - n)) shr (64 - n)).toInt() }

    init {
        check(bits(32) == 0x664C6143L)
        var last = false
        while (!last) {
            last = bits(1) == 1L
            val type = bits(7).toInt(); val len = bits(24).toInt()
            if (type == 0) {
                bits(16); bits(16); bits(24); bits(24)
                sampleRate = bits(20).toInt(); channels = bits(3).toInt() + 1
                check(bits(5).toInt() + 1 == 16)
                totalSamples = bits(36); repeat(16) { bits(8) }
            } else repeat(len) { bits(8) }
        }
        samples = ShortArray((totalSamples * channels).toInt())
        var written = 0
        while ((pos ushr 3) < data.size) {
            val frameStart = (pos ushr 3).toInt()
            check(bits(14) == 0x3FFEL); bits(2)
            val bsCode = bits(4).toInt(); check(bits(4) == 10L)
            val assign = bits(4).toInt(); check(bits(3) == 4L); bits(1)
            // UTF-8 frame number
            val first = bits(8).toInt()
            var extra = 0; var mask = 0x80
            while (first and mask != 0) { extra++; mask = mask shr 1 }
            repeat(maxOf(0, extra - 1)) { bits(8) }
            val n = when (bsCode) { 12 -> 4096; 7 -> bits(16).toInt() + 1; else -> error("bs $bsCode") }
            val headerEnd = (pos ushr 3).toInt()
            check(bits(8).toInt() == FlacEncoder.Crc.crc8(data, frameStart, headerEnd)) { "crc8" }
            val chs = Array(channels) { c ->
                val extraBit = when (assign) { 8 -> if (c == 1) 1 else 0; 9 -> if (c == 0) 1 else 0; 10 -> if (c == 1) 1 else 0; else -> 0 }
                subframe(n, 16 + extraBit)
            }
            if (pos and 7 != 0L) pos += 8 - (pos and 7)
            val crcEnd = (pos ushr 3).toInt()
            check(bits(16).toInt() == FlacEncoder.Crc.crc16(data, frameStart, crcEnd)) { "crc16" }
            for (i in 0 until n) {
                val (l, r) = when (assign) {
                    8 -> chs[0][i] to chs[0][i] - chs[1][i]
                    9 -> chs[0][i] + chs[1][i] to chs[1][i]
                    10 -> { val mid = (chs[0][i] shl 1) or (chs[1][i] and 1); ((mid + chs[1][i]) shr 1) to ((mid - chs[1][i]) shr 1) }
                    else -> chs[0][i] to (if (channels > 1) chs[1][i] else 0)
                }
                samples[written++] = l.toShort()
                if (channels > 1) samples[written++] = r.toShort()
            }
        }
    }

    private fun subframe(n: Int, bps: Int): IntArray {
        check(bits(1) == 0L)
        val type = bits(6).toInt(); check(bits(1) == 0L)
        val x = IntArray(n)
        when {
            type == 0 -> { val v = signed(bps); x.fill(v) }
            type == 1 -> for (i in 0 until n) x[i] = signed(bps)
            type in 8..12 -> {
                val order = type - 8
                for (i in 0 until order) x[i] = signed(bps)
                check(bits(2) == 0L)
                val p = bits(4).toInt()
                val part = n shr p
                var i = order
                for (k in 0 until (1 shl p)) {
                    val param = bits(4).toInt()
                    val count = if (k == 0) part - order else part
                    repeat(count) {
                        var q = 0L
                        while (bits(1) == 0L) q++
                        val u = (q shl param) or bits(param)
                        val r = ((u ushr 1) xor -(u and 1)).toInt()
                        x[i] = r + when (order) {
                            0 -> 0
                            1 -> x[i - 1]
                            2 -> 2 * x[i - 1] - x[i - 2]
                            3 -> 3 * x[i - 1] - 3 * x[i - 2] + x[i - 3]
                            else -> 4 * x[i - 1] - 6 * x[i - 2] + 4 * x[i - 3] - x[i - 4]
                        }
                        i++
                    }
                }
            }
            else -> error("subframe type $type")
        }
        return x
    }
}
