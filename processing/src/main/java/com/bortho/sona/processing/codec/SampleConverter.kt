package com.bortho.sona.processing.codec

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decoder output sample encodings (values of android.media.AudioFormat.ENCODING_*). */
object PcmEncoding {
    const val PCM_16BIT = 2
    const val PCM_8BIT = 3
    const val PCM_FLOAT = 4
    const val PCM_24BIT_PACKED = 21
    const val PCM_32BIT = 22

    fun bytesPerSample(encoding: Int): Int = when (encoding) {
        PCM_8BIT -> 1
        PCM_16BIT -> 2
        PCM_24BIT_PACKED -> 3
        PCM_FLOAT, PCM_32BIT -> 4
        else -> throw IllegalArgumentException("Unsupported PCM encoding $encoding")
    }
}

/**
 * Converts decoder output (any encoding, any channel count) to interleaved float with [outChannels] (1 or 2).
 * Mono -> stereo duplicates; stereo -> mono averages; more than 2 channels are downmixed assuming the standard
 * order FL, FR, FC, LFE, BL, BR, SL, SR (LFE dropped, center and surrounds at -3 dB, normalized to avoid clipping).
 */
class SampleConverter(val encoding: Int, val inChannels: Int, val outChannels: Int) {
    private val bps = PcmEncoding.bytesPerSample(encoding)
    private var frame = FloatArray(inChannels)

    init {
        require(outChannels == 1 || outChannels == 2)
        require(inChannels >= 1)
    }

    fun framesIn(bytes: Int): Int = bytes / (bps * inChannels)

    /** Converts all complete frames in [src] (position..limit) into [dst]; returns frames written. */
    fun convert(src: ByteBuffer, dst: FloatArray): Int {
        val buf = src.order(ByteOrder.LITTLE_ENDIAN)
        val frames = framesIn(buf.remaining())
        var p = buf.position()
        for (f in 0 until frames) {
            for (c in 0 until inChannels) {
                frame[c] = when (encoding) {
                    PcmEncoding.PCM_16BIT -> buf.getShort(p) / 32768f
                    PcmEncoding.PCM_FLOAT -> buf.getFloat(p)
                    PcmEncoding.PCM_8BIT -> ((buf.get(p).toInt() and 0xFF) - 128) / 128f
                    PcmEncoding.PCM_24BIT_PACKED -> {
                        val v = (buf.get(p).toInt() and 0xFF) or ((buf.get(p + 1).toInt() and 0xFF) shl 8) or
                            (buf.get(p + 2).toInt() shl 16)
                        v / 8388608f
                    }
                    PcmEncoding.PCM_32BIT -> buf.getInt(p) / 2147483648f
                    else -> 0f
                }
                p += bps
            }
            mix(frame, dst, f)
        }
        buf.position(p)
        return frames
    }

    private fun mix(x: FloatArray, dst: FloatArray, f: Int) {
        when {
            inChannels == outChannels -> for (c in 0 until outChannels) dst[f * outChannels + c] = x[c]
            inChannels == 1 -> { dst[2 * f] = x[0]; dst[2 * f + 1] = x[0] }
            outChannels == 1 && inChannels == 2 -> dst[f] = (x[0] + x[1]) * 0.5f
            else -> {
                val (l, r) = downmix(x)
                if (outChannels == 2) { dst[2 * f] = l; dst[2 * f + 1] = r } else dst[f] = (l + r) * 0.5f
            }
        }
    }

    private val downmixNorm: Float = run {
        // Gain of the louder side: FL + 0.707 FC + 0.707 per surround on that side.
        val c = if (inChannels >= 3) 0.7071f else 0f
        val surroundPairs = when {
            inChannels >= 8 -> 2
            inChannels >= 5 -> 1
            else -> 0
        }
        1f / (1f + c + 0.7071f * surroundPairs)
    }

    private fun downmix(x: FloatArray): Pair<Float, Float> {
        var l = x[0]
        var r = x[1]
        if (inChannels >= 3) { l += 0.7071f * x[2]; r += 0.7071f * x[2] }
        // index 3 = LFE, dropped
        if (inChannels >= 5) { l += 0.7071f * x[4]; r += 0.7071f * x.getOrElse(5) { x[4] } }
        if (inChannels >= 8) { l += 0.7071f * x[6]; r += 0.7071f * x[7] }
        return Pair(l * downmixNorm, r * downmixNorm)
    }
}
