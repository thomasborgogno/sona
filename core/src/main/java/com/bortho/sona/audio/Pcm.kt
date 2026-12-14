package com.bortho.sona.audio

import java.io.File

/** Canonical sample rate of every PCM file and of the playback engine. */
const val SAMPLE_RATE = 48_000

/**
 * Raw PCM on disk: 16-bit signed little-endian, interleaved, [SAMPLE_RATE] Hz, no header.
 * Used as the working format for analysis, separation and as the playback cache (memory-mapped by the native engine).
 */
data class PcmFile(val file: File, val channels: Int) {
    val frames: Long get() = file.length() / (2L * channels)
    val durationMs: Long get() = frames * 1000L / SAMPLE_RATE
}

fun msToFrames(ms: Long): Long = ms * SAMPLE_RATE / 1000L
fun framesToMs(frames: Long): Long = frames * 1000L / SAMPLE_RATE
