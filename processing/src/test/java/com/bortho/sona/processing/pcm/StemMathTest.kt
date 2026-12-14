package com.bortho.sona.processing.pcm

import com.bortho.sona.audio.PcmFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class StemMathTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun write(name: String, channels: Int, samples: ShortArray): PcmFile {
        val f = tmp.newFile(name)
        val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { bb.putShort(it) }
        f.writeBytes(bb.array())
        return PcmFile(f, channels)
    }

    private fun read(f: File): ShortArray {
        val bb = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(bb.remaining() / 2) { bb.short }
    }

    @Test
    fun subtractToRest_stereoMonoMixAndClamp() {
        val n = 100_000 // spans several chunks
        val mix = write("mix.pcm", 2, ShortArray(n * 2) { i -> if (i % 2 == 0) 1000 else -1000 }.also { it[0] = -32000 })
        val g1 = write("g1.pcm", 2, ShortArray(n * 2) { 100 }.also { it[0] = 5000 })
        val g2 = write("g2.pcm", 1, ShortArray(n - 10) { 10 }) // mono and shorter
        val rest = StemMath.subtractToRest(mix, listOf(g1, g2), tmp.root.resolve("rest.pcm"))
        assertEquals(2, rest.channels)
        assertEquals(n.toLong(), rest.frames)
        val r = read(rest.file)
        assertEquals(-32768, r[0].toInt()) // -32000 - 5000 - 10 clamped
        assertEquals(-1110, r[1].toInt())
        assertEquals(890, r[2].toInt())
        val last = (n - 1) * 2
        assertEquals(900, r[last].toInt()) // g2 ended -> only g1 subtracted
        assertEquals(-1100, r[last + 1].toInt())
    }

    @Test
    fun fitToFrames_inPlacePadAndTrim() {
        val p = write("a.pcm", 2, ShortArray(20) { (it + 1).toShort() })
        StemMath.fitToFrames(p, 15)
        val padded = read(p.file)
        assertEquals(30, padded.size)
        assertEquals(20, padded[19].toInt())
        assertEquals(0, padded[29].toInt())
        StemMath.fitToFrames(p, 4)
        assertArrayEquals(shortArrayOf(1, 2, 3, 4, 5, 6, 7, 8), read(p.file))
    }

    @Test
    fun fitToFrames_copy() {
        val p = write("b.pcm", 1, ShortArray(50_000) { 7 })
        val out = StemMath.fitToFrames(p, 70_000, tmp.root.resolve("b2.pcm"))
        assertEquals(70_000L, out.frames)
        val s = read(out.file)
        assertEquals(7, s[49_999].toInt()); assertEquals(0, s[50_000].toInt())
        assertEquals(50_000L, p.frames)
    }

    @Test
    fun monoStereoConversions() {
        val mono = write("m.pcm", 1, shortArrayOf(1, -2, 32767))
        val st = StemMath.toStereo(mono, tmp.root.resolve("s.pcm"))
        assertArrayEquals(shortArrayOf(1, 1, -2, -2, 32767, 32767), read(st.file))
        val back = StemMath.toMono(write("s2.pcm", 2, shortArrayOf(32767, 32767, -32768, -32768, 3, -4)), tmp.root.resolve("m2.pcm"))
        assertArrayEquals(shortArrayOf(32767, -32768, -1), read(back.file))
    }

    @Test
    fun shift_bothDirections() {
        val p = write("sh.pcm", 1, shortArrayOf(1, 2, 3, 4, 5))
        assertArrayEquals(shortArrayOf(3, 4, 5, 0, 0), read(StemMath.shift(p, 2, tmp.root.resolve("l.pcm")).file))
        assertArrayEquals(shortArrayOf(0, 0, 1, 2, 3), read(StemMath.shift(p, -2, tmp.root.resolve("r.pcm")).file))
    }
}
