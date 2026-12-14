package com.bortho.sona.processing.demucs

/** JNI bindings to libsona_demucs.so (demucs.cpp). Not thread-safe per model handle. */
internal object DemucsNative {
    /** demucs.cpp works at 44.1 kHz only (demucscpp::SUPPORTED_SAMPLE_RATE). */
    const val SAMPLE_RATE = 44_100

    /** htdemucs_6s source order: drums, bass, other, vocals, guitar, piano. */
    const val SOURCE_GUITAR = 4

    fun interface Callback {
        /** [fraction] of the current call in 0..1; return false to cancel. */
        fun onProgress(fraction: Float): Boolean
    }

    init {
        System.loadLibrary("sona_demucs")
    }

    /** Returns a model handle, or 0 if the file is missing/invalid. */
    @JvmStatic external fun nativeLoadModel(path: String): Long
    @JvmStatic external fun nativeFreeModel(handle: Long)
    @JvmStatic external fun nativeSourceCount(handle: Long): Int
    @JvmStatic external fun nativeSetThreads(threads: Int)

    /** Interleaved stereo 44.1 kHz in/out; returns null when cancelled through [callback]. */
    @JvmStatic external fun nativeSeparate(
        handle: Long, input: FloatArray, frames: Int, sourceIndex: Int, callback: Callback,
    ): FloatArray?
}
