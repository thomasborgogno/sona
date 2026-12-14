package com.bortho.sona.processing.pcm

import com.bortho.sona.audio.PcmFile
import java.io.File
import java.io.RandomAccessFile

/**
 * Streamed, chunked arithmetic on [PcmFile]s. All functions do blocking file IO: call them off the main thread.
 * Output files must differ from the inputs unless stated otherwise.
 */
object StemMath {
    private const val CHUNK_FRAMES = 32_768

    /**
     * rest = mix - sum(guitars), stereo, clamped to 16 bit. Length is mix.frames; missing guitar frames count as
     * silence. Mono inputs are treated as dual-mono.
     */
    fun subtractToRest(mix: PcmFile, guitars: List<PcmFile>, out: File): PcmFile {
        require(guitars.none { it.file.canonicalPath == out.canonicalPath } && mix.file.canonicalPath != out.canonicalPath) {
            "out must differ from inputs"
        }
        val total = mix.frames
        val mixReader = PcmReader(mix.file, mix.channels)
        val readers = guitars.map { PcmReader(it.file, it.channels) }
        try {
            PcmWriter(out, 2).use { writer ->
                val mixBuf = ShortArray(CHUNK_FRAMES * mix.channels)
                val gBufs = guitars.map { ShortArray(CHUNK_FRAMES * it.channels) }
                val acc = IntArray(CHUNK_FRAMES * 2)
                val outBuf = ShortArray(CHUNK_FRAMES * 2)
                var done = 0L
                while (done < total) {
                    val want = minOf(CHUNK_FRAMES.toLong(), total - done).toInt()
                    val got = mixReader.readShorts(mixBuf, want)
                    if (got == 0) break
                    fillStereo(acc, mixBuf, got, mix.channels, sign = 1, clear = true)
                    for ((i, r) in readers.withIndex()) {
                        val g = r.readShorts(gBufs[i], got)
                        fillStereo(acc, gBufs[i], g, r.channels, sign = -1, clear = false)
                    }
                    for (i in 0 until got * 2) outBuf[i] = clamp16(acc[i]).toShort()
                    writer.writeShorts(outBuf, got)
                    done += got
                }
            }
        } finally {
            mixReader.close()
            readers.forEach { it.close() }
        }
        return PcmFile(out, 2)
    }

    /**
     * Pads with silence or truncates [pcm] to exactly [frames] frames. Works in place when [out] is pcm.file
     * (the default), otherwise copies.
     */
    fun fitToFrames(pcm: PcmFile, frames: Long, out: File = pcm.file): PcmFile {
        require(frames >= 0)
        val frameBytes = 2L * pcm.channels
        if (out.canonicalPath == pcm.file.canonicalPath) {
            val current = pcm.file.length() / frameBytes
            RandomAccessFile(pcm.file, "rw").use { raf ->
                if (current >= frames) {
                    raf.setLength(frames * frameBytes)
                } else {
                    raf.setLength(current * frameBytes) // drop any partial frame
                    raf.seek(current * frameBytes)
                    val zeros = ByteArray(1 shl 16)
                    var left = (frames - current) * frameBytes
                    while (left > 0) {
                        val n = minOf(left, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, n)
                        left -= n
                    }
                }
            }
            return PcmFile(pcm.file, pcm.channels)
        }
        PcmReader(pcm.file, pcm.channels).use { reader ->
            PcmWriter(out, pcm.channels).use { writer ->
                val buf = ShortArray(CHUNK_FRAMES * pcm.channels)
                var done = 0L
                while (done < frames) {
                    val got = reader.readShorts(buf, minOf(CHUNK_FRAMES.toLong(), frames - done).toInt())
                    if (got == 0) break
                    writer.writeShorts(buf, got)
                    done += got
                }
                if (done < frames) writer.writeSilence(frames - done)
            }
        }
        return PcmFile(out, pcm.channels)
    }

    /**
     * Shifts [pcm] in time by [offsetFrames] into [out]: positive drops the first frames (content moves earlier),
     * negative prepends silence. Length is preserved (padded/truncated at the end).
     */
    fun shift(pcm: PcmFile, offsetFrames: Long, out: File): PcmFile {
        require(out.canonicalPath != pcm.file.canonicalPath)
        val total = pcm.frames
        PcmReader(pcm.file, pcm.channels).use { reader ->
            PcmWriter(out, pcm.channels).use { writer ->
                val buf = ShortArray(CHUNK_FRAMES * pcm.channels)
                var toSkip = maxOf(0L, offsetFrames)
                while (toSkip > 0) {
                    val got = reader.readShorts(buf, minOf(CHUNK_FRAMES.toLong(), toSkip).toInt())
                    if (got == 0) break
                    toSkip -= got
                }
                if (offsetFrames < 0) writer.writeSilence(minOf(-offsetFrames, total))
                while (writer.framesWritten < total) {
                    val got = reader.readShorts(buf, minOf(CHUNK_FRAMES.toLong(), total - writer.framesWritten).toInt())
                    if (got == 0) break
                    writer.writeShorts(buf, got)
                }
                if (writer.framesWritten < total) writer.writeSilence(total - writer.framesWritten)
            }
        }
        return PcmFile(out, pcm.channels)
    }

    /** Mono -> stereo (duplicated) or stereo copy. */
    fun toStereo(pcm: PcmFile, out: File): PcmFile = convertChannels(pcm, 2, out)

    /** Stereo -> mono (average of L and R) or mono copy. */
    fun toMono(pcm: PcmFile, out: File): PcmFile = convertChannels(pcm, 1, out)

    fun convertChannels(pcm: PcmFile, channels: Int, out: File): PcmFile {
        require(channels == 1 || channels == 2)
        require(pcm.channels == 1 || pcm.channels == 2)
        require(out.canonicalPath != pcm.file.canonicalPath)
        PcmReader(pcm.file, pcm.channels).use { reader ->
            PcmWriter(out, channels).use { writer ->
                val inBuf = ShortArray(CHUNK_FRAMES * pcm.channels)
                val outBuf = ShortArray(CHUNK_FRAMES * channels)
                while (true) {
                    val got = reader.readShorts(inBuf, CHUNK_FRAMES)
                    if (got == 0) break
                    when {
                        pcm.channels == channels -> inBuf.copyInto(outBuf, 0, 0, got * channels)
                        channels == 2 -> for (i in 0 until got) {
                            outBuf[2 * i] = inBuf[i]; outBuf[2 * i + 1] = inBuf[i]
                        }
                        else -> for (i in 0 until got) {
                            // Floor division keeps the result in range; average avoids clipping.
                            outBuf[i] = Math.floorDiv(inBuf[2 * i] + inBuf[2 * i + 1], 2).toShort()
                        }
                    }
                    writer.writeShorts(outBuf, got)
                }
            }
        }
        return PcmFile(out, channels)
    }

    private fun fillStereo(acc: IntArray, src: ShortArray, frames: Int, channels: Int, sign: Int, clear: Boolean) {
        if (clear) acc.fill(0)
        if (channels == 2) {
            for (i in 0 until frames * 2) acc[i] += sign * src[i]
        } else {
            for (i in 0 until frames) {
                val v = sign * src[i]
                acc[2 * i] += v; acc[2 * i + 1] += v
            }
        }
    }

    private fun clamp16(v: Int): Int = if (v > 32767) 32767 else if (v < -32768) -32768 else v
}
