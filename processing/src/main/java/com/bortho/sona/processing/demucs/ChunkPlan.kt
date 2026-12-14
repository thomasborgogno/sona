package com.bortho.sona.processing.demucs

/**
 * Splits [total] frames into chunks of about [hop] frames, each extended by [margin] frames on both sides.
 * Consecutive chunks overlap by 2 * margin frames, where they are linearly crossfaded by [ChunkStitcher].
 */
class ChunkPlan(val total: Long, val hop: Long, val margin: Long) {
    data class Chunk(val index: Int, val start: Long, val end: Long) {
        val frames: Int get() = (end - start).toInt()
    }

    val chunks: List<Chunk> = buildList {
        require(hop > 2 * margin && margin >= 0)
        if (total <= 0) return@buildList
        // Absorb a short remainder into the last chunk instead of creating a tiny one.
        var count = ((total + hop - 1) / hop).toInt()
        if (count > 1 && total - (count - 1) * hop < hop / 4) count--
        for (k in 0 until count) {
            val s = maxOf(0L, k * hop - margin)
            val e = if (k == count - 1) total else minOf(total, (k + 1) * hop + margin)
            add(Chunk(k, s, e))
        }
    }
}

/**
 * Writes overlapping chunk outputs as one continuous stream, crossfading linearly over each overlap.
 * Chunks must arrive in order with the ranges from [ChunkPlan].
 */
class ChunkStitcher(private val channels: Int, private val write: (FloatArray, Int, Int) -> Unit) {
    private var pending: FloatArray? = null // tail of the previous chunk not yet written
    private var pendingStart = 0L
    private var pendingFrames = 0

    /** [data] holds chunk.frames interleaved frames; [next] is the following chunk or null for the last one. */
    fun add(chunk: ChunkPlan.Chunk, next: ChunkPlan.Chunk?, data: FloatArray) {
        var from = 0
        val prev = pending
        if (prev != null) {
            val overlap = (pendingStart + pendingFrames - chunk.start).toInt()
            check(overlap == pendingFrames && chunk.start == pendingStart) { "Chunks out of order" }
            for (i in 0 until overlap) {
                val w = (i + 0.5f) / overlap
                for (c in 0 until channels) {
                    val j = i * channels + c
                    data[j] = prev[j] * (1 - w) + data[j] * w
                }
            }
            from = 0
        }
        val keepTail = if (next != null) (chunk.end - next.start).toInt().coerceAtLeast(0) else 0
        val writeFrames = chunk.frames - keepTail
        write(data, from, writeFrames)
        if (keepTail > 0) {
            pending = data.copyOfRange(writeFrames * channels, chunk.frames * channels)
            pendingStart = next!!.start
            pendingFrames = keepTail
        } else {
            pending = null
        }
    }
}
