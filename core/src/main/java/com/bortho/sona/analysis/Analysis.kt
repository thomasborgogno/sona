package com.bortho.sona.analysis

import com.bortho.sona.audio.PcmFile
import kotlinx.serialization.Serializable

/** A beat of the tempo map. [beatInBar] starts at 1 (1 = downbeat). */
@Serializable
data class Beat(val timeMs: Long, val beatInBar: Int)

/** Automatically detected section; [name] is a best-guess Italian label (Intro, Strofa, Ritornello, Assolo, Finale...). */
data class DetectedSection(val startMs: Long, val endMs: Long, val name: String)

data class AnalysisResult(
    val beats: List<Beat>,
    /** Median tempo, for display. */
    val bpm: Double,
    /** Key in Italian notation, e.g. "Mi minore", "Sol maggiore"; null if undetermined. */
    val key: String?,
    /** Contiguous, cover the whole song, boundaries on downbeats. */
    val sections: List<DetectedSection>,
)

interface AudioAnalyzer {
    /** Analyzes the live mix (stereo or mono 48 kHz PCM). CPU heavy: call off the main thread. */
    suspend fun analyze(mix: PcmFile, onProgress: (Float) -> Unit = {}): AnalysisResult

    /**
     * Re-tracks the beats of [pcm] around a known tempo ([bpm], e.g. tapped by the user): the beats lock onto the
     * audio onsets and follow slow tempo drift. Returns the beat times (ms), empty if nothing could be tracked.
     */
    suspend fun trackBeats(pcm: PcmFile, bpm: Double, onProgress: (Float) -> Unit = {}): List<Long> = emptyList()
}

/** [offsetMs]: song time at which click-track time 0 plays (may be negative). [confidence] 0..1. */
data class OffsetSuggestion(val offsetMs: Long, val confidence: Float)

interface ClickAligner {
    /** Suggests the offset aligning the in-ear [click] track to the live [mix]. */
    suspend fun suggestOffset(mix: PcmFile, click: PcmFile): OffsetSuggestion
}
