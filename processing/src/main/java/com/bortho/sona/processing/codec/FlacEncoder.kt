package com.bortho.sona.processing.codec

import com.bortho.sona.audio.PcmFile
import com.bortho.sona.audio.SAMPLE_RATE
import com.bortho.sona.processing.pcm.PcmReader
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Minimal FLAC encoder for 16-bit 48 kHz mono/stereo PCM (fixed block size 4096, FIXED predictors order 0-4,
 * partitioned Rice residuals, best of L/R, L/S, S/R, M/S stereo). Used to upload lossless audio compactly
 * (~55-65% of WAV). STREAMINFO MD5 is left zero ("unknown"), as allowed by the spec.
 */
object FlacEncoder {
    private const val BLOCK = 4096
    private const val BPS = 16

    fun encode(pcm: PcmFile, out: File, onProgress: (Float) -> Unit = {}) {
        require(pcm.channels == 1 || pcm.channels == 2)
        val total = pcm.frames
        BufferedOutputStream(FileOutputStream(out), 1 shl 16).use { os ->
            writeHeader(os, pcm.channels, total)
            PcmReader(pcm.file, pcm.channels).use { reader ->
                val shorts = ShortArray(BLOCK * pcm.channels)
                val ch = Array(pcm.channels) { IntArray(BLOCK) }
                val bw = BitWriter()
                var frameNo = 0L
                var done = 0L
                while (true) {
                    val n = reader.readShorts(shorts, BLOCK)
                    if (n == 0) break
                    for (i in 0 until n) for (c in 0 until pcm.channels) ch[c][i] = shorts[i * pcm.channels + c].toInt()
                    bw.reset()
                    encodeFrame(bw, ch, n, frameNo)
                    os.write(bw.bytes, 0, bw.byteLength)
                    frameNo++
                    done += n
                    if (frameNo % 64 == 0L && total > 0) onProgress(done.toFloat() / total)
                }
            }
        }
        onProgress(1f)
    }

    private fun writeHeader(os: OutputStream, channels: Int, totalSamples: Long) {
        val bw = BitWriter()
        bw.bits(0x664C6143, 32) // "fLaC"
        bw.bits(1, 1); bw.bits(0, 7); bw.bits(34, 24) // last metadata block, STREAMINFO, length
        bw.bits(BLOCK.toLong(), 16); bw.bits(BLOCK.toLong(), 16)
        bw.bits(0, 24); bw.bits(0, 24) // min/max frame size unknown
        bw.bits(SAMPLE_RATE.toLong(), 20)
        bw.bits((channels - 1).toLong(), 3)
        bw.bits((BPS - 1).toLong(), 5)
        bw.bits(totalSamples, 36)
        repeat(4) { bw.bits(0, 32) } // MD5 unknown
        os.write(bw.bytes, 0, bw.byteLength)
    }

    internal fun encodeFrame(bw: BitWriter, ch: Array<IntArray>, n: Int, frameNo: Long) {
        val channels = ch.size
        // Stereo decorrelation choice.
        var assignment = if (channels == 1) 0 else 1
        var subframes: List<Pair<IntArray, Int>> = ch.map { it to BPS }
        if (channels == 2) {
            val l = ch[0]; val r = ch[1]
            val side = IntArray(n) { l[it] - r[it] }
            val mid = IntArray(n) { (l[it] + r[it]) shr 1 }
            val bL = estimate(l, n, BPS); val bR = estimate(r, n, BPS)
            val bS = estimate(side, n, BPS + 1); val bM = estimate(mid, n, BPS)
            val options = listOf(
                Triple(1, bL + bR, listOf(l to BPS, r to BPS)),
                Triple(8, bL + bS, listOf(l to BPS, side to BPS + 1)),
                Triple(9, bS + bR, listOf(side to BPS + 1, r to BPS)),
                Triple(10, bM + bS, listOf(mid to BPS, side to BPS + 1)),
            )
            val best = options.minBy { it.second }
            assignment = best.first
            subframes = best.third
        }
        // Frame header
        bw.bits(0x3FFE, 14); bw.bits(0, 1); bw.bits(0, 1)
        val blockCode = if (n == BLOCK) 12 else 7
        bw.bits(blockCode.toLong(), 4)
        bw.bits(10, 4) // 48 kHz
        bw.bits(assignment.toLong(), 4)
        bw.bits(4, 3) // 16 bits per sample
        bw.bits(0, 1)
        writeUtf8(bw, frameNo)
        if (blockCode == 7) bw.bits((n - 1).toLong(), 16)
        bw.bits(Crc.crc8(bw.bytes, 0, bw.byteLength).toLong(), 8)
        for ((data, bps) in subframes) encodeSubframe(bw, data, n, bps)
        bw.alignToByte()
        val crc = Crc.crc16(bw.bytes, 0, bw.byteLength)
        bw.bits(crc.toLong(), 16)
    }

    private fun writeUtf8(bw: BitWriter, v: Long) {
        when {
            v < 0x80 -> bw.bits(v, 8)
            else -> {
                var bytesNeeded = 2
                while (v >= (1L shl (5 * bytesNeeded + 1))) bytesNeeded++
                val first = (0xFF00 shr bytesNeeded) and 0xFF
                bw.bits(first.toLong() or (v shr (6 * (bytesNeeded - 1))), 8)
                for (i in bytesNeeded - 2 downTo 0) bw.bits(0x80L or ((v shr (6 * i)) and 0x3F), 8)
            }
        }
    }

    private val residualBuf = ThreadLocal.withInitial { IntArray(BLOCK) }

    /** Estimated size in bits of the best subframe for [x]. */
    private fun estimate(x: IntArray, n: Int, bps: Int): Long = chooseSubframe(x, n, bps).bits

    private class Choice(val kind: Int, val order: Int, val bits: Long)

    private fun chooseSubframe(x: IntArray, n: Int, bps: Int): Choice {
        if ((1 until n).all { x[it] == x[0] }) return Choice(0, 0, 8L + bps)
        val verbatim = Choice(1, 0, 8L + n.toLong() * bps)
        var best = verbatim
        val res = residualBuf.get()!!
        for (order in 0..minOf(4, n - 1)) {
            residual(x, n, order, res)
            val bits = 8L + order * bps + riceBits(res, n, order).first
            if (bits < best.bits) best = Choice(2, order, bits)
        }
        return best
    }

    private fun encodeSubframe(bw: BitWriter, x: IntArray, n: Int, bps: Int) {
        val c = chooseSubframe(x, n, bps)
        when (c.kind) {
            0 -> { bw.bits(0, 8); bw.signed(x[0], bps) }
            1 -> { bw.bits(0b00000010, 8); for (i in 0 until n) bw.signed(x[i], bps) }
            else -> {
                bw.bits((0b00010000 or (c.order shl 1)).toLong(), 8)
                for (i in 0 until c.order) bw.signed(x[i], bps)
                val res = residualBuf.get()!!
                residual(x, n, c.order, res)
                val (_, partOrder) = riceBits(res, n, c.order)
                writeResidual(bw, res, n, c.order, partOrder)
            }
        }
    }

    /** res[i] for i >= order; entries below order are unused. */
    private fun residual(x: IntArray, n: Int, order: Int, res: IntArray) {
        when (order) {
            0 -> for (i in 0 until n) res[i] = x[i]
            1 -> for (i in 1 until n) res[i] = x[i] - x[i - 1]
            2 -> for (i in 2 until n) res[i] = x[i] - 2 * x[i - 1] + x[i - 2]
            3 -> for (i in 3 until n) res[i] = x[i] - 3 * x[i - 1] + 3 * x[i - 2] - x[i - 3]
            4 -> for (i in 4 until n) res[i] = x[i] - 4 * x[i - 1] + 6 * x[i - 2] - 4 * x[i - 3] + x[i - 4]
        }
    }

    private fun zigzag(v: Int): Long = ((v.toLong() shl 1) xor (v.toLong() shr 63))

    /** Best (bits, partitionOrder) for the residual. */
    private fun riceBits(res: IntArray, n: Int, order: Int): Pair<Long, Int> {
        var bestBits = Long.MAX_VALUE
        var bestP = 0
        var p = 0
        while (p <= 8) {
            if (n % (1 shl p) != 0) break
            val part = n shr p
            if (part <= order) break
            var bits = 6L
            for (k in 0 until (1 shl p)) {
                val from = if (k == 0) order else k * part
                val to = (k + 1) * part
                bits += 4 + partitionBits(res, from, to).first
            }
            if (bits < bestBits) { bestBits = bits; bestP = p }
            p++
        }
        return bestBits to bestP
    }

    /** Exact (bits, riceParam) for one partition with the best parameter in 0..14. */
    private fun partitionBits(res: IntArray, from: Int, to: Int): Pair<Long, Int> {
        val count = (to - from).toLong()
        if (count == 0L) return 0L to 0
        var sum = 0L
        for (i in from until to) sum += zigzag(res[i])
        // Start near the optimum and check neighbours.
        val mean = sum / count
        var k0 = 0
        while (k0 < 14 && (1L shl (k0 + 1)) <= mean) k0++
        var bestK = k0
        var best = Long.MAX_VALUE
        for (k in maxOf(0, k0 - 1)..minOf(14, k0 + 1)) {
            var bits = count * (k + 1)
            for (i in from until to) bits += zigzag(res[i]) shr k
            if (bits < best) { best = bits; bestK = k }
        }
        return best to bestK
    }

    private fun writeResidual(bw: BitWriter, res: IntArray, n: Int, order: Int, p: Int) {
        bw.bits(0, 2) // RICE (4-bit parameters)
        bw.bits(p.toLong(), 4)
        val part = n shr p
        for (k in 0 until (1 shl p)) {
            val from = if (k == 0) order else k * part
            val to = (k + 1) * part
            val (_, param) = partitionBits(res, from, to)
            bw.bits(param.toLong(), 4)
            for (i in from until to) {
                val u = zigzag(res[i])
                bw.unary(u shr param)
                if (param > 0) bw.bits(u and ((1L shl param) - 1), param)
            }
        }
    }

    internal class BitWriter {
        var bytes = ByteArray(1 shl 15)
        private var bytePos = 0
        private var acc = 0L
        private var accBits = 0

        val byteLength: Int get() = bytePos.also { check(accBits == 0) }

        fun reset() { bytePos = 0; acc = 0; accBits = 0 }

        fun bits(v: Long, n: Int) {
            if (n == 0) return
            if (n > 32) { bits(v ushr 32, n - 32); bits(v and 0xFFFFFFFFL, 32); return }
            acc = (acc shl n) or (v and ((1L shl n) - 1))
            accBits += n
            while (accBits >= 8) {
                accBits -= 8
                put(((acc ushr accBits) and 0xFF).toInt())
            }
            acc = acc and ((1L shl accBits) - 1)
        }

        fun signed(v: Int, n: Int) = bits(v.toLong() and ((1L shl n) - 1), n)

        fun unary(q: Long) {
            var left = q
            while (left >= 32) { bits(0, 32); left -= 32 }
            bits(1, left.toInt() + 1)
        }

        fun alignToByte() { if (accBits > 0) bits(0, 8 - accBits) }

        private fun put(b: Int) {
            if (bytePos == bytes.size) bytes = bytes.copyOf(bytes.size * 2)
            bytes[bytePos++] = b.toByte()
        }
    }

    internal object Crc {
        private val t8 = IntArray(256) { i ->
            var c = i
            repeat(8) { c = if (c and 0x80 != 0) ((c shl 1) xor 0x07) and 0xFF else (c shl 1) and 0xFF }
            c
        }
        private val t16 = IntArray(256) { i ->
            var c = i shl 8
            repeat(8) { c = if (c and 0x8000 != 0) ((c shl 1) xor 0x8005) and 0xFFFF else (c shl 1) and 0xFFFF }
            c
        }

        fun crc8(b: ByteArray, from: Int, to: Int): Int {
            var c = 0
            for (i in from until to) c = t8[c xor (b[i].toInt() and 0xFF)]
            return c
        }

        fun crc16(b: ByteArray, from: Int, to: Int): Int {
            var c = 0
            for (i in from until to) c = ((c shl 8) and 0xFFFF) xor t16[((c shr 8) xor (b[i].toInt() and 0xFF)) and 0xFF]
            return c
        }
    }
}
