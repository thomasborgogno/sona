package com.bortho.sona.ui.practice

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.bortho.sona.player.PlayMode
import com.bortho.sona.player.PlayerController
import com.bortho.sona.player.PlayerState
import com.bortho.sona.ui.common.BackButton
import com.bortho.sona.ui.common.KeepScreenOn
import com.bortho.sona.ui.common.PlayPauseIcon
import com.bortho.sona.ui.common.connectedButtonShapes
import com.bortho.sona.ui.song.rememberSmoothPosition
import com.bortho.sona.ui.theme.sectionColor
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class PracticeViewModel @Inject constructor(val player: PlayerController) : ViewModel() {
    private var started = false
    fun start(bandId: Long, mode: PlayMode, maxMastery: Int, fromSongId: Long?) {
        if (started) return
        started = true
        when (mode) {
            PlayMode.SHOW -> player.startShow(bandId, fromSongId)
            PlayMode.FOCUS -> player.startFocus(bandId, maxMastery)
            PlayMode.REVIEW -> player.startReview(bandId)
            else -> {}
        }
    }
    override fun onCleared() = player.stop()
}

private enum class Phase { ERROR, FINISHED, PAUSE, LOADING, PLAYING }

/** Stage-style screen for show, focus and review sessions: big text, few controls, screen always on. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PracticeScreen(bandId: Long, mode: PlayMode, maxMastery: Int, fromSongId: Long?, onBack: () -> Unit, vm: PracticeViewModel = hiltViewModel()) {
    LaunchedEffect(Unit) { vm.start(bandId, mode, maxMastery, fromSongId) }
    KeepScreenOn()
    val s by vm.player.state.collectAsState()
    val p = vm.player
    val title = when (mode) { PlayMode.SHOW -> "Show completo"; PlayMode.FOCUS -> "Studio concentrato"; else -> "Ripasso intelligente" }
    val motion = MaterialTheme.motionScheme
    // Smooth playback position for the step bars, read only in their draw code (no per-frame recomposition).
    val smooth = rememberSmoothPosition(p.position, s.isPlaying, s.song?.speed ?: 1f)
    val stepIndex = s.stepIndex
    val step = s.steps.getOrNull(stepIndex)
    // The bars follow the engine position only once the step's song is loaded.
    val live = step != null && !s.loading && s.song?.id == step.songId
    // E.g. songs skipped because their audio is only in the cloud.
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(s.notice) { s.notice?.let { snackbar.showSnackbar(it, withDismissAction = true) } }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { padding ->
        val cs = MaterialTheme.colorScheme
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 24.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // All the steps of the session; tap one to jump there.
            AnimatedVisibility(
                visible = s.steps.isNotEmpty(),
                enter = fadeIn(motion.defaultEffectsSpec()) + expandVertically(motion.defaultSpatialSpec()),
                exit = fadeOut(motion.fastEffectsSpec()) + shrinkVertically(motion.fastSpatialSpec()),
            ) {
                SegmentedStepBar(
                    steps = s.steps,
                    current = if (s.finished) s.steps.size else stepIndex,
                    position = { smooth.value },
                    live = live,
                    onSelect = p::goToStep,
                    modifier = Modifier.widthIn(max = 1000.dp).fillMaxWidth(),
                )
            }
            Spacer(Modifier.weight(0.5f))
            val phase = when {
                s.error != null -> Phase.ERROR
                s.finished -> Phase.FINISHED
                s.pauseRemainingSec != null -> Phase.PAUSE
                // Between steps the song reloads briefly: keep showing the content instead of flashing the loader.
                s.loading && s.song == null -> Phase.LOADING
                else -> Phase.PLAYING
            }
            AnimatedContent(
                targetState = phase,
                transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.92f))
                        .togetherWith(fadeOut(motion.fastEffectsSpec()))
                },
                contentAlignment = Alignment.Center,
                label = "phase",
            ) { ph ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    when (ph) {
                        Phase.ERROR -> Text(s.error ?: "", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        Phase.FINISHED -> Text(if (mode == PlayMode.SHOW) "Fine dello show 🤘" else "Sessione completata", style = MaterialTheme.typography.headlineMediumEmphasized)
                        Phase.PAUSE -> PauseCountdown(s.pauseRemainingSec ?: 0, s.nextTitle, s.pauseNote, onSkip = { p.skipPause() })
                        Phase.LOADING -> { LoadingIndicator(Modifier.size(72.dp)); Spacer(Modifier.height(8.dp)); Text("Caricamento…", style = MaterialTheme.typography.titleLarge) }
                        Phase.PLAYING -> NowPlaying(s, mode)
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            // Playback bar of the current step, above the transport.
            AnimatedVisibility(
                visible = step != null && !s.finished && s.error == null,
                enter = fadeIn(motion.defaultEffectsSpec()) + expandVertically(motion.defaultSpatialSpec()),
                exit = fadeOut(motion.fastEffectsSpec()) + shrinkVertically(motion.fastSpatialSpec()),
            ) {
                if (step != null) StepProgressBar(
                    step = step,
                    position = { smooth.value },
                    positionMs = s.positionMs,
                    live = live,
                    speed = s.song?.speed ?: 1f,
                    onSeek = { ms -> if (live) p.seekTo(ms) },
                    modifier = Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(bottom = 8.dp),
                )
            }
            val controls = when {
                s.awaitingRating -> 1
                !s.finished && s.error == null -> 0
                else -> 2
            }
            AnimatedContent(
                targetState = controls,
                transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) + slideInVertically(motion.defaultSpatialSpec()) { it / 3 })
                        .togetherWith(fadeOut(motion.fastEffectsSpec()) + slideOutVertically(motion.fastSpatialSpec()) { it / 3 })
                },
                contentAlignment = Alignment.Center,
                label = "controls",
            ) { c ->
                when (c) {
                    1 -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Com'è andata?", style = MaterialTheme.typography.titleLargeEmphasized)
                        Spacer(Modifier.height(12.dp))
                        // Rating as a connected button group of medium-size buttons.
                        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                            RatingButton("Da rifare", 0, ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError)) { p.rate(0) }
                            RatingButton("Incerta", 1, ButtonDefaults.buttonColors(containerColor = cs.secondary, contentColor = cs.onSecondary)) { p.rate(1) }
                            RatingButton("Sicura", 2, ButtonDefaults.buttonColors()) { p.rate(2) }
                        }
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = { p.replaySegment() }, shapes = ButtonDefaults.shapes()) { Icon(Icons.Default.Replay, null); Spacer(Modifier.width(8.dp)); Text("Riascolta") }
                    }
                    0 -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        FilledTonalIconButton(onClick = { p.previousInMode() }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(72.dp)) {
                            Icon(Icons.Default.SkipPrevious, "Precedente", Modifier.size(36.dp))
                        }
                        // Large play/pause: round when paused, morphs to a rounded square while playing.
                        FilledIconToggleButton(
                            checked = s.isPlaying,
                            onCheckedChange = { p.togglePlay() },
                            shapes = IconButtonDefaults.toggleableShapes(
                                shape = IconButtonDefaults.largeRoundShape,
                                pressedShape = IconButtonDefaults.largePressedShape,
                                checkedShape = IconButtonDefaults.largeSelectedRoundShape,
                            ),
                            colors = IconButtonDefaults.filledIconToggleButtonColors(
                                containerColor = cs.primary, contentColor = cs.onPrimary,
                                checkedContainerColor = cs.primary, checkedContentColor = cs.onPrimary,
                            ),
                            modifier = Modifier.size(width = 128.dp, height = 96.dp),
                        ) {
                            PlayPauseIcon(s.isPlaying, Modifier.size(52.dp))
                        }
                        FilledTonalIconButton(onClick = { p.nextInMode() }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(72.dp)) {
                            Icon(Icons.Default.SkipNext, "Successivo", Modifier.size(36.dp))
                        }
                    }
                    else -> Spacer(Modifier.height(1.dp))
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Title of the current step (slides with the direction of the step change) and the live section info. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NowPlaying(s: PlayerState, mode: PlayMode) {
    val motion = MaterialTheme.motionScheme
    val cs = MaterialTheme.colorScheme
    // Per-step header: song title, plus the studied section in focus/review.
    data class Header(val index: Int, val title: String, val section: String?)
    val header = Header(s.stepIndex, s.song?.title ?: "", if (mode == PlayMode.SHOW) null else s.segment?.sectionName)
    AnimatedContent(
        targetState = header,
        transitionSpec = {
            // Material shared axis X: forward slides in from the end, backward from the start.
            val dir = if (targetState.index >= initialState.index) 1 else -1
            (slideInHorizontally(motion.defaultSpatialSpec()) { it / 6 * dir } + fadeIn(motion.defaultEffectsSpec()))
                .togetherWith(slideOutHorizontally(motion.fastSpatialSpec()) { -it / 6 * dir } + fadeOut(motion.fastEffectsSpec()))
        },
        contentAlignment = Alignment.Center,
        label = "stepHeader",
    ) { h ->
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(h.title, style = MaterialTheme.typography.headlineLargeEmphasized, textAlign = TextAlign.Center)
            if (h.section != null) {
                Spacer(Modifier.height(8.dp))
                Text(h.section, style = MaterialTheme.typography.headlineMediumEmphasized, color = sectionColor(h.section), textAlign = TextAlign.Center)
            }
        }
    }
    if (mode == PlayMode.SHOW) {
        // Live section of the song, changing as it plays.
        val section = s.sections.getOrNull(s.sectionIndex)?.name
        AnimatedContent(
            targetState = section,
            transitionSpec = {
                (slideInVertically(motion.defaultSpatialSpec()) { it / 2 } + fadeIn(motion.defaultEffectsSpec()))
                    .togetherWith(slideOutVertically(motion.fastSpatialSpec()) { -it / 2 } + fadeOut(motion.fastEffectsSpec()))
            },
            contentAlignment = Alignment.Center,
            label = "section",
        ) { name ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (name != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(name, style = MaterialTheme.typography.headlineMediumEmphasized, color = sectionColor(name))
                }
            }
        }
        val next = s.sections.getOrNull(s.sectionIndex + 1)?.name
        AnimatedContent(targetState = next, transitionSpec = { fadeIn(motion.defaultEffectsSpec()).togetherWith(fadeOut(motion.fastEffectsSpec())) }, label = "nextSection") { n ->
            Text(if (n != null) "poi: $n" else "", style = MaterialTheme.typography.titleMedium, color = cs.onSurfaceVariant)
        }
    }
    val seg = s.segment
    val roll = when {
        seg == null -> null
        s.positionMs < seg.sectionStartMs -> "pre-roll"
        s.positionMs >= seg.sectionEndMs && seg.endMs > seg.sectionEndMs -> "post-roll"
        else -> null
    }
    AnimatedVisibility(
        visible = roll != null,
        enter = fadeIn(motion.defaultEffectsSpec()) + expandVertically(motion.defaultSpatialSpec()),
        exit = fadeOut(motion.fastEffectsSpec()) + shrinkVertically(motion.fastSpatialSpec()),
    ) {
        // Keeps the last label while fading out.
        var shown by remember { mutableStateOf("pre-roll") }
        if (roll != null) shown = roll
        Text(shown, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
    }
    if (mode == PlayMode.SHOW) {
        Spacer(Modifier.height(8.dp))
        AnimatedContent(targetState = s.nextTitle, transitionSpec = { fadeIn(motion.defaultEffectsSpec()).togetherWith(fadeOut(motion.fastEffectsSpec())) }, label = "nextTitle") { t ->
            Text(if (t != null) "Prossimo: $t" else "Ultimo brano", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
        }
    }
}

/** Pause between show songs: the seconds roll like a counter. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PauseCountdown(seconds: Int, nextTitle: String?, note: String, onSkip: () -> Unit) {
    val motion = MaterialTheme.motionScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Prossimo brano tra", style = MaterialTheme.typography.titleMedium)
        AnimatedContent(
            targetState = seconds,
            transitionSpec = {
                (slideInVertically(motion.defaultSpatialSpec()) { -it / 2 } + fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.8f))
                    .togetherWith(slideOutVertically(motion.fastSpatialSpec()) { it / 2 } + fadeOut(motion.fastEffectsSpec()))
            },
            contentAlignment = Alignment.Center,
            label = "countdown",
        ) { n ->
            Text("$n", style = MaterialTheme.typography.displayLargeEmphasized, fontSize = 96.sp, color = MaterialTheme.colorScheme.primary)
        }
        Text(nextTitle ?: "", style = MaterialTheme.typography.headlineMediumEmphasized, textAlign = TextAlign.Center)
        if (note.isNotBlank()) {
            Spacer(Modifier.height(16.dp))
            Text(note, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.tertiary, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onSkip, shapes = ButtonDefaults.shapes(),
            modifier = Modifier.heightIn(ButtonDefaults.MediumContainerHeight),
            contentPadding = ButtonDefaults.MediumContentPadding,
        ) { Text("Parti subito", style = ButtonDefaults.textStyleFor(ButtonDefaults.MediumContainerHeight)) }
    }
}

@Composable
private fun RatingButton(text: String, index: Int, colors: ButtonColors, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shapes = connectedButtonShapes(index, 3),
        colors = colors,
        modifier = Modifier.heightIn(ButtonDefaults.MediumContainerHeight),
        contentPadding = ButtonDefaults.MediumContentPadding,
    ) { Text(text, style = ButtonDefaults.textStyleFor(ButtonDefaults.MediumContainerHeight)) }
}
