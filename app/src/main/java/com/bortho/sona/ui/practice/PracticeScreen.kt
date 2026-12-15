package com.bortho.sona.ui.practice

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.bortho.sona.player.PlayMode
import com.bortho.sona.player.PlayerController
import com.bortho.sona.ui.common.BackButton
import com.bortho.sona.ui.common.KeepScreenOn
import com.bortho.sona.ui.common.connectedButtonShapes
import com.bortho.sona.ui.common.formatTime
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

/** Stage-style screen for show, focus and review sessions: big text, few controls, screen always on. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PracticeScreen(bandId: Long, mode: PlayMode, maxMastery: Int, fromSongId: Long?, onBack: () -> Unit, vm: PracticeViewModel = hiltViewModel()) {
    LaunchedEffect(Unit) { vm.start(bandId, mode, maxMastery, fromSongId) }
    KeepScreenOn()
    val s by vm.player.state.collectAsState()
    val p = vm.player
    val title = when (mode) { PlayMode.SHOW -> "Show completo"; PlayMode.FOCUS -> "Studio concentrato"; else -> "Ripasso intelligente" }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { padding ->
        val cs = MaterialTheme.colorScheme
        Column(Modifier.fillMaxSize().padding(padding).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // progress through the session
            val (done, total) = if (mode == PlayMode.SHOW) s.showIndex to s.showCount else s.segmentIndex to s.segmentCount
            if (total > 0) {
                Text("${done + 1} / $total", style = MaterialTheme.typography.titleMediumEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LinearWavyProgressIndicator(progress = { (done + 1f) / total }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            }
            Spacer(Modifier.weight(0.5f))
            when {
                s.error != null -> Text(s.error!!, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                s.finished -> Text(if (mode == PlayMode.SHOW) "Fine dello show 🤘" else "Sessione completata", style = MaterialTheme.typography.headlineMediumEmphasized)
                s.pauseRemainingSec != null -> {
                    Text("Prossimo brano tra", style = MaterialTheme.typography.titleMedium)
                    Text("${s.pauseRemainingSec}", style = MaterialTheme.typography.displayLargeEmphasized, fontSize = 96.sp, color = MaterialTheme.colorScheme.primary)
                    Text(s.nextTitle ?: "", style = MaterialTheme.typography.headlineMediumEmphasized, textAlign = TextAlign.Center)
                    if (s.pauseNote.isNotBlank()) {
                        Spacer(Modifier.height(16.dp))
                        Text(s.pauseNote, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.tertiary, textAlign = TextAlign.Center)
                    }
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = { p.skipPause() }, shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(ButtonDefaults.MediumContainerHeight),
                        contentPadding = ButtonDefaults.MediumContentPadding,
                    ) { Text("Parti subito", style = ButtonDefaults.textStyleFor(ButtonDefaults.MediumContainerHeight)) }
                }
                s.loading -> { LoadingIndicator(Modifier.size(72.dp)); Spacer(Modifier.height(8.dp)); Text("Caricamento…", style = MaterialTheme.typography.titleLarge) }
                else -> {
                    Text(s.song?.title ?: "", style = MaterialTheme.typography.headlineLargeEmphasized, textAlign = TextAlign.Center)
                    val section = s.sections.getOrNull(s.sectionIndex)
                    val segName = s.segment?.sectionName
                    val shown = if (mode == PlayMode.SHOW) section?.name else segName
                    if (shown != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(shown, style = MaterialTheme.typography.headlineMediumEmphasized, color = sectionColor(shown))
                    }
                    s.segment?.let { seg ->
                        if (s.positionMs < seg.sectionStartMs) Text("pre-roll", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (mode == PlayMode.SHOW) {
                        s.sections.getOrNull(s.sectionIndex + 1)?.let { Text("poi: ${it.name}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("${formatTime(s.positionMs)} / ${formatTime(s.durationMs)}", style = MaterialTheme.typography.titleMediumEmphasized)
                    if (mode == PlayMode.SHOW && s.nextTitle != null) Text("Prossimo: ${s.nextTitle}", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.weight(1f))
            if (s.awaitingRating) {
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
            } else if (!s.finished) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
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
                        Icon(if (s.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/pausa", Modifier.size(52.dp))
                    }
                    FilledTonalIconButton(onClick = { p.nextInMode() }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(72.dp)) {
                        Icon(Icons.Default.SkipNext, "Successivo", Modifier.size(36.dp))
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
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
