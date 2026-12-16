package com.bortho.sona.ui.song

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonSize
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.Roles
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.beats
import com.bortho.sona.data.endOf
import com.bortho.sona.data.masteryLabels
import com.bortho.sona.data.nextBarStart
import com.bortho.sona.data.previousBarStart
import com.bortho.sona.player.PlayerController
import com.bortho.sona.player.PlayerState
import com.bortho.sona.ui.common.ActionIcon
import com.bortho.sona.ui.common.BackButton
import com.bortho.sona.ui.common.DialogButton
import com.bortho.sona.ui.common.KeepScreenOn
import com.bortho.sona.ui.common.PlayPauseIcon
import com.bortho.sona.ui.common.TextInputDialog
import com.bortho.sona.ui.common.connectedButtonShapes
import com.bortho.sona.ui.common.connectedToggleShapes
import com.bortho.sona.ui.common.formatTime
import com.bortho.sona.ui.common.sonaToggleColors
import com.bortho.sona.ui.theme.sectionColor
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.foundation.layout.widthIn
import com.bortho.sona.data.SongStatus

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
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
    val cloudSong by vm.cloudSong.collectAsState()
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
                title = { Text(song?.title ?: cloudSong?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                subtitle = {
                    if (song != null) Text(
                        listOfNotNull(song.keyName, song.bpm?.let { "%.0f BPM".format(it) }, formatTime(song.durationMs)).joinToString(" · "),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    ActionIcon(Icons.Default.Tune, "Mixer") { sheet = "mixer" }
                    ActionIcon(Icons.Default.Headphones, "Click e counter") { sheet = "inear" }
                    ActionIcon(Icons.Default.MoreVert, "Altro") { menu = true }
                    DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.large, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        DropdownMenuItem(text = { Text("Rinomina") }, onClick = { menu = false; sheet = "rename" })
                        DropdownMenuItem(text = { Text("Tempo e battute (metronomo)") }, onClick = { menu = false; sheet = "grid" })
                        DropdownMenuItem(text = { Text("Nota e pausa per lo show") }, onClick = { menu = false; sheet = "transition" })
                    }
                },
            )
        },
    ) { padding ->
        val motion = MaterialTheme.motionScheme
        val ready = song != null && band != null
        AnimatedContent(
            targetState = ready,
            transitionSpec = { fadeIn(motion.defaultEffectsSpec()).togetherWith(fadeOut(motion.fastEffectsSpec())) },
            label = "songLoaded",
        ) { loaded ->
        if (!loaded || song == null || band == null) {
            Column(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                val cloud = cloudSong
                when {
                    cloud != null -> CloudDownloadPanel(cloud, onRetry = vm::retryDownload)
                    state.error == null -> { LoadingIndicator(); Spacer(Modifier.height(8.dp)); Text("Caricamento…") }
                    else -> Text(state.error!!)
                }
            }
            return@AnimatedContent
        }
        val b = band!!
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val wide = maxWidth >= 840.dp
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(0.58f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        PlayerPanel(state, song, peaks, vm, large = true)
                    }
                    SectionsPanel(state, song, b, vm, Modifier.weight(0.42f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Column(Modifier.padding(horizontal = 12.dp)) { PlayerPanel(state, song, peaks, vm, large = false) }
                    SectionsPanel(state, song, b, vm, Modifier.weight(1f))
                }
            }
            // Busy card pops in and out; the last message stays visible while it fades away.
            var lastBusy by remember { mutableStateOf("") }
            busy?.let { lastBusy = it }
            AnimatedVisibility(
                visible = busy != null,
                modifier = Modifier.align(Alignment.Center),
                enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.85f),
                exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.9f),
            ) {
                Card(
                    Modifier.padding(32.dp),
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Column(Modifier.padding(24.dp).animateContentSize(motion.fastSpatialSpec()), horizontalAlignment = Alignment.CenterHorizontally) {
                        ContainedLoadingIndicator(); Spacer(Modifier.height(12.dp)); Text(lastBusy)
                    }
                }
            }
        }
        }
    }

    val sheetColor = MaterialTheme.colorScheme.surfaceContainerHigh
    when (sheet) {
        "mixer" -> ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = sheetColor) { song?.let { MixerSheet(it, vm) } }
        "grid" -> ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = sheetColor) { song?.let { GridSheet(it, vm) } }
        "inear" -> ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = sheetColor) { song?.let { InEarSheet(it, vm) } }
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
            confirmButton = { DialogButton("Applica") { vm.applyOffset(s.offsetMs) } },
            dismissButton = { DialogButton("Ignora") { vm.offsetSuggestion.value = null } },
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PlayerPanel(state: PlayerState, song: SongEntity, peaks: ByteArray, vm: SongViewModel, large: Boolean) {
    val player = vm.player
    val beats = remember(song.beatsJson) { song.beats() }
    var abStart by remember { mutableStateOf<Long?>(null) }
    val pos = state.positionMs
    val rate = state.speedTrainer?.let { it.currentPercent / 100f } ?: song.speed
    val smooth = rememberSmoothPosition(player.position, state.isPlaying, rate)
    val waveBg = MaterialTheme.colorScheme.surfaceContainer
    // Overview of the whole song
    Waveform(
        peaks, state.sections, beats, song.durationMs, { smooth.value }, 0, song.durationMs, state.loop,
        showBars = false, showLabels = false, onSeek = player::seekTo,
        modifier = Modifier.fillMaxWidth().height(44.dp).clip(MaterialTheme.shapes.medium).background(waveBg),
    )
    Spacer(Modifier.height(6.dp))
    // Zoomed view around the playhead, with bar lines
    Waveform(
        peaks, state.sections, beats, song.durationMs, { smooth.value }, 0, 0, state.loop,
        showBars = true, showLabels = true, onSeek = player::seekTo, followWindowMs = 12_000L,
        modifier = Modifier.fillMaxWidth().height(110.dp).clip(MaterialTheme.shapes.large).background(waveBg),
    )
    Row(Modifier.fillMaxWidth().padding(top = 4.dp, start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(formatTime(pos), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.weight(1f))
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = state.sections.getOrNull(state.sectionIndex)?.name ?: "",
            transitionSpec = {
                (slideInVertically(motion.fastSpatialSpec()) { it / 2 } + fadeIn(motion.fastEffectsSpec()))
                    .togetherWith(slideOutVertically(motion.fastSpatialSpec()) { -it / 2 } + fadeOut(motion.fastEffectsSpec()))
            },
            label = "sectionName",
        ) { name -> Text(name, style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary) }
        Spacer(Modifier.weight(1f))
        Text(formatTime(song.durationMs), style = MaterialTheme.typography.bodySmall)
    }
    // Transport
    Transport(
        playing = state.isPlaying,
        large = large,
        onPrevSection = { player.seekToSection(if (player.position.value - (state.sections.getOrNull(state.sectionIndex)?.startMs ?: 0) > 1500) state.sectionIndex else state.sectionIndex - 1) },
        onPrevBar = { player.seekTo(beats.previousBarStart(player.position.value)) },
        onTogglePlay = player::togglePlay,
        onNextBar = { beats.nextBarStart(player.position.value)?.let(player::seekTo) },
        onNextSection = { player.seekToSection(state.sectionIndex + 1) },
    )
    // Practice toggles, as two connected button groups
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            PracticeToggle("Conteggio", Icons.Default.Timer, state.countInEnabled, 0, 2) { player.setCountIn(!state.countInEnabled) }
            PracticeToggle("Metronomo", null, song.metronomeOn, 1, 2) { vm.updateSong { it.copy(metronomeOn = !it.metronomeOn) } }
        }
        val idx = state.sectionIndex
        val loopsSection = idx >= 0 && state.loop == (state.sections[idx].startMs to state.sections.endOf(idx, song.durationMs))
        val loopCount = if (state.loop != null) 3 else 2
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PracticeToggle("Loop sezione", Icons.Default.Repeat, loopsSection, 0, loopCount) {
                if (loopsSection) player.clearLoop()
                else if (idx >= 0) player.setLoop(state.sections[idx].startMs, state.sections.endOf(idx, song.durationMs))
            }
            PracticeToggle(if (abStart != null) "Imposta B" else "Loop A-B", null, abStart != null || (state.loop != null && !loopsSection), 1, loopCount) {
                when {
                    state.loop != null && !loopsSection -> { player.clearLoop(); abStart = null }
                    abStart == null -> abStart = player.position.value
                    else -> { val p = player.position.value; player.setLoop(minOf(abStart!!, p), maxOf(abStart!!, p)); abStart = null }
                }
            }
            val motion = MaterialTheme.motionScheme
            AnimatedVisibility(
                visible = state.loop != null,
                enter = fadeIn(motion.defaultEffectsSpec()) + expandHorizontally(motion.defaultSpatialSpec()),
                exit = fadeOut(motion.fastEffectsSpec()) + shrinkHorizontally(motion.fastSpatialSpec()),
            ) {
                PracticeToggle(state.speedTrainer?.let { "Trainer ${it.currentPercent}%" } ?: "Speed trainer", Icons.Default.Speed, state.speedTrainer != null, 2, 3) {
                    if (state.speedTrainer != null) player.stopSpeedTrainer() else player.startSpeedTrainer()
                }
            }
        }
    }
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = state.loop != null,
        enter = fadeIn(motion.defaultEffectsSpec()) + expandVertically(motion.defaultSpatialSpec()),
        exit = fadeOut(motion.fastEffectsSpec()) + shrinkVertically(motion.fastSpatialSpec()),
    ) {
        Text(
            "Ripetizioni: ${state.loopCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
    // Speed and pitch
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Velocità", Modifier.width(80.dp), style = MaterialTheme.typography.labelLargeEmphasized)
        Stepper("${(song.speed * 100).toInt()}%", onMinus = { vm.updateSong { it.copy(speed = (it.speed - 0.05f).coerceAtLeast(0.5f).round2()) } },
            onPlus = { vm.updateSong { it.copy(speed = (it.speed + 0.05f).coerceAtMost(1.5f).round2()) } }, onReset = { vm.updateSong { it.copy(speed = 1f) } })
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Intonaz.", Modifier.width(80.dp), style = MaterialTheme.typography.labelLargeEmphasized)
        Stepper("%+.1f st".format(song.pitchSemitones), onMinus = { vm.updateSong { it.copy(pitchSemitones = (it.pitchSemitones - 0.5f).coerceAtLeast(-12f)) } },
            onPlus = { vm.updateSong { it.copy(pitchSemitones = (it.pitchSemitones + 0.5f).coerceAtMost(12f)) } }, onReset = { vm.updateSong { it.copy(pitchSemitones = 0f) } })
    }
}

/**
 * Media-style expressive button group: the pressed button widens and squeezes its neighbours; play/pause is a
 * large filled toggle whose shape morphs from round (paused) to a rounded square (playing).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Transport(
    playing: Boolean,
    large: Boolean,
    onPrevSection: () -> Unit,
    onPrevBar: () -> Unit,
    onTogglePlay: () -> Unit,
    onNextBar: () -> Unit,
    onNextSection: () -> Unit,
) {
    val side: Dp = if (large) 60.dp else 48.dp
    val sideIcon: Dp = if (large) 30.dp else 26.dp
    val playH: Dp = if (large) 80.dp else 64.dp
    val playW: Dp = if (large) 128.dp else 96.dp
    val sources = remember { List(5) { MutableInteractionSource() } }
    val compression = ButtonDefaults.ContentPadding.calculateEndPadding(LocalLayoutDirection.current)
    val playShapes = IconButtonDefaults.toggleableShapes(
        shape = IconButtonDefaults.largeRoundShape,
        pressedShape = IconButtonDefaults.largePressedShape,
        checkedShape = IconButtonDefaults.largeSelectedRoundShape,
    )
    val playColors = IconButtonDefaults.filledIconToggleButtonColors(
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        checkedContainerColor = MaterialTheme.colorScheme.primary,
        checkedContentColor = MaterialTheme.colorScheme.onPrimary,
    )
    val sideShapes = IconButtonDefaults.shapes()
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        ButtonGroup(
            overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            fun sideItem(icon: ImageVector, description: String, i: Int, onClick: () -> Unit) = customItem(
                buttonGroupContent = {
                    FilledTonalIconButton(
                        onClick = onClick,
                        shapes = sideShapes,
                        interactionSource = sources[i],
                        modifier = Modifier.size(width = side, height = side).animateWidth(sources[i], compression),
                    ) { Icon(icon, description, Modifier.size(sideIcon)) }
                },
                menuContent = { menuState -> DropdownMenuItem(text = { Text(description) }, leadingIcon = { Icon(icon, null) }, onClick = { onClick(); menuState.dismiss() }) },
            )
            sideItem(Icons.Default.SkipPrevious, "Sezione precedente", 0, onPrevSection)
            sideItem(Icons.Default.FastRewind, "Battuta precedente", 1, onPrevBar)
            customItem(
                buttonGroupContent = {
                    FilledIconToggleButton(
                        checked = playing,
                        onCheckedChange = { onTogglePlay() },
                        shapes = playShapes,
                        colors = playColors,
                        interactionSource = sources[2],
                        modifier = Modifier.size(width = playW, height = playH).animateWidth(sources[2], compression),
                    ) {
                        PlayPauseIcon(playing, Modifier.size(if (large) 44.dp else 36.dp))
                    }
                },
                menuContent = { menuState -> DropdownMenuItem(text = { Text("Play/pausa") }, onClick = { onTogglePlay(); menuState.dismiss() }) },
            )
            sideItem(Icons.Default.FastForward, "Battuta successiva", 3, onNextBar)
            sideItem(Icons.Default.SkipNext, "Sezione successiva", 4, onNextSection)
        }
    }
}

/** One toggle of a connected practice-options group. */
@Composable
private fun PracticeToggle(label: String, icon: ImageVector?, checked: Boolean, index: Int, count: Int, onToggle: () -> Unit) {
    ToggleButton(
        checked = checked,
        onCheckedChange = { onToggle() },
        shapes = connectedToggleShapes(index, count),
        colors = sonaToggleColors(),
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(ToggleButtonDefaults.IconSize))
            Spacer(Modifier.size(ToggleButtonDefaults.IconSpacing))
        }
        Text(label, maxLines = 1)
    }
}

private fun Float.round2() = Math.round(this * 100) / 100f

/** −/value/+ as a connected button group; tapping the value resets it. */
@Composable
private fun Stepper(value: String, onMinus: () -> Unit, onPlus: () -> Unit, onReset: () -> Unit) {
    val side = ButtonDefaults.filledTonalButtonColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface,
    )
    val middle = ButtonDefaults.filledTonalButtonColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.primary,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(onClick = onMinus, shapes = connectedButtonShapes(0, 3), colors = side, contentPadding = PaddingValues(horizontal = 18.dp)) {
            Text("−", style = MaterialTheme.typography.titleLarge)
        }
        FilledTonalButton(onClick = onReset, shapes = connectedButtonShapes(1, 3), colors = middle, modifier = Modifier.width(96.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
            // The value rolls like a counter when it changes.
            val motion = MaterialTheme.motionScheme
            AnimatedContent(
                targetState = value,
                transitionSpec = { fadeIn(motion.fastEffectsSpec()).togetherWith(fadeOut(motion.fastEffectsSpec())) },
                label = "stepperValue",
            ) { v -> Text(v, style = MaterialTheme.typography.titleMediumEmphasized, textAlign = TextAlign.Center, maxLines = 1) }
        }
        FilledTonalButton(onClick = onPlus, shapes = connectedButtonShapes(2, 3), colors = side, contentPadding = PaddingValues(horizontal = 18.dp)) {
            Text("+", style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
private fun SectionsPanel(state: PlayerState, song: SongEntity, band: BandEntity, vm: SongViewModel, modifier: Modifier) {
    val listState = rememberLazyListState()
    LaunchedEffect(state.sectionIndex) { if (state.sectionIndex >= 0 && state.isPlaying) listState.animateScrollToItem(state.sectionIndex) }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Sezioni", style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::splitAtPlayhead, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Default.ContentCut, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Dividi qui")
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            itemsIndexed(state.sections, key = { _, s -> s.id }) { i, s ->
                val motion = MaterialTheme.motionScheme
                SectionRow(
                    modifier = Modifier.animateItem(fadeInSpec = motion.defaultEffectsSpec(), placementSpec = motion.defaultSpatialSpec(), fadeOutSpec = motion.fastEffectsSpec()),
                    section = s, index = i, count = state.sections.size, endMs = state.sections.endOf(i, song.durationMs), band = band,
                    current = i == state.sectionIndex, looping = state.loop == (s.startMs to state.sections.endOf(i, song.durationMs)), vm = vm,
                )
            }
        }
    }
}

/** A section as a segmented list item; the current one is "selected" and morphs to a fully rounded shape. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SectionRow(modifier: Modifier, section: SectionEntity, index: Int, count: Int, endMs: Long, band: BandEntity, current: Boolean, looping: Boolean, vm: SongViewModel) {
    val player: PlayerController = vm.player
    var menu by remember { mutableStateOf(false) }
    var roleMenu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val color = sectionColor(section.name)
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    // The current-section highlight fades in and out as playback moves through the song.
    val container by animateColorAsState(if (current) cs.surfaceContainerHighest else cs.surfaceContainer, motion.defaultEffectsSpec(), label = "sectionHighlight")
    SegmentedListItem(
        selected = current,
        onClick = { player.seekTo(section.startMs) },
        modifier = modifier,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = ListItemDefaults.segmentedColors(
            containerColor = container,
            selectedContainerColor = container,
            selectedContentColor = cs.onSurface,
            selectedLeadingContentColor = cs.onSurface,
            selectedTrailingContentColor = cs.onSurfaceVariant,
            selectedSupportingContentColor = cs.onSurfaceVariant,
        ),
        contentPadding = PaddingValues(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Top,
        leadingContent = { Box(Modifier.padding(top = 16.dp).size(12.dp).clip(CircleShape).background(color)) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconToggleButton(
                    checked = section.difficult,
                    onCheckedChange = { vm.updateSection(section.copy(difficult = it)) },
                    shapes = IconButtonDefaults.toggleableShapes(),
                    colors = IconButtonDefaults.iconToggleButtonColors(contentColor = cs.onSurfaceVariant, checkedContentColor = cs.tertiary),
                ) { Icon(if (section.difficult) Icons.Default.Star else Icons.Default.StarBorder, "Difficile") }
                IconToggleButton(
                    checked = looping,
                    onCheckedChange = { if (looping) player.clearLoop() else player.setLoop(section.startMs, endMs) },
                    shapes = IconButtonDefaults.toggleableShapes(),
                    colors = IconButtonDefaults.iconToggleButtonColors(contentColor = cs.onSurfaceVariant, checkedContentColor = cs.primary),
                ) { Icon(Icons.Default.Repeat, "Loop") }
                Box {
                    ActionIcon(Icons.Default.MoreVert, "Azioni") { menu = true }
                    DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.large, containerColor = cs.surfaceContainerHigh) {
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
        },
        supportingContent = {
            // Grows smoothly when the mastery row appears or disappears.
            Column(Modifier.animateContentSize(motion.defaultSpatialSpec())) {
                Text("${formatTime(section.startMs)} – ${formatTime(endMs)}", style = MaterialTheme.typography.bodySmall)
                FlowRow(
                    Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Box {
                        FilterChip(section.role != com.bortho.sona.data.SectionRole.MUTED, { roleMenu = true }, label = { Text(Roles.label(section.role, band)) })
                        DropdownMenu(roleMenu, { roleMenu = false }, shape = MaterialTheme.shapes.large, containerColor = cs.surfaceContainerHigh) {
                            Roles.available(band).forEach { r ->
                                DropdownMenuItem(text = { Text(Roles.label(r, band)) }, onClick = { roleMenu = false; vm.updateSection(section.copy(role = r)) })
                            }
                        }
                    }
                    // Mastery: single-select connected button group
                    AnimatedVisibility(section.difficult, enter = fadeIn(motion.defaultEffectsSpec()), exit = fadeOut(motion.fastEffectsSpec())) {
                    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                        masteryLabels.forEachIndexed { m, label ->
                            ToggleButton(
                                checked = section.mastery == m,
                                onCheckedChange = { vm.updateSection(section.copy(mastery = m)) },
                                buttonSize = ToggleButtonSize.ExtraSmall,
                                shapes = connectedToggleShapes(m, masteryLabels.size),
                                colors = sonaToggleColors(),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                            ) { Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                        }
                    }
                    }
                }
            }
        },
    ) {
        Text(section.name, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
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
                        trailingIcon = { DialogButton("OK") { vm.updateSection(section.copy(name = custom.trim())); renaming = false } })
                }
            },
            confirmButton = {},
            dismissButton = { DialogButton("Annulla") { renaming = false } },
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
        confirmButton = { DialogButton("Salva") { onSave(note.trim(), pause.toIntOrNull()) } },
        dismissButton = { DialogButton("Annulla", onClick = onDismiss) },
    )
}

/** Shown while the audio of a song that is only in the cloud is downloaded (or can't be). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CloudDownloadPanel(song: SongEntity, onRetry: () -> Unit) {
    val motion = MaterialTheme.motionScheme
    Card(
        Modifier.padding(32.dp).widthIn(max = 520.dp).fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(24.dp).fillMaxWidth().animateContentSize(motion.defaultSpatialSpec()), horizontalAlignment = Alignment.CenterHorizontally) {
            val downloading = song.status == SongStatus.DOWNLOADING
            if (downloading) ContainedLoadingIndicator() else Icon(Icons.Default.CloudDownload, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text(if (downloading) "Scaricamento dell'audio dal cloud" else "Audio nel cloud", style = MaterialTheme.typography.titleLargeEmphasized)
            Spacer(Modifier.height(8.dp))
            Text(
                song.statusMessage ?: if (song.remoteStemsVersion > 0) "L'audio di questo brano non è ancora su questo dispositivo." else "L'audio di questo brano non è ancora stato caricato nel cloud dal dispositivo che lo ha elaborato.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            AnimatedVisibility(downloading, enter = fadeIn(motion.defaultEffectsSpec()) + expandVertically(motion.defaultSpatialSpec()), exit = fadeOut(motion.fastEffectsSpec()) + shrinkVertically(motion.fastSpatialSpec())) {
                val progress by animateFloatAsState(song.progress, motion.slowEffectsSpec(), label = "download")
                LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
            }
            AnimatedVisibility(!downloading && song.remoteStemsVersion > 0, enter = fadeIn(motion.defaultEffectsSpec()), exit = fadeOut(motion.fastEffectsSpec())) {
                FilledTonalButton(onClick = onRetry, shapes = ButtonDefaults.shapes(), modifier = Modifier.padding(top = 16.dp)) {
                    Icon(Icons.Default.CloudDownload, null); Spacer(Modifier.width(8.dp)); Text("Scarica l'audio")
                }
            }
        }
    }
}
