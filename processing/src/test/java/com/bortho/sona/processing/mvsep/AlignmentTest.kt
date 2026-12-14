package com.bortho.sona.processing.mvsep

import com.bortho.sona.audio.PcmFile
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

class AlignmentTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun write(channels: Int, s: ShortArray): PcmFile {
        val f = tmp.newFile()
        val bb = ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        s.forEach { bb.putShort(it) }
        f.writeBytes(bb.array())
        return PcmFile(f, channels)
    }

    private fun scenario(delay: Int): Int {
        val n = 48_000 * 12
        val rnd = Random(11)
        val guitar = IntArray(n + 2000) { rnd.nextInt(-4000, 4000) }
        val other = IntArray(n) { rnd.nextInt(-6000, 6000) }
        val mix = ShortArray(n * 2) { i -> (guitar[i / 2 + 1000] + other[i / 2]).toShort() }
        // stem[n] = guitar[n - delay] (late when delay > 0)
        val stem = ShortArray(n * 2) { i -> guitar[i / 2 + 1000 - delay].toShort() }
        return Alignment.estimateOffset(write(2, mix), write(2, stem))
    }

    @Test fun detectsLateStem() = assertEquals(529, scenario(529))
    @Test fun detectsEarlyStem() = assertEquals(-37, scenario(-37))
    @Test fun alignedIsZero() = assertEquals(0, scenario(0))

    @Test
    fun unrelatedGivesZero() {
        val rnd = Random(1)
        val n = 48_000 * 12
        val a = write(1, ShortArray(n) { rnd.nextInt(-5000, 5000).toShort() })
        val b = write(1, ShortArray(n) { rnd.nextInt(-5000, 5000).toShort() })
        assertEquals(0, Alignment.estimateOffset(a, b))
    }
}
