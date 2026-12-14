package com.bortho.sona.processing.demucs

import org.junit.Assert.assertEquals
import org.junit.Test

class ChunkPlanTest {
    @Test
    fun chunksCoverWithOverlap() {
        val plan = ChunkPlan(total = 1_000, hop = 300, margin = 20)
        val c = plan.chunks
        assertEquals(0L, c.first().start)
        assertEquals(1_000L, c.last().end)
        for (i in 1 until c.size) assertEquals(40L, c[i - 1].end - c[i].start)
        // 1000 = 3*300 + 100: remainder >= hop/4 -> 4 chunks
        assertEquals(4, c.size)
        // small remainder is absorbed
        assertEquals(3, ChunkPlan(total = 920, hop = 300, margin = 20).chunks.size)
        assertEquals(1, ChunkPlan(total = 10, hop = 300, margin = 20).chunks.size)
    }

    @Test
    fun stitchingReconstructsSignalExactly() {
        val total = 5_003
        val signal = FloatArray(total * 2) { (it % 97) / 97f }
        val plan = ChunkPlan(total.toLong(), hop = 1_000, margin = 50)
        val out = ArrayList<Float>()
        val st = ChunkStitcher(2) { d, from, frames -> for (i in from * 2 until (from + frames) * 2) out += d[i] }
        for (ch in plan.chunks) {
            val data = signal.copyOfRange(ch.start.toInt() * 2, ch.end.toInt() * 2)
            st.add(ch, plan.chunks.getOrNull(ch.index + 1), data)
        }
        assertEquals(total * 2, out.size)
        for (i in signal.indices) assertEquals(signal[i], out[i], 1e-5f)
    }

    @Test
    fun stitchingCrossfadesDifferentChunks() {
        val plan = ChunkPlan(400, hop = 200, margin = 10)
        val out = ArrayList<Float>()
        val st = ChunkStitcher(1) { d, from, frames -> for (i in from until from + frames) out += d[i] }
        plan.chunks.forEach { ch -> st.add(ch, plan.chunks.getOrNull(ch.index + 1), FloatArray(ch.frames) { ch.index.toFloat() }) }
        assertEquals(400, out.size)
        assertEquals(0f, out[189], 0f)
        assertEquals(1f, out[210], 0f)
        assertEquals(0.5f, (out[199] + out[200]) / 2, 0.01f) // midpoint of the 20-frame fade
    }
}
