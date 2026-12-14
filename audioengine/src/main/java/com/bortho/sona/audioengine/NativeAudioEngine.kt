package com.bortho.sona.audioengine

import android.content.Context
import com.bortho.sona.audio.engine.AudioEngine
import com.bortho.sona.audio.engine.EngineTrack

/**
 * [AudioEngine] backed by the native Oboe engine (libsona_audio.so).
 *
 * All methods are non-blocking and safe to call from the main thread: parameter changes are handed to the audio
 * callback through lock-free structures; stream open/start/stop runs on a native worker thread. The stream is opened
 * lazily on the first [play] and stopped automatically shortly after playback stops. Call [release] when done;
 * afterwards every call is a no-op.
 */
class NativeAudioEngine() : AudioEngine {

    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    @Volatile
    private var handle: Long = nativeCreate()

    private inline fun <T> withHandle(default: T, block: (Long) -> T): T = synchronized(this) {
        val h = handle
        if (h == 0L) default else block(h)
    }

    override fun load(tracks: List<EngineTrack>, durationFrames: Long) = withHandle(Unit) { h ->
        val ids = IntArray(tracks.size) { tracks[it].id }
        val paths = Array(tracks.size) { tracks[it].pcm.file.absolutePath }
        val channels = IntArray(tracks.size) { tracks[it].pcm.channels }
        val offsets = LongArray(tracks.size) { tracks[it].offsetFrames }
        nativeLoad(h, ids, paths, channels, offsets, durationFrames.coerceAtLeast(0))
        Unit
    }

    override fun unload() = withHandle(Unit) { nativeUnload(it) }

    override fun setTrackGain(id: Int, gain: Float) = withHandle(Unit) { nativeSetTrackGain(it, id, gain) }

    override fun setTrackAutomation(id: Int, startFrames: LongArray, gains: FloatArray) = withHandle(Unit) {
        val (s, g) = EngineArgs.sortedAutomation(startFrames, gains)
        nativeSetTrackAutomation(it, id, s, g)
    }

    override fun setAutomationFadeMs(ms: Int) = withHandle(Unit) { nativeSetAutomationFadeMs(it, ms.coerceAtLeast(0)) }

    override fun play(countInBeats: Int, countInIntervalFrames: Long) = withHandle(Unit) {
        nativePlay(it, countInBeats.coerceAtLeast(0), countInIntervalFrames.coerceAtLeast(0))
    }

    override fun pause() = withHandle(Unit) { nativePause(it) }

    override fun seekTo(frame: Long) = withHandle(Unit) { nativeSeekTo(it, frame.coerceAtLeast(0)) }

    override val positionFrames: Long get() = withHandle(0L) { nativeGetPosition(it) }
    override val isPlaying: Boolean get() = withHandle(false) { nativeIsPlaying(it) }
    override val reachedEnd: Boolean get() = withHandle(false) { nativeReachedEnd(it) }

    override fun setSpeed(ratio: Float) = withHandle(Unit) { nativeSetSpeed(it, EngineArgs.clampSpeed(ratio)) }

    override fun setPitchSemitones(semitones: Float) =
        withHandle(Unit) { nativeSetPitch(it, EngineArgs.clampPitch(semitones)) }

    override fun setLoop(startFrame: Long, endFrame: Long) = withHandle(Unit) {
        val (s, e) = EngineArgs.normalizedLoop(startFrame, endFrame)
        nativeSetLoop(it, s, e)
    }

    override fun clearLoop() = withHandle(Unit) { nativeClearLoop(it) }

    override val loopCount: Int get() = withHandle(0) { nativeGetLoopCount(it) }

    override fun setBeatGrid(beatFrames: LongArray, beatInBar: IntArray) = withHandle(Unit) {
        val n = minOf(beatFrames.size, beatInBar.size)
        nativeSetBeatGrid(it, beatFrames.copyOf(n), beatInBar.copyOf(n))
    }

    override fun setMetronome(enabled: Boolean, gain: Float) = withHandle(Unit) { nativeSetMetronome(it, enabled, gain) }

    override fun fadeMaster(target: Float, durationMs: Int) =
        withHandle(Unit) { nativeFadeMaster(it, target, durationMs.coerceAtLeast(0)) }

    override val masterGain: Float get() = withHandle(0f) { nativeGetMasterGain(it) }

    override fun release() = synchronized(this) {
        val h = handle
        handle = 0L
        if (h != 0L) nativeDestroy(h)
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(h: Long)
    private external fun nativeLoad(
        h: Long, ids: IntArray, paths: Array<String>, channels: IntArray, offsets: LongArray, durationFrames: Long,
    ): Int
    private external fun nativeUnload(h: Long)
    private external fun nativeSetTrackGain(h: Long, id: Int, gain: Float)
    private external fun nativeSetTrackAutomation(h: Long, id: Int, starts: LongArray, gains: FloatArray)
    private external fun nativeSetAutomationFadeMs(h: Long, ms: Int)
    private external fun nativePlay(h: Long, countInBeats: Int, countInIntervalFrames: Long)
    private external fun nativePause(h: Long)
    private external fun nativeSeekTo(h: Long, frame: Long)
    private external fun nativeGetPosition(h: Long): Long
    private external fun nativeIsPlaying(h: Long): Boolean
    private external fun nativeReachedEnd(h: Long): Boolean
    private external fun nativeSetSpeed(h: Long, ratio: Float)
    private external fun nativeSetPitch(h: Long, semitones: Float)
    private external fun nativeSetLoop(h: Long, start: Long, end: Long)
    private external fun nativeClearLoop(h: Long)
    private external fun nativeGetLoopCount(h: Long): Int
    private external fun nativeSetBeatGrid(h: Long, frames: LongArray, beatInBar: IntArray)
    private external fun nativeSetMetronome(h: Long, enabled: Boolean, gain: Float)
    private external fun nativeFadeMaster(h: Long, target: Float, durationMs: Int)
    private external fun nativeGetMasterGain(h: Long): Float

    private companion object {
        init {
            System.loadLibrary("sona_audio")
        }
    }
}
