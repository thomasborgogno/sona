package com.bortho.sona.data

import com.bortho.sona.audio.PcmFile
import com.bortho.sona.audio.SAMPLE_RATE
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Wraps a raw [PcmFile] in a WAV header (used to re-upload audio when the original import was already deleted). */
fun PcmFile.toWav(out: File): File {
    val dataLen = file.length()
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt((36 + dataLen).toInt()); put("WAVE".toByteArray())
        put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(channels.toShort()); putInt(SAMPLE_RATE)
        putInt(SAMPLE_RATE * channels * 2); putShort((channels * 2).toShort()); putShort(16)
        put("data".toByteArray()); putInt(dataLen.toInt())
    }
    out.outputStream().buffered().use { o ->
        o.write(header.array())
        file.inputStream().buffered().use { it.copyTo(o) }
    }
    return out
}

/** Sums 16-bit PCM files of equal channel count (shorter files padded with silence), clamped. */
fun sumPcm(inputs: List<PcmFile>, out: File): PcmFile {
    val channels = inputs.first().channels
    require(inputs.all { it.channels == channels })
    val streams = inputs.map { it.file.inputStream().buffered(1 shl 16) }
    val buf = ByteArray(8192)
    val acc = IntArray(4096)
    try {
        out.outputStream().buffered(1 shl 16).use { o ->
            while (true) {
                acc.fill(0)
                var maxRead = 0
                for (s in streams) {
                    var n = 0
                    while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                    for (i in 0 until n / 2) acc[i] += ((buf[2 * i + 1].toInt() shl 8) or (buf[2 * i].toInt() and 0xff))
                    if (n > maxRead) maxRead = n
                }
                if (maxRead == 0) break
                for (i in 0 until maxRead / 2) {
                    val v = acc[i].coerceIn(-32768, 32767)
                    buf[2 * i] = v.toByte(); buf[2 * i + 1] = (v shr 8).toByte()
                }
                o.write(buf, 0, maxRead)
            }
        }
    } finally {
        streams.forEach { it.close() }
    }
    return PcmFile(out, channels)
}

/** Waveform overview: peak of |sample| per window, scaled to 0..255. */
fun computePeaks(pcm: PcmFile, windowMs: Int, out: File) {
    val frameBytes = 2 * pcm.channels
    val windowFrames = 48 * windowMs
    val buf = ByteArray(windowFrames * frameBytes)
    out.outputStream().buffered().use { o ->
        pcm.file.inputStream().buffered(1 shl 16).use { input ->
            while (true) {
                var n = 0
                while (n < buf.size) { val r = input.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                if (n == 0) break
                var peak = 0
                for (i in 0 until n / 2) {
                    val v = kotlin.math.abs(((buf[2 * i + 1].toInt() shl 8) or (buf[2 * i].toInt() and 0xff)))
                    if (v > peak) peak = v
                }
                o.write((peak * 255 / 32768).coerceIn(0, 255))
                if (n < buf.size) break
            }
        }
    }
}
