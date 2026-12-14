package com.bortho.sona.processing.pcm

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import kotlin.math.roundToInt

/** Float <-> 16-bit conversions used everywhere (symmetric 32768 scale, clamped). */
object PcmConvert {
    fun toFloat(s: Int): Float = s / 32768f
    fun toShort(x: Float): Int {
        val v = (x * 32768f).roundToInt()
        return if (v > 32767) 32767 else if (v < -32768) -32768 else v
    }
}

/** Sequential reader of raw 16-bit LE interleaved PCM. */
class PcmReader(input: InputStream, val channels: Int) : Closeable {
    constructor(file: File, channels: Int) : this(FileInputStream(file), channels)

    private val stream = BufferedInputStream(input, 1 shl 16)
    private var bytes = ByteArray(0)

    /** Reads up to [maxFrames] frames as 16-bit ints into [dst] (interleaved). Returns frames read, 0 at EOF. */
    fun readShorts(dst: ShortArray, maxFrames: Int): Int {
        val want = maxFrames * channels * 2
        if (bytes.size < want) bytes = ByteArray(want)
        var got = 0
        while (got < want) {
            val n = stream.read(bytes, got, want - got)
            if (n < 0) break
            got += n
        }
        val frames = got / (channels * 2)
        val samples = frames * channels
        for (i in 0 until samples) {
            dst[i] = ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
        }
        return frames
    }

    private var shorts = ShortArray(0)

    /** Reads up to [maxFrames] frames as floats in [-1, 1) into [dst]. Returns frames read, 0 at EOF. */
    fun readFloats(dst: FloatArray, maxFrames: Int): Int {
        if (shorts.size < maxFrames * channels) shorts = ShortArray(maxFrames * channels)
        val frames = readShorts(shorts, maxFrames)
        for (i in 0 until frames * channels) dst[i] = shorts[i] / 32768f
        return frames
    }

    override fun close() = stream.close()
}

/** Sequential writer of raw 16-bit LE interleaved PCM. */
class PcmWriter(file: File, val channels: Int, append: Boolean = false) : Closeable {
    private val stream = BufferedOutputStream(FileOutputStream(file, append), 1 shl 16)
    private var bytes = ByteArray(0)
    var framesWritten: Long = 0
        private set

    fun writeFloats(src: FloatArray, frames: Int, offsetFrames: Int = 0) {
        val samples = frames * channels
        ensure(samples * 2)
        val base = offsetFrames * channels
        for (i in 0 until samples) {
            val v = PcmConvert.toShort(src[base + i])
            bytes[2 * i] = v.toByte()
            bytes[2 * i + 1] = (v shr 8).toByte()
        }
        stream.write(bytes, 0, samples * 2)
        framesWritten += frames
    }

    fun writeShorts(src: ShortArray, frames: Int) {
        val samples = frames * channels
        ensure(samples * 2)
        for (i in 0 until samples) {
            val v = src[i].toInt()
            bytes[2 * i] = v.toByte()
            bytes[2 * i + 1] = (v shr 8).toByte()
        }
        stream.write(bytes, 0, samples * 2)
        framesWritten += frames
    }

    fun writeSilence(frames: Long) {
        val chunk = ByteArray(1 shl 16)
        var left = frames * channels * 2
        while (left > 0) {
            val n = minOf(left, chunk.size.toLong()).toInt()
            stream.write(chunk, 0, n)
            left -= n
        }
        framesWritten += frames
    }

    private fun ensure(n: Int) {
        if (bytes.size < n) bytes = ByteArray(n)
    }

    override fun close() = stream.close()
}

/** Random-access helpers. */
object PcmRandomAccess {
    /** Reads frames [start, start+frames) as interleaved floats; frames past EOF (or before 0) are zero. */
    fun readFloats(file: File, channels: Int, start: Long, frames: Int): FloatArray {
        val out = FloatArray(frames * channels)
        val total = file.length() / (2L * channels)
        val from = maxOf(0L, start)
        val to = minOf(total, start + frames)
        if (to <= from) return out
        val n = (to - from).toInt()
        val bytes = ByteArray(n * channels * 2)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(from * channels * 2)
            raf.readFully(bytes)
        }
        val base = ((from - start) * channels).toInt()
        for (i in 0 until n * channels) {
            val s = (bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)
            out[base + i] = s.toShort() / 32768f
        }
        return out
    }
}
