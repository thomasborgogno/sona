package com.bortho.sona.processing.codec

import android.util.Log
import java.io.File

/**
 * In-process Ogg Opus decoding with libopus (see sona_opus_jni.cpp): ~100x faster than the platform decoder on
 * devices where that runs out of process at a few times real time (Pixel 8: ~30 s per stem of a 4-minute song).
 * 48 kHz 16-bit PCM like the platform path; [shift] (measured by MediaDecoding) keeps it sample-aligned with it.
 */
internal object OpusNative {
    private const val TAG = "SonaOpus"

    private val available: Boolean by lazy {
        runCatching { System.loadLibrary("sona_demucs") }.onFailure { Log.w(TAG, "native library unavailable", it) }.isSuccess
    }

    /** Decodes [ogg] to [out]; returns (frames, channels) or null if the file isn't a plain mono/stereo Ogg Opus. */
    val isAvailable get() = available

    fun decode(ogg: File, out: File, forceStereo: Boolean, shift: Int): Pair<Long, Int>? {
        if (!available) return null
        val r = nativeDecodeOggOpus(ogg.absolutePath, out.absolutePath, forceStereo, shift) ?: return null
        if (r[0] < 0) {
            Log.w(TAG, "native decode failed (${r[0]}), using MediaCodec")
            out.delete()
            return null
        }
        return r[0] to r[1].toInt()
    }

    @JvmStatic private external fun nativeDecodeOggOpus(input: String, output: String, forceStereo: Boolean, shift: Int): LongArray?
}
