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
import com.bortho.sona.domain.Stem
import com.bortho.sona.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class SongViewModel @Inject constructor(
    private val repo: SonaRepository,
    private val files: SongFiles,
    val player: PlayerController,
) : ViewModel() {
    private var songId = -1L
    val peaks = MutableStateFlow(ByteArray(0))
    val busy = MutableStateFlow<String?>(null)
    val offsetSuggestion = MutableStateFlow<OffsetSuggestion?>(null)
    val message = MutableStateFlow<String?>(null)
    lateinit var band: StateFlow<BandEntity?>

    fun init(id: Long) {
        if (songId == id) return
        songId = id
        player.openSong(id)
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        band = repo.observeSong(id).flatMapLatest { s -> s?.let { repo.observeBand(it.bandId) } ?: flowOf(null) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)
        viewModelScope.launch {
            peaks.value = withContext(Dispatchers.IO) { files.peaks(id).takeIf { it.exists() }?.readBytes() ?: ByteArray(0) }
        }
    }

    private fun song(): SongEntity? = player.state.value.song

    fun updateSong(transform: (SongEntity) -> SongEntity) = viewModelScope.launch { song()?.let { repo.updateSong(transform(it)) } }
    fun updateSection(section: SectionEntity) = viewModelScope.launch { repo.updateSection(section) }
    fun splitAtPlayhead() = viewModelScope.launch { repo.splitAt(songId, player.state.value.positionMs) }
    fun moveStartToPlayhead(section: SectionEntity) = viewModelScope.launch { repo.moveSectionStart(section, player.state.value.positionMs) }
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
