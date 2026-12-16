package com.bortho.sona.player

import com.bortho.sona.analysis.Beat
import com.bortho.sona.audio.engine.AudioEngine
import com.bortho.sona.audio.engine.EngineTrack
import com.bortho.sona.audio.framesToMs
import com.bortho.sona.audio.msToFrames
import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.PcmCache
import com.bortho.sona.data.Roles
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SettingsRepository
import com.bortho.sona.data.SonaRepository
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.SongStatus
import com.bortho.sona.data.barsAfter
import com.bortho.sona.data.barsBefore
import com.bortho.sona.data.beatIntervalAt
import com.bortho.sona.data.beats
import com.bortho.sona.data.endOf
import com.bortho.sona.domain.Stem
import com.bortho.sona.domain.StemLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

enum class PlayMode { IDLE, SINGLE, SHOW, FOCUS, REVIEW }

/**
 * A stretch of a song played in focus/review mode: [startMs, endMs) including pre-roll ([startMs, sectionStartMs))
 * and post-roll ([sectionEndMs, endMs), the entry into what follows).
 */
data class Segment(
    val songId: Long, val songTitle: String, val sectionId: Long, val sectionName: String,
    val startMs: Long, val sectionStartMs: Long, val sectionEndMs: Long, val endMs: Long,
    /** Every section played by this segment: consecutive selected sections of a song are joined into one. */
    val sectionIds: List<Long> = listOf(sectionId),
)

/**
 * Groups the selected section indices of a song into runs of consecutive sections ([1, 2, 4] -> [1..2, 4..4]):
 * each run is studied as one stretch, with one pre-roll before it and one post-roll after it.
 */
fun consecutiveRuns(indices: List<Int>): List<IntRange> {
    val out = mutableListOf<IntRange>()
    for (i in indices.sorted()) {
        val last = out.lastOrNull()
        if (last != null && i == last.last + 1) out[out.lastIndex] = last.first..i else out += i..i
    }
    return out
}

/** Name of a run of sections: "Strofa", "Strofa + Ritornello", "Strofa → Bridge (4 sezioni)". */
fun runName(names: List<String>): String = when {
    names.size <= 3 -> names.joinToString(" + ")
    else -> "${names.first()} → ${names.last()} (${names.size} sezioni)"
}

/**
 * One step of a study session (a setlist song in show mode, a segment in focus/review), for the step bars.
 * [startMs], [mainStartMs], [mainEndMs] and [endMs] are song positions: the step plays [startMs, endMs),
 * [startMs, mainStartMs) is the pre-roll and [mainEndMs, endMs) the post-roll (both empty for show songs). [durationMs] is the real listening time at the song's speed.
 */
data class StudyStep(
    val songId: Long, val title: String, val subtitle: String,
    val startMs: Long, val mainStartMs: Long, val mainEndMs: Long, val endMs: Long, val durationMs: Long,
)

data class SpeedTrainerState(val currentPercent: Int, val targetPercent: Int, val stepPercent: Int, val repsPerStep: Int, val repsDone: Int)

data class PlayerState(
    val mode: PlayMode = PlayMode.IDLE,
    val bandId: Long? = null,
    val song: SongEntity? = null,
    val sections: List<SectionEntity> = emptyList(),
    val loading: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val sectionIndex: Int = -1,
    val loop: Pair<Long, Long>? = null,
    val loopCount: Int = 0,
    val speedTrainer: SpeedTrainerState? = null,
    val countInEnabled: Boolean = true,
    // show mode
    val showIndex: Int = 0,
    val showCount: Int = 0,
    val pauseRemainingSec: Int? = null,
    val pauseNote: String = "",
    val nextTitle: String? = null,
    // focus / review
    val segment: Segment? = null,
    val segmentIndex: Int = 0,
    val segmentCount: Int = 0,
    val awaitingRating: Boolean = false,
    val finished: Boolean = false,
    val error: String? = null,
    /** Steps of the current show/focus/review session (empty in single mode). */
    val steps: List<StudyStep> = emptyList(),
    /** One-off information for the user (e.g. songs skipped because their audio is only in the cloud). */
    val notice: String? = null,
) {
    /** Index of the current step in [steps]. */
    val stepIndex: Int get() = if (mode == PlayMode.SHOW) showIndex else segmentIndex
}

@Singleton
class PlayerController @Inject constructor(
    private val engine: AudioEngine,
    private val repo: SonaRepository,
    private val cache: PcmCache,
    private val settings: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()
    private val _position = MutableStateFlow(0L)
    /**
     * Exact playback position (ms), updated ~30 times a second. [PlayerState.positionMs] follows it coarsely
     * (every ~250 ms while playing) so that screens do not recompose on every tick; draw code and actions that
     * need precision read this one.
     */
    val position: StateFlow<Long> = _position.asStateFlow()

    /** Playback position right now (song ms), read from the engine: for timing taps. */
    fun exactPositionMs(): Long = framesToMs(engine.positionFrames)

    private var ticker: Job? = null
    private var observer: Job? = null
    private var modeJob: Job? = null
    /** Waits for the end of the current song/segment; always replaced (never cancels itself). */
    private var waitJob: Job? = null
    /** Step changes requested by the user (next/previous/goToStep): a newer request replaces an older one. */
    private var stepJob: Job? = null
    private var band: BandEntity? = null
    private var loaded: LoadedSong? = null
    private var showSongs: List<SongEntity> = emptyList()
    private var segments: List<Segment> = emptyList()
    private var fadingOut = false
    /** Remembered across modes and app restarts (DataStore). */
    private var countInPref = true
    /** Songs left out of the last focus/review session because their audio isn't on this device. */
    private var skippedCloudSongs = 0

    init {
        scope.launch {
            settings.settings.collect { st ->
                countInPref = st.countInEnabled
                _state.update { it.copy(countInEnabled = st.countInEnabled) }
            }
        }
    }

    private data class LoadedSong(val song: SongEntity, val stems: Set<Stem>, val offsetMs: Long, val beats: List<Beat>)

    // ------------------------------------------------------------------ public API

    /** Opens a song for practice (single mode) without starting playback. */
    fun openSong(songId: Long) = startMode(PlayMode.SINGLE) {
        loadSong(songId) ?: return@startMode
    }

    fun startShow(bandId: Long, fromSongId: Long? = null) = startMode(PlayMode.SHOW) {
        val all = repo.songs(bandId)
        showSongs = all.filter { it.status == SongStatus.READY }
        val inCloud = all.count { it.isCloudOnly() }
        if (showSongs.isEmpty()) return@startMode fail(if (inCloud > 0) NO_LOCAL_AUDIO else "Nessun brano pronto nella scaletta")
        _state.update { s -> s.copy(steps = showSongs.map { it.toStep() }, notice = skippedNotice(inCloud)) }
        val start = fromSongId?.let { id -> showSongs.indexOfFirst { it.id == id }.coerceAtLeast(0) } ?: 0
        playShowSong(start)
    }

    /** Focus mode: only the difficult sections of the whole setlist, in order, with pre-roll and fades. */
    fun startFocus(bandId: Long, maxMastery: Int = 2) = startMode(PlayMode.FOCUS) {
        segments = buildSegments(bandId) { it.difficult && it.mastery <= maxMastery }
        if (segments.isEmpty()) return@startMode fail(if (skippedCloudSongs > 0) NO_LOCAL_AUDIO else "Nessuna sezione difficile da studiare")
        publishSegmentSteps(bandId)
        _state.update { it.copy(notice = skippedNotice(skippedCloudSongs)) }
        playSegment(0)
    }

    /**
     * Smart review: difficult sections due for review first, weakest first; the user rates each segment (a run of
     * consecutive due sections is one segment, and its rating goes to all of them).
     */
    fun startReview(bandId: Long) = startMode(PlayMode.REVIEW) {
        val now = System.currentTimeMillis()
        val anyDue = repo.bandSections(bandId).any { it.difficult && it.srsDueAt <= now }
        val all = buildSegments(bandId) { it.difficult && (!anyDue || it.srsDueAt <= now) }
        val sections = repo.bandSections(bandId).associateBy { it.id }
        fun weakest(seg: Segment) = seg.sectionIds.minOf { sections[it]?.mastery ?: 0 }
        fun earliestDue(seg: Segment) = seg.sectionIds.minOf { sections[it]?.srsDueAt ?: 0 }
        segments = all.sortedWith(compareBy({ weakest(it) }, { earliestDue(it) }))
        if (segments.isEmpty()) return@startMode fail(if (skippedCloudSongs > 0) NO_LOCAL_AUDIO else "Nessuna sezione difficile da ripassare")
        publishSegmentSteps(bandId)
        _state.update { it.copy(notice = skippedNotice(skippedCloudSongs)) }
        playSegment(0)
    }

    fun togglePlay() {
        val s = _state.value
        if (s.loading || loaded == null) return
        if (s.pauseRemainingSec != null) { skipPause(); return }
        if (engine.isPlaying) engine.pause() else play()
        tickNow()
    }

    fun play() {
        val l = loaded ?: return
        val b = band
        val beats = if (_state.value.countInEnabled && b != null && b.countInBeats > 0 && _state.value.mode == PlayMode.SINGLE) b.countInBeats else 0
        val interval = msToFrames(l.beats.beatIntervalAt(framesToMs(engine.positionFrames)))
        if (engine.masterGain < 1f) engine.fadeMaster(1f, 10)
        engine.play(beats, interval)
    }

    fun pause() { engine.pause(); tickNow() }

    fun seekTo(ms: Long) {
        engine.seekTo(msToFrames(ms.coerceIn(0, _state.value.durationMs)))
        tickNow()
    }

    fun seekToSection(index: Int) {
        _state.value.sections.getOrNull(index)?.let { seekTo(it.startMs) }
    }

    fun setCountIn(enabled: Boolean) {
        countInPref = enabled
        _state.update { it.copy(countInEnabled = enabled) }
        scope.launch { settings.setCountInEnabled(enabled) }
    }

    /** Loops a time range (a section, several sections, or A-B). */
    fun setLoop(startMs: Long, endMs: Long) {
        if (endMs - startMs < 200) return
        engine.setLoop(msToFrames(startMs), msToFrames(endMs))
        _state.update { it.copy(loop = startMs to endMs, loopCount = 0) }
        val pos = framesToMs(engine.positionFrames)
        if (pos < startMs || pos >= endMs) seekTo(startMs)
    }

    fun clearLoop() {
        engine.clearLoop()
        _state.update { it.copy(loop = null, speedTrainer = null) }
        loaded?.let { engine.setSpeed(it.song.speed) }
    }

    /** Speed trainer on the current loop: starts slow and speeds up every N repetitions up to the target. */
    fun startSpeedTrainer() = scope.launch {
        val st = settings.current().speedTrainer
        if (_state.value.loop == null) return@launch
        engine.setSpeed(st.startPercent / 100f)
        _state.update { it.copy(speedTrainer = SpeedTrainerState(st.startPercent, st.targetPercent, st.stepPercent, st.repsPerStep, 0)) }
        seekTo(_state.value.loop!!.first)
    }

    fun stopSpeedTrainer() {
        _state.update { it.copy(speedTrainer = null) }
        loaded?.let { engine.setSpeed(it.song.speed) }
    }

    fun nextInMode() = changeStep {
        when (_state.value.mode) {
            PlayMode.SHOW -> if (_state.value.showIndex + 1 < showSongs.size) playShowSong(_state.value.showIndex + 1)
            PlayMode.FOCUS, PlayMode.REVIEW -> if (_state.value.segmentIndex + 1 < segments.size) playSegment(_state.value.segmentIndex + 1)
            else -> {}
        }
    }

    fun previousInMode() = changeStep {
        when (_state.value.mode) {
            PlayMode.SHOW -> playShowSong((_state.value.showIndex - 1).coerceAtLeast(0))
            PlayMode.FOCUS, PlayMode.REVIEW -> playSegment((_state.value.segmentIndex - 1).coerceAtLeast(0))
            else -> {}
        }
    }

    /** Jumps to step [index] of the current show/focus/review session (see [PlayerState.steps]). */
    fun goToStep(index: Int) = changeStep {
        when (_state.value.mode) {
            PlayMode.SHOW -> if (index in showSongs.indices) playShowSong(index)
            PlayMode.FOCUS, PlayMode.REVIEW -> if (index in segments.indices) playSegment(index)
            else -> {}
        }
    }

    fun skipPause() = scope.launch {
        if (_state.value.mode == PlayMode.SHOW && _state.value.pauseRemainingSec != null) {
            waitJob?.cancel()
            playShowSong(_state.value.showIndex + 1)
        }
    }

    /** Review rating for the current segment: 0 = da rifare, 1 = incerta, 2 = sicura. */
    fun rate(rating: Int) = scope.launch {
        val seg = _state.value.segment ?: return@launch
        repo.bandSections(_state.value.bandId ?: return@launch).filter { it.id in seg.sectionIds }.forEach { repo.rateSection(it, rating) }
        _state.update { it.copy(awaitingRating = false) }
        if (_state.value.segmentIndex + 1 < segments.size) playSegment(_state.value.segmentIndex + 1)
        else _state.update { it.copy(finished = true) }
    }

    fun replaySegment() = scope.launch { playSegment(_state.value.segmentIndex) }

    fun stop() {
        modeJob?.cancel(); waitJob?.cancel(); stepJob?.cancel(); ticker?.cancel(); observer?.cancel()
        engine.pause()
        engine.unload()
        loaded = null
        _state.value = PlayerState(countInEnabled = countInPref)
    }

    // ------------------------------------------------------------------ internals

    /**
     * Runs a user-requested step change, replacing a previous one still in progress (e.g. fading out), so that
     * quick taps on the step bar end on the last tapped step. Called from the UI only, never from [stepJob].
     */
    private fun changeStep(block: suspend () -> Unit): Job {
        stepJob?.cancel()
        return scope.launch { block() }.also { stepJob = it }
    }

    private fun SongEntity.toStep() = StudyStep(
        songId = id, title = title, subtitle = keyName.orEmpty(), startMs = 0, mainStartMs = 0, mainEndMs = durationMs, endMs = durationMs,
        durationMs = (durationMs / speed.coerceAtLeast(0.1f)).toLong(),
    )

    private suspend fun publishSegmentSteps(bandId: Long) {
        val speeds = repo.songs(bandId).associate { it.id to it.speed }
        val steps = segments.map { seg ->
            val speed = (speeds[seg.songId] ?: 1f).coerceAtLeast(0.1f)
            StudyStep(seg.songId, seg.sectionName, seg.songTitle, seg.startMs, seg.sectionStartMs, seg.sectionEndMs, seg.endMs, ((seg.endMs - seg.startMs) / speed).toLong())
        }
        _state.update { it.copy(steps = steps) }
    }

    private fun startMode(mode: PlayMode, block: suspend () -> Unit) {
        modeJob?.cancel()
        waitJob?.cancel()
        stepJob?.cancel()
        engine.pause()
        engine.clearLoop()
        _state.value = PlayerState(mode = mode, loading = true, countInEnabled = countInPref)
        modeJob = scope.launch {
            try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { fail(e.message ?: "Errore") }
        }
        ensureTicker()
    }

    private fun fail(message: String) = _state.update { it.copy(loading = false, error = message) }

    private fun SongEntity.isCloudOnly() = status == SongStatus.REMOTE || status == SongStatus.DOWNLOADING

    private fun skippedNotice(count: Int): String? = when (count) {
        0 -> null
        1 -> "1 brano saltato: il suo audio è solo nel cloud (scaricalo dalla scaletta)"
        else -> "$count brani saltati: il loro audio è solo nel cloud (scaricalo dalla scaletta)"
    }

    /** Loads a song into the engine (if not already loaded) and keeps its mix in sync with DB edits. */
    private suspend fun loadSong(songId: Long): SongEntity? {
        val song = repo.song(songId) ?: return null.also { fail("Brano non trovato") }
        if (song.status != SongStatus.READY) return null.also { fail(if (song.isCloudOnly()) "L'audio del brano non è ancora su questo dispositivo" else "Il brano non è ancora pronto") }
        band = repo.band(song.bandId)
        val sections = repo.sections(songId)
        _state.update { it.copy(loading = true, bandId = song.bandId, song = song, sections = sections, durationMs = song.durationMs) }
        if (loaded?.song?.id != songId) loadTracks(song)
        applyMix(song, sections)
        _state.update { it.copy(loading = false, error = null) }
        observeSong(songId)
        return song
    }

    private suspend fun loadTracks(song: SongEntity, keepPosition: Boolean = false) {
        val pos = engine.positionFrames
        val wasPlaying = engine.isPlaying
        val tracks = mutableListOf<EngineTrack>()
        val stems = mutableSetOf<Stem>()
        for (stem in Stem.entries) {
            val pcm = cache.get(song.id, stem) ?: continue
            val offset = if (stem == Stem.CLICK || stem == Stem.COUNTER) msToFrames(song.inEarOffsetMs) else 0
            tracks += EngineTrack(stem.ordinal, pcm, offset)
            stems += stem
        }
        engine.load(tracks, msToFrames(song.durationMs))
        val beats = song.beats()
        engine.setBeatGrid(LongArray(beats.size) { msToFrames(beats[it].timeMs) }, IntArray(beats.size) { beats[it].beatInBar })
        loaded = LoadedSong(song, stems, song.inEarOffsetMs, beats)
        if (keepPosition) {
            engine.seekTo(pos)
            if (wasPlaying) engine.play()
        }
    }

    /** Gains, section-role automation, speed, pitch and metronome from the DB state. */
    private fun applyMix(song: SongEntity, sections: List<SectionEntity>) {
        val b = band ?: return
        engine.setTrackGain(Stem.REST.ordinal, song.gainRest)
        engine.setTrackGain(Stem.GUITAR.ordinal, song.gainGuitar)
        engine.setTrackGain(Stem.LEAD.ordinal, song.gainLead)
        engine.setTrackGain(Stem.RHYTHM.ordinal, song.gainRhythm)
        engine.setTrackGain(Stem.CLICK.ordinal, song.gainClick)
        engine.setTrackGain(Stem.COUNTER.ordinal, song.gainCounter)
        val layout = song.stemLayout ?: StemLayout.SINGLE_GUITAR
        val guitarStems = if (layout == StemLayout.SINGLE_GUITAR) listOf(Stem.GUITAR) else listOf(Stem.LEAD, Stem.RHYTHM)
        val starts = LongArray(sections.size.coerceAtLeast(1)) { if (sections.isEmpty()) 0 else msToFrames(sections[it].startMs) }
        for (stem in guitarStems) {
            val gains = FloatArray(starts.size) { i ->
                // Default: all guitars muted.
                if (sections.isEmpty()) 0f
                else Roles.stemGains(sections[i].role, layout)[stem] ?: 0f
            }
            engine.setTrackAutomation(stem.ordinal, starts, gains)
        }
        if (_state.value.speedTrainer == null) engine.setSpeed(song.speed)
        engine.setPitchSemitones(song.pitchSemitones)
        engine.setMetronome(song.metronomeOn, song.metronomeGain)
    }

    /** Re-applies edits made while the song is loaded (roles, volumes, offset, speed...). */
    private fun observeSong(songId: Long) {
        observer?.cancel()
        observer = scope.launch {
            combine(repo.observeSong(songId).filterNotNull(), repo.observeSections(songId)) { s, sec -> s to sec }.collect { (song, sections) ->
                val l = loaded ?: return@collect
                if (l.song.id != songId) return@collect
                val stemsNow = Stem.entries.filter { cache.get(song.id, it) != null }.toSet()
                if (song.inEarOffsetMs != l.offsetMs || stemsNow != l.stems || song.beatsJson != l.song.beatsJson) loadTracks(song, keepPosition = true)
                else loaded = l.copy(song = song)
                band = repo.band(song.bandId)
                applyMix(song, sections)
                _state.update { it.copy(song = song, sections = sections) }
            }
        }
    }

    private suspend fun playShowSong(index: Int) {
        waitJob?.cancel()
        if (index >= showSongs.size) { engine.pause(); _state.update { it.copy(finished = true, pauseRemainingSec = null) }; return }
        _state.update { it.copy(showIndex = index, showCount = showSongs.size, pauseRemainingSec = null, finished = false, nextTitle = showSongs.getOrNull(index + 1)?.title) }
        val song = loadSong(showSongs[index].id) ?: return
        engine.clearLoop()
        engine.seekTo(0)
        engine.fadeMaster(1f, 10)
        val b = band
        val beats = loaded?.beats.orEmpty()
        engine.play(b?.countInBeats ?: 0, msToFrames(beats.beatIntervalAt(beats.firstOrNull()?.timeMs ?: 0)))
        // When the song ends: pause with countdown and transition note, then the next one.
        waitJob = scope.launch {
            while (isActive && !engine.reachedEnd) delay(100)
            if (!isActive) return@launch
            val next = showSongs.getOrNull(index + 1)
            if (next == null) { _state.update { it.copy(finished = true) }; return@launch }
            val pause = song.customPauseSec ?: (b?.defaultPauseSec ?: 0)
            // Pre-decode the next song while waiting.
            launch { Stem.entries.forEach { cache.get(next.id, it) } }
            for (left in pause downTo 1) {
                _state.update { it.copy(pauseRemainingSec = left, pauseNote = song.transitionNote, nextTitle = next.title) }
                delay(1000)
            }
            scope.launch { playShowSong(index + 1) }
        }
    }

    private suspend fun buildSegments(bandId: Long, filter: (SectionEntity) -> Boolean): List<Segment> {
        val b = repo.band(bandId) ?: return emptyList()
        band = b
        val sections = repo.bandSections(bandId).groupBy { it.songId }
        val out = mutableListOf<Segment>()
        val all = repo.songs(bandId)
        skippedCloudSongs = all.count { song -> song.isCloudOnly() && sections[song.id].orEmpty().any(filter) }
        for (song in all.filter { it.status == SongStatus.READY }) {
            val list = sections[song.id].orEmpty()
            val beats = song.beats()
            // Consecutive selected sections play as one stretch: no pre/post-roll in between.
            for (run in consecutiveRuns(list.indices.filter { filter(list[it]) })) {
                val first = list[run.first]
                val start = beats.barsBefore(first.startMs, b.prerollBars)
                val runEnd = list.endOf(run.last, song.durationMs)
                val end = beats.barsAfter(runEnd, b.postrollBars, song.durationMs)
                val ids = run.map { list[it].id }
                out += Segment(song.id, song.title, first.id, runName(run.map { list[it].name }), start, first.startMs, runEnd, end, ids)
            }
        }
        return out
    }

    private suspend fun playSegment(index: Int) {
        waitJob?.cancel()
        val seg = segments.getOrNull(index) ?: run { _state.update { it.copy(finished = true) }; engine.pause(); return }
        val b = band
        val fade = b?.fadeMs ?: 1500
        if (engine.isPlaying) { engine.fadeMaster(0f, fade / 2); delay(fade / 2L) }
        engine.pause()
        _state.update { it.copy(segment = seg, segmentIndex = index, segmentCount = segments.size, awaitingRating = false, finished = false) }
        loadSong(seg.songId) ?: return
        _state.update { it.copy(segment = seg, segmentIndex = index, segmentCount = segments.size) }
        engine.clearLoop()
        engine.seekTo(msToFrames(seg.startMs))
        engine.fadeMaster(0f, 0)
        engine.play()
        engine.fadeMaster(1f, fade)
        fadingOut = false
        // Fade out before the end of the segment, then move on (focus) or ask for a rating (review).
        waitJob = scope.launch {
            val mode = _state.value.mode
            while (isActive) {
                val pos = framesToMs(engine.positionFrames)
                val speed = loaded?.song?.speed ?: 1f
                val fadeSourceMs = (fade * speed).toLong()
                if (!fadingOut && pos >= seg.endMs - fadeSourceMs) { engine.fadeMaster(0f, fade); fadingOut = true }
                if (pos >= seg.endMs || engine.reachedEnd) break
                delay(30)
            }
            if (!isActive) return@launch
            engine.pause()
            if (mode == PlayMode.REVIEW) _state.update { it.copy(awaitingRating = true) }
            else {
                delay(400)
                scope.launch { playSegment(index + 1) }
            }
        }
    }

    private fun ensureTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) { tickNow(); delay(33) }
        }
    }

    private fun tickNow() {
        val pos = framesToMs(engine.positionFrames)
        _position.value = pos
        _state.update { s ->
            val idx = s.sections.indexOfLast { it.startMs <= pos }
            var trainer = s.speedTrainer
            val loops = engine.loopCount
            if (trainer != null && loops != s.loopCount) {
                val reps = trainer.repsDone + (loops - s.loopCount).coerceAtLeast(0)
                trainer = if (reps >= trainer.repsPerStep && trainer.currentPercent < trainer.targetPercent) {
                    val next = (trainer.currentPercent + trainer.stepPercent).coerceAtMost(trainer.targetPercent)
                    engine.setSpeed(next / 100f)
                    trainer.copy(currentPercent = next, repsDone = 0)
                } else trainer.copy(repsDone = reps)
            }
            val playing = engine.isPlaying
            val coarse = if (playing && pos >= s.positionMs && pos - s.positionMs < 250) s.positionMs else pos
            s.copy(positionMs = coarse, isPlaying = playing, sectionIndex = idx, loopCount = loops, speedTrainer = trainer)
        }
    }

    private companion object {
        const val NO_LOCAL_AUDIO = "L'audio dei brani è solo nel cloud: scaricalo dalla scaletta (menu ⋮ › Scarica tutto l'audio)"
    }
}
