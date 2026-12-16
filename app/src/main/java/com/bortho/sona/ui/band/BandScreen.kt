package com.bortho.sona.ui.band

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.TextButton
import androidx.compose.material3.animateFloatingActionButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.DpOffset
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import com.bortho.sona.ui.common.SonaIcons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TheaterComedy
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MediumExtendedFloatingActionButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SonaRepository
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.SongStatus
import com.bortho.sona.data.pauseSec
import com.bortho.sona.player.PlayMode
import com.bortho.sona.sync.AccountRepository
import com.bortho.sona.sync.SyncManager
import com.bortho.sona.ui.common.ActionIcon
import com.bortho.sona.ui.common.BackButton
import com.bortho.sona.ui.common.ConfirmDialog
import com.bortho.sona.ui.common.DialogButton
import com.bortho.sona.ui.common.TextInputDialog
import com.bortho.sona.ui.common.formatDuration
import com.bortho.sona.ui.common.formatTime
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import javax.inject.Inject

@HiltViewModel
class BandViewModel @Inject constructor(private val repo: SonaRepository, private val sync: SyncManager, accounts: AccountRepository) : ViewModel() {
    val signedIn = accounts.account.map { it != null }.stateIn(viewModelScope, SharingStarted.Eagerly, accounts.account.value != null)
    private var bandId = -1L
    lateinit var band: StateFlow<BandEntity?>
    lateinit var songs: StateFlow<List<SongEntity>>
    lateinit var sections: StateFlow<List<SectionEntity>>

    fun init(id: Long) {
        if (bandId == id) return
        bandId = id
        band = repo.observeBand(id).stateIn(viewModelScope, SharingStarted.Eagerly, null)
        songs = repo.observeSongs(id).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
        sections = repo.observeBandSections(id).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    }

    fun import(uris: List<Uri>) = viewModelScope.launch { repo.importSongs(bandId, uris) }
    fun reorder(ids: List<Long>) = viewModelScope.launch { repo.reorder(bandId, ids) }
    fun rename(song: SongEntity, title: String) = viewModelScope.launch { repo.updateSong(song.copy(title = title.trim())) }
    fun delete(song: SongEntity) = viewModelScope.launch {
        if (song.status == SongStatus.DOWNLOADING) sync.cancelDownload(song.id)
        repo.deleteSong(song)
    }
    fun download(song: SongEntity) = sync.download(song.id)
    fun downloadAll() = sync.downloadAll(bandId)
    fun reprocess(song: SongEntity) = viewModelScope.launch { repo.reprocess(song.id) }
    fun cancel(song: SongEntity) = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { repo.cancelProcessing(song.id) }
    fun saveBand(b: BandEntity) = viewModelScope.launch { repo.updateBand(b) }
    fun deleteBand(onDone: () -> Unit) = viewModelScope.launch { band.value?.let { repo.deleteBand(it) }; onDone() }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun BandScreen(
    bandId: Long,
    onBack: () -> Unit,
    onOpenSong: (Long) -> Unit,
    onPractice: (PlayMode, Int, Long?) -> Unit,
    onTuner: () -> Unit,
    vm: BandViewModel = hiltViewModel(),
) {
    vm.init(bandId)
    val band by vm.band.collectAsState()
    val songs by vm.songs.collectAsState()
    val sections by vm.sections.collectAsState()
    val signedIn by vm.signedIn.collectAsState()
    var editingBand by remember { mutableStateOf(false) }
    var deletingBand by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<SongEntity?>(null) }
    var deleting by remember { mutableStateOf<SongEntity?>(null) }
    var focusDialog by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    // Reordering is rare: drag handles only appear in this mode, entered from the top bar menu.
    var reordering by rememberSaveable { mutableStateOf(false) }
    BackHandler(reordering) { reordering = false }

    // Local copy for smooth drag & drop; persisted on drop.
    var order by remember { mutableStateOf(songs) }
    LaunchedEffect(songs) { order = songs }
    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        val headerCount = 1
        val f = from.index - headerCount
        val t = to.index - headerCount
        if (f in order.indices && t in order.indices) order = order.toMutableList().apply { add(t, removeAt(f)) }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) vm.import(uris) }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            // Single-line bar: the band name stays next to the back button instead of taking a second row.
            TopAppBar(
                title = {
                    val motion = MaterialTheme.motionScheme
                    AnimatedContent(reordering, transitionSpec = { fadeIn(motion.defaultEffectsSpec()).togetherWith(fadeOut(motion.fastEffectsSpec())) }, label = "title") { r ->
                        Text(if (r) "Riordina i brani" else band?.name ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = { if (reordering) ActionIcon(Icons.Default.Close, "Fine riordino") { reordering = false } else BackButton(onBack) },
                actions = {
                    if (reordering) {
                        TextButton(onClick = { reordering = false }, shapes = ButtonDefaults.shapes()) { Text("Fine") }
                        return@TopAppBar
                    }
                    ActionIcon(SonaIcons.TuningFork, "Accordatore", onClick = onTuner)
                    ActionIcon(Icons.Default.MoreVert, "Altro") { menu = true }
                    DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.large, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        if (songs.size > 1) {
                            DropdownMenuItem(text = { Text("Riordina brani") }, leadingIcon = { Icon(Icons.Default.SwapVert, null) }, onClick = { menu = false; reordering = true })
                        }
                        DropdownMenuItem(text = { Text("Impostazioni band") }, leadingIcon = { Icon(Icons.Default.Settings, null) }, onClick = { menu = false; editingBand = true })
                        // Audio of songs that is only (or newer) in the cloud.
                        if (signedIn && songs.any { it.needsDownload() }) {
                            DropdownMenuItem(text = { Text("Scarica tutto l'audio") }, leadingIcon = { Icon(Icons.Default.CloudDownload, null) }, onClick = { menu = false; vm.downloadAll() })
                        }
                        DropdownMenuItem(text = { Text("Elimina band") }, leadingIcon = { Icon(Icons.Default.Delete, null) }, onClick = { menu = false; deletingBand = true })
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            // Expressive medium FAB; collapses to its icon once the header has scrolled away.
            MediumExtendedFloatingActionButton(
                text = { Text("Aggiungi brani") },
                icon = { Icon(Icons.Default.Add, null) },
                onClick = { picker.launch(arrayOf("audio/*", "video/*")) },
                expanded = listState.firstVisibleItemIndex == 0,
                modifier = Modifier.animateFloatingActionButton(visible = !reordering, alignment = Alignment.BottomEnd),
            )
        },
    ) { padding ->
        val b = band ?: return@Scaffold
        val ready = songs.filter { it.status == SongStatus.READY }
        val totalMs = songs.sumOf { it.durationMs } + songs.dropLast(1).sumOf { it.pauseSec(b) * 1000L }
        val difficult = sections.count { it.difficult }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            item(key = "header") {
                Card(
                    Modifier.padding(bottom = 14.dp),
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Column(Modifier.padding(20.dp).fillMaxWidth()) {
                        Text("${songs.size} ${if (songs.size == 1) "brano" else "brani"} · durata stimata ${formatDuration(totalMs)}", style = MaterialTheme.typography.titleMediumEmphasized)
                        Text("Pausa tra i brani: ${b.defaultPauseSec} s · $difficult sezioni difficili", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(12.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(enabled = ready.isNotEmpty(), onClick = { onPractice(PlayMode.SHOW, 2, null) }, shapes = ButtonDefaults.shapes()) {
                                Icon(Icons.Default.TheaterComedy, null); Spacer(Modifier.width(8.dp)); Text("Show completo")
                            }
                            FilledTonalButton(enabled = difficult > 0, onClick = { focusDialog = true }, shapes = ButtonDefaults.shapes()) {
                                Icon(Icons.Default.Whatshot, null); Spacer(Modifier.width(8.dp)); Text("Studio concentrato")
                            }
                            FilledTonalButton(enabled = difficult > 0, onClick = { onPractice(PlayMode.REVIEW, 2, null) }, shapes = ButtonDefaults.shapes()) {
                                Icon(Icons.Default.Psychology, null); Spacer(Modifier.width(8.dp)); Text("Ripasso intelligente")
                            }
                        }
                    }
                }
            }
            items(order, key = { it.id }) { song ->
                // The library applies this to the items not being dragged (it must not fight the drag offset).
                val motion = MaterialTheme.motionScheme
                ReorderableItem(
                    reorderState, key = song.id,
                    animateItemModifier = Modifier.animateItem(fadeInSpec = motion.defaultEffectsSpec(), placementSpec = motion.fastSpatialSpec(), fadeOutSpec = motion.fastEffectsSpec()),
                ) { dragging ->
                    SongRow(
                        index = order.indexOf(song) + 1,
                        count = order.size,
                        song = song,
                        difficult = sections.count { it.songId == song.id && it.difficult },
                        elevated = dragging,
                        reordering = reordering,
                        handle = {
                            Icon(
                                Icons.Default.DragHandle, "Trascina",
                                modifier = Modifier.draggableHandle(onDragStopped = { vm.reorder(order.map { it.id }) }).padding(12.dp),
                            )
                        },
                        // A song only in the cloud opens too: the song screen downloads its audio first.
                        onClick = { if (song.status == SongStatus.READY || song.canDownload() || song.status == SongStatus.DOWNLOADING) onOpenSong(song.id) },
                        onPlayFrom = { onPractice(PlayMode.SHOW, 2, song.id) },
                        onRename = { renaming = song },
                        onDelete = { deleting = song },
                        onReprocess = { vm.reprocess(song) },
                        onCancel = { vm.cancel(song) },
                        onDownload = { vm.download(song) },
                    )
                }
            }
        }
    }

    if (editingBand) band?.let { BandEditDialog(it, onDismiss = { editingBand = false }) { nb -> vm.saveBand(nb); editingBand = false } }
    if (deletingBand) ConfirmDialog("Eliminare la band?", "Verranno eliminati tutti i brani e le tracce audio.", onDismiss = { deletingBand = false }) { deletingBand = false; vm.deleteBand(onBack) }
    renaming?.let { s -> TextInputDialog("Rinomina brano", s.title, onDismiss = { renaming = null }) { vm.rename(s, it); renaming = null } }
    deleting?.let { s -> ConfirmDialog("Eliminare \"${s.title}\"?", "Le tracce audio e le sezioni del brano verranno eliminate.", onDismiss = { deleting = null }) { vm.delete(s); deleting = null } }
    if (focusDialog) {
        AlertDialog(
            onDismissRequest = { focusDialog = false },
            title = { Text("Studio concentrato") },
            text = { Text("Riproduce in ordine solo le sezioni difficili di tutta la scaletta, con pre-roll, post-roll e dissolvenze. Le sezioni difficili una dopo l'altra vengono suonate di seguito, come un unico pezzo. Quali sezioni?") },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    DialogButton("Tutte le difficili") { focusDialog = false; onPractice(PlayMode.FOCUS, 2, null) }
                    DialogButton("Escludi le sicure") { focusDialog = false; onPractice(PlayMode.FOCUS, 1, null) }
                    DialogButton("Solo da studiare") { focusDialog = false; onPractice(PlayMode.FOCUS, 0, null) }
                }
            },
        )
    }
}

/** One song of the setlist, drawn as an item of a segmented list (rounded group corners). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SongRow(
    index: Int,
    count: Int,
    song: SongEntity,
    difficult: Int,
    elevated: Boolean,
    reordering: Boolean,
    handle: @Composable () -> Unit,
    onClick: () -> Unit,
    onPlayFrom: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onReprocess: () -> Unit,
    onCancel: () -> Unit,
    onDownload: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val motion = MaterialTheme.motionScheme
    // Lifting a song for drag & drop raises it smoothly.
    val container by animateColorAsState(
        if (elevated) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer, motion.fastEffectsSpec(), label = "dragColor",
    )
    val elevation by animateDpAsState(if (elevated) 8.dp else 0.dp, motion.fastSpatialSpec(), label = "dragElevation")
    // Long press opens the song's actions (no "⋮" button): rename, delete, show from here...
    Box {
    SegmentedListItem(
        onClick = { if (!reordering) onClick() },
        onLongClick = if (reordering) null else ({ haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true }),
        shapes = ListItemDefaults.segmentedShapes(index - 1, count),
        colors = ListItemDefaults.segmentedColors(containerColor = container),
        elevation = ListItemDefaults.elevation(elevation = elevation),
        contentPadding = PaddingValues(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        leadingContent = {
            Text("$index", style = MaterialTheme.typography.titleMediumEmphasized, color = MaterialTheme.colorScheme.primary, modifier = Modifier.widthIn(min = 24.dp))
        },
        supportingContent = {
            Column(Modifier.animateContentSize(motion.defaultSpatialSpec())) {
                val info = when (song.status) {
                    SongStatus.READY -> listOfNotNull(
                        formatTime(song.durationMs),
                        song.bpm?.let { "%.0f BPM".format(it) },
                        song.keyName,
                        if (difficult > 0) "$difficult difficili" else null,
                        if (song.hasClick) "click" else null,
                        if (song.remoteStemsVersion > song.stemsVersion) "audio aggiornato nel cloud" else null,
                    ).joinToString(" · ")
                    SongStatus.REMOTE -> song.statusMessage ?: listOfNotNull(
                        "Nel cloud",
                        if (song.remoteStemsVersion > 0) "tocca per scaricare l'audio" else "audio non ancora caricato",
                        song.durationMs.takeIf { it > 0 }?.let(::formatTime),
                    ).joinToString(" · ")
                    SongStatus.DOWNLOADING -> song.statusMessage ?: "Scaricamento audio…"
                    SongStatus.ERROR -> "Errore: ${song.statusMessage ?: ""}"
                    SongStatus.QUEUED, SongStatus.NEW -> "In coda per l'elaborazione"
                    SongStatus.PROCESSING -> song.statusMessage ?: "Elaborazione…"
                }
                Text(
                    info, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                    color = if (song.status == SongStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AnimatedVisibility(
                    visible = song.status == SongStatus.PROCESSING || song.status == SongStatus.DOWNLOADING,
                    enter = fadeIn(motion.defaultEffectsSpec()) + expandVertically(motion.defaultSpatialSpec()),
                    exit = fadeOut(motion.fastEffectsSpec()) + shrinkVertically(motion.fastSpatialSpec()),
                ) {
                    // Processing progress glides between the worker's updates.
                    val progress by animateFloatAsState(song.progress, motion.slowEffectsSpec(), label = "processing")
                    LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                }
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (song.status == SongStatus.ERROR) Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                AnimatedVisibility(song.canDownload(), enter = fadeIn(motion.defaultEffectsSpec()), exit = fadeOut(motion.fastEffectsSpec())) {
                    ActionIcon(Icons.Default.CloudDownload, "Scarica l'audio", onClick = onDownload)
                }
                AnimatedVisibility(reordering, enter = fadeIn(motion.defaultEffectsSpec()) + expandHorizontally(motion.defaultSpatialSpec()), exit = fadeOut(motion.fastEffectsSpec()) + shrinkHorizontally(motion.fastSpatialSpec())) {
                    handle()
                }
            }
        },
    ) {
        Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    DropdownMenu(menu, { menu = false }, offset = DpOffset(56.dp, 0.dp), shape = MaterialTheme.shapes.large, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        if (song.status == SongStatus.READY) DropdownMenuItem(text = { Text("Show da qui") }, leadingIcon = { Icon(Icons.Default.PlayArrow, null) }, onClick = { menu = false; onPlayFrom() })
        if (song.status == SongStatus.READY && song.needsDownload()) {
            DropdownMenuItem(text = { Text("Scarica audio aggiornato") }, leadingIcon = { Icon(Icons.Default.CloudDownload, null) }, onClick = { menu = false; onDownload() })
        }
        DropdownMenuItem(text = { Text("Rinomina") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { menu = false; onRename() })
        if (song.status == SongStatus.READY || song.status == SongStatus.ERROR) {
            DropdownMenuItem(text = { Text("Rielabora separazione") }, leadingIcon = { Icon(Icons.Default.Refresh, null) }, onClick = { menu = false; onReprocess() })
        }
        if (song.status == SongStatus.QUEUED || song.status == SongStatus.PROCESSING) {
            DropdownMenuItem(text = { Text("Annulla elaborazione") }, leadingIcon = { Icon(Icons.Default.Close, null) }, onClick = { menu = false; onCancel() })
        }
        DropdownMenuItem(text = { Text("Elimina") }, leadingIcon = { Icon(Icons.Default.Delete, null) }, onClick = { menu = false; onDelete() })
    }
    }
}

/** The cloud has audio this device lacks or has in an older version. */
private fun SongEntity.needsDownload() =
    remoteStemsVersion > stemsVersion && (status == SongStatus.READY || status == SongStatus.REMOTE || status == SongStatus.ERROR)

/** Only in the cloud, with audio there to download. */
private fun SongEntity.canDownload() = status == SongStatus.REMOTE && remoteStemsVersion > 0
