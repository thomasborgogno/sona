package com.bortho.sona.audio.engine

import com.bortho.sona.audio.PcmFile

/** One track loaded in the engine. [offsetFrames]: song frame at which this track's frame 0 plays (may be negative). */
data class EngineTrack(val id: Int, val pcm: PcmFile, val offsetFrames: Long = 0)

/**
 * Real-time multi-track player (native, Oboe). All positions are in source frames at 48 kHz ("song time"),
 * independent of speed. Implementations must be safe to call from the main thread (no blocking).
 */
interface AudioEngine {
    /** Replaces the loaded song. Tracks are memory-mapped, playback stops, position goes to 0. */
    fun load(tracks: List<EngineTrack>, durationFrames: Long)
    fun unload()

    /** User volume of a track (0f..2f). Multiplied with the automation gain. */
    fun setTrackGain(id: Int, gain: Float)

    /**
     * Piecewise-constant automation gain of a track: gains[i] applies from startFrames[i] (sorted) until the next point.
     * Before the first point gain is 1. Changes are ramped over [setAutomationFadeMs] to avoid clicks.
     */
    fun setTrackAutomation(id: Int, startFrames: LongArray, gains: FloatArray)
    fun setAutomationFadeMs(ms: Int)

    /**
     * Starts playback from the current position. If [countInBeats] > 0, first plays that many metronome clicks spaced by
     * [countInIntervalFrames] source frames (scaled by speed), then the song.
     */
    fun play(countInBeats: Int = 0, countInIntervalFrames: Long = 0)
    fun pause()
    fun seekTo(frame: Long)
    val positionFrames: Long
    val isPlaying: Boolean
    /** True once playback ran past the duration (engine pauses itself). Reset by seek/play. */
    val reachedEnd: Boolean

    /** Time-stretch ratio, pitch preserved (0.25..2.0). */
    fun setSpeed(ratio: Float)
    /** Pitch shift in semitones (fractional allowed), tempo preserved. */
    fun setPitchSemitones(semitones: Float)

    /** Loops [startFrame, endFrame). Every wrap increments [loopCount]. */
    fun setLoop(startFrame: Long, endFrame: Long)
    fun clearLoop()
    val loopCount: Int

    /** Beat grid for the metronome: beat positions and beat-in-bar (1 = downbeat, accented). */
    fun setBeatGrid(beatFrames: LongArray, beatInBar: IntArray)
    fun setMetronome(enabled: Boolean, gain: Float)

    /** Ramps the master gain to [target] over [durationMs] (fade in/out). */
    fun fadeMaster(target: Float, durationMs: Int)
    val masterGain: Float

    fun release()
}
