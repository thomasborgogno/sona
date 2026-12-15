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

@HiltViewModel
class SongViewModel @Inject constructor(
    private val repo: SonaRepository,
    private val files: SongFiles,
    val player: PlayerController,
    private val sync: SyncManager,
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
