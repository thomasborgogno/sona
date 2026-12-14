package com.bortho.sona.ui.song

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FastForward
import com.bortho.sona.data.nextBarStart
import com.bortho.sona.data.previousBarStart
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.Roles
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.beats
import com.bortho.sona.data.endOf
import com.bortho.sona.data.masteryLabels
import com.bortho.sona.player.PlayerController
import com.bortho.sona.player.PlayerState
import com.bortho.sona.ui.common.KeepScreenOn
import com.bortho.sona.ui.common.TextInputDialog
import com.bortho.sona.ui.common.formatTime
import com.bortho.sona.ui.theme.sectionColor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongScreen(songId: Long, onBack: () -> Unit, vm: SongViewModel = hiltViewModel()) {
    vm.init(songId)
    KeepScreenOn()
    val state by vm.player.state.collectAsState()
    val band by vm.band.collectAsState()
    val peaks by vm.peaks.collectAsState()
    val busy by vm.busy.collectAsState()
    val suggestion by vm.offsetSuggestion.collectAsState()
    val message by vm.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.message.value = null } }
    LaunchedEffect(state.error) { state.error?.let { snackbar.showSnackbar(it) } }

    var sheet by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val song = state.song

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(song?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (song != null) Text(
                            listOfNotNull(song.keyName, song.bpm?.let { "%.0f BPM".format(it) }, formatTime(song.durationMs)).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Indietro") } },
                actions = {
                    IconButton(onClick = { sheet = "mixer" }) { Icon(Icons.Default.Tune, "Mixer") }
                    IconButton(onClick = { sheet = "inear" }) { Icon(Icons.Default.Headphones, "Click e counter") }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Altro") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Rinomina") }, onClick = { menu = false; sheet = "rename" })
                        DropdownMenuItem(text = { Text("Nota e pausa per lo show") }, onClick = { menu = false; sheet = "transition" })
                    }
                },
            )
        },
    ) { padding ->
        if (song == null || band == null) {
            Column(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                if (state.error == null) { Text("Caricamento…"); Spacer(Modifier.height(8.dp)); LinearProgressIndicator() } else Text(state.error!!)
            }
            return@Scaffold
        }
        val b = band!!
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val wide = maxWidth >= 840.dp
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(0.58f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        PlayerPanel(state, song, peaks, vm)
                    }
                    SectionsPanel(state, song, b, vm, Modifier.weight(0.42f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Column(Modifier.padding(horizontal = 12.dp)) { PlayerPanel(state, song, peaks, vm) }
                    SectionsPanel(state, song, b, vm, Modifier.weight(1f))
                }
            }
            busy?.let {
                Card(Modifier.align(Alignment.Center).padding(32.dp)) {
                    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(it); Spacer(Modifier.height(12.dp)); LinearProgressIndicator()
                    }
                }
            }
        }
    }

    when (sheet) {
        "mixer" -> ModalBottomSheet(onDismissRequest = { sheet = null }) { song?.let { MixerSheet(it, vm) } }
        "inear" -> ModalBottomSheet(onDismissRequest = { sheet = null }) { song?.let { InEarSheet(it, vm) } }
        "rename" -> song?.let { s -> TextInputDialog("Rinomina brano", s.title, onDismiss = { sheet = null }) { t -> vm.updateSong { it.copy(title = t.trim()) }; sheet = null } }
        "transition" -> song?.let { TransitionDialog(it, band, onDismiss = { sheet = null }) { note, pause -> vm.updateSong { s -> s.copy(transitionNote = note, customPauseSec = pause) }; sheet = null } }
    }
    suggestion?.let { s ->
        AlertDialog(
            onDismissRequest = { vm.offsetSuggestion.value = null },
            title = { Text("Allineamento click") },
            text = {
                Text(
                    "Offset suggerito: ${s.offsetMs} ms (affidabilità ${(s.confidence * 100).toInt()}%).\n" +
                        (if (s.confidence < 0.4f) "Affidabilità bassa: verifica a orecchio e correggi con i pulsanti di regolazione fine." else "Potrai rifinirlo con i pulsanti di regolazione fine."),
                )
            },
            confirmButton = { TextButton(onClick = { vm.applyOffset(s.offsetMs) }) { Text("Applica") } },
            dismissButton = { TextButton(onClick = { vm.offsetSuggestion.value = null }) { Text("Ignora") } },
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PlayerPanel(state: PlayerState, song: SongEntity, peaks: ByteArray, vm: SongViewModel) {
    val player = vm.player
    val beats = remember(song.beatsJson) { song.beats() }
    var abStart by remember { mutableStateOf<Long?>(null) }
    val pos = state.positionMs
    val rate = state.speedTrainer?.let { it.currentPercent / 100f } ?: song.speed
    val smooth = rememberSmoothPosition(player.position, state.isPlaying, rate)
    // Overview of the whole song
    Waveform(
        peaks, state.sections, beats, song.durationMs, { smooth.value }, 0, song.durationMs, state.loop,
        showBars = false, showLabels = false, onSeek = player::seekTo,
        modifier = Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainer),
    )
    Spacer(Modifier.height(6.dp))
    // Zoomed view around the playhead, with bar lines
    Waveform(
        peaks, state.sections, beats, song.durationMs, { smooth.value }, 0, 0, state.loop,
        showBars = true, showLabels = true, onSeek = player::seekTo, followWindowMs = 12_000L,
        modifier = Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainer),
    )
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(formatTime(pos), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.weight(1f))
        Text(state.sections.getOrNull(state.sectionIndex)?.name ?: "", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.weight(1f))
        Text(formatTime(song.durationMs), style = MaterialTheme.typography.bodySmall)
    }
    // Transport
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { player.seekToSection(if (player.position.value - (state.sections.getOrNull(state.sectionIndex)?.startMs ?: 0) > 1500) state.sectionIndex else state.sectionIndex - 1) }) {
            Icon(Icons.Default.SkipPrevious, "Sezione precedente")
        }
        IconButton(onClick = { player.seekTo(beats.previousBarStart(player.position.value)) }) { Icon(Icons.Default.FastRewind, "Battuta precedente") }
        FilledIconButton(onClick = player::togglePlay, modifier = Modifier.size(64.dp)) {
            Icon(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/pausa", modifier = Modifier.size(36.dp))
        }
        IconButton(onClick = { beats.nextBarStart(player.position.value)?.let(player::seekTo) }) { Icon(Icons.Default.FastForward, "Battuta successiva") }
        IconButton(onClick = { player.seekToSection(state.sectionIndex + 1) }) { Icon(Icons.Default.SkipNext, "Sezione successiva") }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        FilterChip(state.countInEnabled, { player.setCountIn(!state.countInEnabled) }, label = { Text("Conteggio") }, leadingIcon = { Icon(Icons.Default.Timer, null, Modifier.size(18.dp)) })
        FilterChip(song.metronomeOn, { vm.updateSong { it.copy(metronomeOn = !it.metronomeOn) } }, label = { Text("Metronomo") })
        val idx = state.sectionIndex
        val loopsSection = idx >= 0 && state.loop == (state.sections[idx].startMs to state.sections.endOf(idx, song.durationMs))
        FilterChip(loopsSection, {
            if (loopsSection) player.clearLoop()
            else if (idx >= 0) player.setLoop(state.sections[idx].startMs, state.sections.endOf(idx, song.durationMs))
        }, label = { Text("Loop sezione") }, leadingIcon = { Icon(Icons.Default.Repeat, null, Modifier.size(18.dp)) })
        FilterChip(abStart != null || (state.loop != null && !loopsSection), {
            when {
                state.loop != null && !loopsSection -> { player.clearLoop(); abStart = null }
                abStart == null -> abStart = player.position.value
                else -> { val p = player.position.value; player.setLoop(minOf(abStart!!, p), maxOf(abStart!!, p)); abStart = null }
            }
        }, label = { Text(if (abStart != null) "Imposta B" else "Loop A-B") })
        if (state.loop != null) {
            FilterChip(state.speedTrainer != null, { if (state.speedTrainer != null) player.stopSpeedTrainer() else player.startSpeedTrainer() },
                label = { Text(state.speedTrainer?.let { "Trainer ${it.currentPercent}%" } ?: "Speed trainer") },
                leadingIcon = { Icon(Icons.Default.Speed, null, Modifier.size(18.dp)) })
        }
    }
    if (state.loop != null) Text("Ripetizioni: ${state.loopCount}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
    // Speed and pitch
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Velocità", Modifier.width(72.dp), style = MaterialTheme.typography.labelLarge)
        Stepper("${(song.speed * 100).toInt()}%", onMinus = { vm.updateSong { it.copy(speed = (it.speed - 0.05f).coerceAtLeast(0.5f).round2()) } },
            onPlus = { vm.updateSong { it.copy(speed = (it.speed + 0.05f).coerceAtMost(1.5f).round2()) } }, onReset = { vm.updateSong { it.copy(speed = 1f) } })
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Intonaz.", Modifier.width(72.dp), style = MaterialTheme.typography.labelLarge)
        Stepper("%+.1f st".format(song.pitchSemitones), onMinus = { vm.updateSong { it.copy(pitchSemitones = (it.pitchSemitones - 0.5f).coerceAtLeast(-12f)) } },
            onPlus = { vm.updateSong { it.copy(pitchSemitones = (it.pitchSemitones + 0.5f).coerceAtMost(12f)) } }, onReset = { vm.updateSong { it.copy(pitchSemitones = 0f) } })
    }
}

private fun Float.round2() = Math.round(this * 100) / 100f

@Composable
private fun Stepper(value: String, onMinus: () -> Unit, onPlus: () -> Unit, onReset: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onMinus) { Text("−", style = MaterialTheme.typography.titleLarge) }
        Text(value, Modifier.width(72.dp).clickable(onClick = onReset), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        TextButton(onClick = onPlus) { Text("+", style = MaterialTheme.typography.titleLarge) }
    }
}

@Composable
private fun SectionsPanel(state: PlayerState, song: SongEntity, band: BandEntity, vm: SongViewModel, modifier: Modifier) {
    val listState = rememberLazyListState()
    LaunchedEffect(state.sectionIndex) { if (state.sectionIndex >= 0 && state.isPlaying) listState.animateScrollToItem(state.sectionIndex) }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Sezioni", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::splitAtPlayhead) { Icon(Icons.Default.ContentCut, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Dividi qui") }
        }
        HorizontalDivider()
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            itemsIndexed(state.sections, key = { _, s -> s.id }) { i, s ->
                SectionRow(
                    section = s, index = i, endMs = state.sections.endOf(i, song.durationMs), band = band, current = i == state.sectionIndex,
                    looping = state.loop == (s.startMs to state.sections.endOf(i, song.durationMs)), vm = vm,
                )
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SectionRow(section: SectionEntity, index: Int, endMs: Long, band: BandEntity, current: Boolean, looping: Boolean, vm: SongViewModel) {
    val player: PlayerController = vm.player
    var menu by remember { mutableStateOf(false) }
    var roleMenu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val color = sectionColor(section.name)
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp).clickable { player.seekTo(section.startMs) },
        colors = CardDefaults.cardColors(containerColor = if (current) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.size(10.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(section.name, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    Text("${formatTime(section.startMs)} – ${formatTime(endMs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { vm.updateSection(section.copy(difficult = !section.difficult)) }) {
                    Icon(if (section.difficult) Icons.Default.Star else Icons.Default.StarBorder, "Difficile",
                        tint = if (section.difficult) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { if (looping) player.clearLoop() else player.setLoop(section.startMs, endMs) }) {
                    Icon(Icons.Default.Repeat, "Loop", tint = if (looping) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                androidx.compose.foundation.layout.Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Azioni") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Rinomina") }, onClick = { menu = false; renaming = true })
                        if (index > 0) {
                            DropdownMenuItem(text = { Text("Sposta inizio al cursore") }, onClick = { menu = false; vm.moveStartToPlayhead(section) })
                            DropdownMenuItem(text = { Text("Inizio −1 battuta") }, onClick = { menu = false; vm.moveStart(section, shiftByBars(section.startMs, -1, player.state.value.song)) })
                            DropdownMenuItem(text = { Text("Inizio +1 battuta") }, onClick = { menu = false; vm.moveStart(section, shiftByBars(section.startMs, 1, player.state.value.song)) })
                        }
                        DropdownMenuItem(text = { Text("Unisci alla precedente") }, enabled = index > 0, onClick = { menu = false; vm.deleteSection(section) })
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                androidx.compose.foundation.layout.Box {
                    FilterChip(section.role != com.bortho.sona.data.SectionRole.MUTED, { roleMenu = true }, label = { Text(Roles.label(section.role, band)) })
                    DropdownMenu(roleMenu, { roleMenu = false }) {
                        Roles.available(band).forEach { r ->
                            DropdownMenuItem(text = { Text(Roles.label(r, band)) }, onClick = { roleMenu = false; vm.updateSection(section.copy(role = r)) })
                        }
                    }
                }
                if (section.difficult) masteryLabels.forEachIndexed { m, label ->
                    FilterChip(section.mastery == m, { vm.updateSection(section.copy(mastery = m)) }, label = { Text(label) })
                }
            }
        }
    }
    if (renaming) {
        val presets = listOf("Intro", "Strofa", "Pre-ritornello", "Ritornello", "Bridge", "Assolo", "Special", "Finale")
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Nome sezione") },
            text = {
                var custom by remember { mutableStateOf(section.name) }
                Column {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        presets.forEach { p -> FilterChip(custom == p, { custom = p; vm.updateSection(section.copy(name = p)); renaming = false }, label = { Text(p) }) }
                    }
                    androidx.compose.material3.OutlinedTextField(custom, { custom = it }, label = { Text("Altro nome") }, singleLine = true,
                        trailingIcon = { TextButton(onClick = { vm.updateSection(section.copy(name = custom.trim())); renaming = false }) { Text("OK") } })
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Annulla") } },
        )
    }
}

private fun shiftByBars(ms: Long, bars: Int, song: SongEntity?): Long {
    val downbeats = song?.beats()?.filter { it.beatInBar == 1 }?.map { it.timeMs } ?: return ms + bars * 2000L
    if (downbeats.isEmpty()) return ms + bars * 2000L
    val i = downbeats.indexOfFirst { it >= ms - 50 }.let { if (it < 0) downbeats.size - 1 else it }
    return downbeats[(i + bars).coerceIn(0, downbeats.size - 1)]
}

@Composable
private fun TransitionDialog(song: SongEntity, band: BandEntity?, onDismiss: () -> Unit, onSave: (String, Int?) -> Unit) {
    var note by remember { mutableStateOf(song.transitionNote) }
    var pause by remember { mutableStateOf(song.customPauseSec?.toString() ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Dopo questo brano") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.OutlinedTextField(note, { note = it }, label = { Text("Nota di transizione") }, placeholder = { Text("es. cambio chitarra, accordatura in Drop D…") }, minLines = 2)
                androidx.compose.material3.OutlinedTextField(pause, { pause = it.filter(Char::isDigit) }, label = { Text("Pausa personalizzata (s)") },
                    placeholder = { Text("predefinita: ${band?.defaultPauseSec ?: 0} s") }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
            }
        },
        confirmButton = { TextButton(onClick = { onSave(note.trim(), pause.toIntOrNull()) }) { Text("Salva") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
    )
}
