package com.bortho.sona.audioengine

/** Pure argument normalization shared by [NativeAudioEngine] (kept free of Android/JNI for unit tests). */
internal object EngineArgs {
    const val MIN_SPEED = 0.25f
    const val MAX_SPEED = 2.0f
    const val MAX_PITCH = 24f
    /** Shortest loop the engine accepts (50 ms at 48 kHz). */
    const val MIN_LOOP_FRAMES = 2_400L

    fun clampSpeed(ratio: Float): Float = if (ratio.isNaN()) 1f else ratio.coerceIn(MIN_SPEED, MAX_SPEED)

    fun clampPitch(semitones: Float): Float = if (semitones.isNaN()) 0f else semitones.coerceIn(-MAX_PITCH, MAX_PITCH)

    /** Pairs up to the shorter array and sorts by start frame (stable). */
    fun sortedAutomation(startFrames: LongArray, gains: FloatArray): Pair<LongArray, FloatArray> {
        val n = minOf(startFrames.size, gains.size)
        val order = (0 until n).sortedBy { startFrames[it] }
        return LongArray(n) { startFrames[order[it]] } to FloatArray(n) { gains[order[it]] }
    }

    /** Orders the bounds, clamps start at 0 and enforces [MIN_LOOP_FRAMES]. */
    fun normalizedLoop(startFrame: Long, endFrame: Long): Pair<Long, Long> {
        val s = minOf(startFrame, endFrame).coerceAtLeast(0)
        val e = maxOf(startFrame, endFrame).coerceAtLeast(s + MIN_LOOP_FRAMES)
        return s to e
    }
}
