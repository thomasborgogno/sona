package com.bortho.sona.ui.song

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bortho.sona.analysis.OffsetSuggestion
import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SonaRepository
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.SongFiles
import com.bortho.sona.data.SongStatus
import com.bortho.sona.sync.SyncManager
import com.bortho.sona.domain.Stem
import com.bortho.sona.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlinx.coroutines.sync.withLock
import com.bortho.sona.analysis.Beat
import com.bortho.sona.analysis.AudioAnalyzer
import com.bortho.sona.data.PcmCache
import com.bortho.sona.data.BeatGrid
import com.bortho.sona.data.beats
import com.bortho.sona.data.encodeBeats

@HiltViewModel
class SongViewModel @Inject constructor(
    private val repo: SonaRepository,
    private val files: SongFiles,
    val player: PlayerController,
    private val sync: SyncManager,
    private val analyzer: AudioAnalyzer,
    private val pcmCache: PcmCache,
) : ViewModel() {
    private var songId = -1L
    val peaks = MutableStateFlow(ByteArray(0))
    val busy = MutableStateFlow<String?>(null)
    val offsetSuggestion = MutableStateFlow<OffsetSuggestion?>(null)
    val message = MutableStateFlow<String?>(null)
    lateinit var band: StateFlow<BandEntity?>
    /** The song while its audio is only in the cloud / downloading (null once it's on the device). */
    val cloudSong = MutableStateFlow<SongEntity?>(null)

    fun init(id: Long) {
        if (songId == id) return
        songId = id
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        band = repo.observeSong(id).flatMapLatest { s -> s?.let { repo.observeBand(it.bandId) } ?: flowOf(null) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)
        viewModelScope.launch {
            val song = repo.song(id)
            if (song != null && (song.status == SongStatus.REMOTE || song.status == SongStatus.DOWNLOADING)) {
                // Opening a song that is only in the cloud downloads its audio first (with progress), then loads it.
                player.stop()
                cloudSong.value = song
                if (song.status == SongStatus.REMOTE && song.remoteStemsVersion > 0) sync.download(id)
                val ready = repo.observeSong(id).onEach { cloudSong.value = it }.first { it == null || it.status == SongStatus.READY }
                cloudSong.value = null
                if (ready == null) return@launch
            }
            player.openSong(id)
            peaks.value = withContext(Dispatchers.IO) { files.peaks(id).takeIf { it.exists() }?.readBytes() ?: ByteArray(0) }
        }
    }

    fun retryDownload() = sync.download(songId)

    // ---- Beat grid corrections (metronome, bars). Undo within this screen. ----
    private val gridUndo = ArrayDeque<Pair<String?, Double?>>()
    val canUndoGrid = MutableStateFlow(false)
    private val gridLock = kotlinx.coroutines.sync.Mutex()

    /** Applies [transform] to the current beat grid (read fresh from the DB, so quick taps chain correctly). */
    fun editGrid(transform: (List<Beat>, SongEntity) -> List<Beat>) = viewModelScope.launch {
        gridLock.withLock {
            val s = repo.song(songId) ?: return@withLock
            val new = transform(s.beats(), s)
            if (new.size < 2) return@withLock
            gridUndo.addLast(s.beatsJson to s.bpm)
            canUndoGrid.value = true
            repo.updateSong(s.copy(beatsJson = encodeBeats(new), bpm = BeatGrid.bpm(new) ?: s.bpm))
        }
    }

    fun undoGrid() = viewModelScope.launch {
        gridLock.withLock {
            val (json, bpm) = gridUndo.removeLastOrNull() ?: return@withLock
            canUndoGrid.value = gridUndo.isNotEmpty()
            repo.song(songId)?.let { repo.updateSong(it.copy(beatsJson = json, bpm = bpm)) }
        }
    }

    // ---- Tap tempo: the user taps along, the app derives the tempo and locks the beats onto the track. ----
    /** Song positions (ms) of the taps of the current attempt. */
    val taps = MutableStateFlow<List<Long>>(emptyList())
    /** Progress while the beats are being re-tracked on the audio (null when idle). */
    val tapAligning = MutableStateFlow<Float?>(null)

    fun startTapping() {
        taps.value = emptyList()
        if (!player.state.value.isPlaying) player.togglePlay()
    }

    fun tap() {
        if (player.state.value.isPlaying && tapAligning.value == null) taps.value = taps.value + player.exactPositionMs()
    }

    fun clearTaps() { taps.value = emptyList() }

    /** Tempo of the taps (BPM), robust to an uneven or missed tap; null with fewer than 4 taps. */
    fun tapBpm(t: List<Long> = taps.value): Double? =
        if (t.size < 4) null else BeatGrid.fitRegular(t.map { Beat(it, 1) })?.first?.let { 60_000.0 / it }

    /**
     * Re-tracks the beats of the band stem around the tapped tempo (they lock onto the drums and follow tempo
     * changes) and puts beat 1 on the beat nearest the first tap. Falls back to a steady grid through the taps if
     * nothing can be tracked.
     */
    fun applyTaps() = viewModelScope.launch {
        val t = taps.value
        val bpm = tapBpm(t) ?: return@launch
        val pcm = pcmCache.get(songId, Stem.REST) ?: pcmCache.get(songId, Stem.GUITAR)
        tapAligning.value = 0f
        val tracked = try {
            pcm?.let { analyzer.trackBeats(it, bpm) { p -> tapAligning.value = p } }.orEmpty()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyList()
        } finally {
            tapAligning.value = null
        }
        editGrid { b, s ->
            val bpb = BeatGrid.beatsPerBar(b)
            val times = if (tracked.size >= 8) tracked
                else BeatGrid.regular(60_000.0 / bpm, t.first().toDouble(), bpb, s.durationMs).map { it.timeMs }
            BeatGrid.setDownbeat(times.map { Beat(it, 0) }, t.first(), bpb)
        }
        taps.value = emptyList()
        message.value = if (tracked.size >= 8) "Battiti agganciati alla traccia (%.1f BPM)".format(bpm)
            else "Tempo costante dai tocchi (%.1f BPM): non è stato possibile agganciarlo alla traccia".format(bpm)
    }

    fun downbeatAtPlayhead() { val at = player.position.value; editGrid { b, _ -> BeatGrid.setDownbeat(b, at) } }

    /** Replaces the detected beats with a steady tempo fitted to them, downbeat where most detected ones fall. */
    fun makeRegular() = editGrid { b, s ->
        val (period, anchor) = BeatGrid.fitRegular(b) ?: return@editGrid b
        BeatGrid.regular(period, anchor, BeatGrid.beatsPerBar(b), s.durationMs)
    }

    /** Steady grid at [bpm], keeping the downbeat nearest the playhead where it is (so that's where it lines up). */
    fun setBpm(bpm: Double) {
        val at = player.position.value
        editGrid { b, s ->
            val down = b.filter { it.beatInBar == 1 }.minByOrNull { kotlin.math.abs(it.timeMs - at) } ?: b.first()
            BeatGrid.regular(60_000.0 / bpm.coerceIn(30.0, 300.0), down.timeMs.toDouble(), BeatGrid.beatsPerBar(b), s.durationMs)
        }
    }

    private fun song(): SongEntity? = player.state.value.song

    fun updateSong(transform: (SongEntity) -> SongEntity) = viewModelScope.launch { song()?.let { repo.updateSong(transform(it)) } }
    fun updateSection(section: SectionEntity) = viewModelScope.launch { repo.updateSection(section) }
    fun splitAtPlayhead() = viewModelScope.launch { repo.splitAt(songId, player.position.value) }
    fun moveStartToPlayhead(section: SectionEntity) = viewModelScope.launch { repo.moveSectionStart(section, player.position.value) }
    fun moveStart(section: SectionEntity, ms: Long) = viewModelScope.launch { repo.moveSectionStart(section, ms) }
    fun deleteSection(section: SectionEntity) = viewModelScope.launch { repo.deleteSection(section) }

    fun importInEar(stem: Stem, uri: Uri) = viewModelScope.launch {
        busy.value = if (stem == Stem.CLICK) "Importazione click e calcolo offset…" else "Importazione counter…"
        try {
            val suggestion = repo.importInEar(songId, stem, uri)
            if (suggestion != null) offsetSuggestion.value = suggestion
        } catch (e: Exception) {
            message.value = "Importazione non riuscita: ${e.message}"
        } finally {
            busy.value = null
        }
    }

    fun removeInEar(stem: Stem) = viewModelScope.launch { repo.removeInEar(songId, stem) }

    fun suggestOffset() = viewModelScope.launch {
        busy.value = "Calcolo dell'offset…"
        try {
            offsetSuggestion.value = repo.suggestInEarOffset(songId)
        } catch (e: Exception) {
            message.value = "Calcolo non riuscito: ${e.message}"
        } finally {
            busy.value = null
        }
    }

    fun applyOffset(ms: Long) {
        offsetSuggestion.value = null
        updateSong { it.copy(inEarOffsetMs = ms) }
    }

    override fun onCleared() {
        player.stop()
    }
}
