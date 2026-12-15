package com.bortho.sona.data

import com.bortho.sona.analysis.Beat
import kotlinx.serialization.json.Json

private val json = Json { ignoreUnknownKeys = true }

fun SongEntity.beats(): List<Beat> = beatsJson?.let { runCatching { json.decodeFromString<List<Beat>>(it) }.getOrNull() } ?: emptyList()
fun encodeBeats(beats: List<Beat>): String = json.encodeToString(beats)

/** Pause after this song in show mode. */
fun SongEntity.pauseSec(band: BandEntity): Int = customPauseSec ?: band.defaultPauseSec

/** End of a section = start of the next one, or the song end. */
fun List<SectionEntity>.endOf(index: Int, durationMs: Long): Long = getOrNull(index + 1)?.startMs ?: durationMs

/** Start time (ms) of the downbeat [bars] bars before [timeMs]; falls back to 2 s per bar without a tempo map. */
fun List<Beat>.barsBefore(timeMs: Long, bars: Int): Long {
    if (bars <= 0) return timeMs
    val downbeats = filter { it.beatInBar == 1 }.map { it.timeMs }
    if (downbeats.isEmpty()) return (timeMs - bars * 2000L).coerceAtLeast(0)
    val idx = downbeats.indexOfLast { it <= timeMs + 50 }
    if (idx < 0) return 0
    return if (idx - bars < 0) 0 else downbeats[idx - bars]
}

/**
 * Time (ms) of the downbeat [bars] bars after the bar starting at [timeMs] (a section end is normally a downbeat),
 * capped at [durationMs]; falls back to 2 s per bar without a tempo map.
 */
fun List<Beat>.barsAfter(timeMs: Long, bars: Int, durationMs: Long): Long {
    if (bars <= 0) return timeMs
    val downbeats = filter { it.beatInBar == 1 }.map { it.timeMs }
    if (downbeats.isEmpty()) return (timeMs + bars * 2000L).coerceAtMost(durationMs)
    val idx = downbeats.indexOfFirst { it >= timeMs - 50 }
    if (idx < 0) return durationMs
    return downbeats.getOrNull(idx + bars)?.coerceAtMost(durationMs) ?: durationMs
}

/** Average beat interval around [timeMs], ms (for the count-in). */
fun List<Beat>.beatIntervalAt(timeMs: Long): Long {
    if (size < 2) return 500
    val i = indexOfFirst { it.timeMs >= timeMs }.let { if (it < 0) size - 1 else it }.coerceIn(1, size - 1)
    val lo = (i - 4).coerceAtLeast(1)
    val hi = (i + 4).coerceAtMost(size - 1)
    return ((this[hi].timeMs - this[lo - 1].timeMs) / (hi - lo + 1)).coerceIn(200, 2000)
}

/** Nearest downbeat to [timeMs] (or [timeMs] itself without a tempo map). */
fun List<Beat>.snapToBar(timeMs: Long): Long =
    filter { it.beatInBar == 1 }.minByOrNull { kotlin.math.abs(it.timeMs - timeMs) }?.timeMs ?: timeMs

fun List<Beat>.snapToBeat(timeMs: Long): Long = minByOrNull { kotlin.math.abs(it.timeMs - timeMs) }?.timeMs ?: timeMs

/**
 * Start of the bar before [timeMs]. A position just after a downbeat (within [graceMs]) counts as being on it, so
 * repeated taps keep going back one bar at a time. Without a beat grid, steps back 2 s.
 */
fun List<Beat>.previousBarStart(timeMs: Long, graceMs: Long = 300): Long =
    lastOrNull { it.beatInBar == 1 && it.timeMs < timeMs - graceMs }?.timeMs ?: if (isEmpty()) (timeMs - 2000).coerceAtLeast(0) else 0

/** Start of the bar after [timeMs], or null at the last bar. Without a beat grid, steps forward 2 s. */
fun List<Beat>.nextBarStart(timeMs: Long): Long? =
    if (isEmpty()) timeMs + 2000 else firstOrNull { it.beatInBar == 1 && it.timeMs > timeMs + 50 }?.timeMs
