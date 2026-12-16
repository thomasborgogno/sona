package com.bortho.sona.ui.song

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bortho.sona.data.BeatGrid
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.beats

/** Corrections of the beat grid the metronome, bar buttons and pre/post-roll follow. Changes apply at once. */
@Composable
fun GridSheet(song: SongEntity, vm: SongViewModel) {
    val beats = remember(song.beatsJson) { song.beats() }
    val bpm = BeatGrid.bpm(beats)
    val bpb = BeatGrid.beatsPerBar(beats)
    val regular = remember(beats) { BeatGrid.isRegular(beats) }
    val canUndo by vm.canUndoGrid.collectAsState()
    val cs = MaterialTheme.colorScheme

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Tempo e battute", style = MaterialTheme.typography.headlineSmallEmphasized, modifier = Modifier.weight(1f))
            TextButton(enabled = canUndo, onClick = { vm.undoGrid() }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Filled.Undo, null); Spacer(Modifier.width(6.dp)); Text("Annulla")
            }
        }
        Text(
            listOfNotNull(bpm?.let { "%.1f BPM".format(it) }, "$bpb/4", if (regular) "tempo costante" else "tempo variabile").joinToString(" · "),
            style = MaterialTheme.typography.titleMedium, color = cs.primary,
        )
        Text(
            "Le modifiche valgono subito: attiva il metronomo e ascolta mentre correggi. Seguono la griglia anche i pulsanti ±1 battuta e pre/post-roll.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))

        Section("Tocca a tempo") { TapTempo(vm) }

        Section("Battere") {
            Text("Metti in pausa (o fermati) su un \"uno\" della battuta, poi:", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            FilledTonalButton(onClick = { vm.downbeatAtPlayhead() }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Default.MyLocation, null); Spacer(Modifier.width(8.dp)); Text("L'uno è qui (al cursore)")
            }
        }

        Section("Tempo") {
            if (!regular) {
                Text(
                    "Se il click \"zoppica\": \"Click più stabile\" leviga i battiti ma segue la band quando accelera o rallenta (brani suonati senza click). \"Tempo costante\" mette un tempo fisso: solo per brani registrati a click.",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { vm.editGrid { b, s -> BeatGrid.smooth(b, s.durationMs) } }, shapes = ButtonDefaults.shapes()) {
                        Icon(Icons.Default.AutoFixHigh, null); Spacer(Modifier.width(8.dp)); Text("Click più stabile")
                    }
                    OutlinedButton(onClick = { vm.makeRegular() }, shapes = ButtonDefaults.shapes()) {
                        Icon(Icons.Default.GridOn, null); Spacer(Modifier.width(8.dp)); Text("Tempo costante")
                    }
                }
            } else if (bpm != null) {
                Text("BPM (resta allineato l'uno più vicino al cursore):", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (d in listOf(-1.0, -0.1, 0.1, 1.0)) {
                        OutlinedButton(onClick = { vm.setBpm(bpm + d) }, shapes = ButtonDefaults.shapes()) {
                            Text((if (d > 0) "+" else "−") + (if (kotlin.math.abs(d) < 1) "0,1" else "1"))
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.editGrid { b, _ -> BeatGrid.doubleTempo(b) } }, shapes = ButtonDefaults.shapes()) { Text("Tempo ×2") }
                OutlinedButton(onClick = { vm.editGrid { b, _ -> BeatGrid.halveTempo(b) } }, shapes = ButtonDefaults.shapes()) { Text("Tempo ÷2") }
            }
        }

        Section("Battiti per battuta") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (n in 2..7) FilterChip(selected = n == bpb, onClick = { vm.editGrid { b, _ -> BeatGrid.withBeatsPerBar(b, n) } }, label = { Text("$n") })
            }
        }

        Section("Sposta tutta la griglia") {
            Text("Se il click arriva sempre un po' prima o un po' dopo la band.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (d in listOf(-20L, -5L, 5L, 20L)) {
                    OutlinedButton(onClick = { vm.editGrid { b, s -> BeatGrid.shift(b, d, s.durationMs) } }, shapes = ButtonDefaults.shapes()) {
                        Text((if (d > 0) "+" else "−") + "${kotlin.math.abs(d)} ms")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
/** Tap pad: taps along the playing song, then locks the beats onto the track at the tapped tempo. */
@Composable
private fun TapTempo(vm: SongViewModel) {
    val taps by vm.taps.collectAsState()
    val aligning by vm.tapAligning.collectAsState()
    val playing by vm.player.state.collectAsState()
    var active by rememberSaveable { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme

    Text(
        "Fai partire il brano e tocca a tempo per almeno 8 colpi, cominciando da un \"uno\" della battuta. L'app ricava il tempo e aggancia i battiti alla batteria della traccia, seguendo anche le accelerazioni.",
        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
    )
    AnimatedContent(
        targetState = when { aligning != null -> 2; active -> 1; else -> 0 },
        transitionSpec = { fadeIn(motion.defaultEffectsSpec()).togetherWith(fadeOut(motion.fastEffectsSpec())) },
        label = "tap",
    ) { step ->
        when (step) {
            0 -> FilledTonalButton(onClick = { active = true; vm.startTapping() }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Default.TouchApp, null); Spacer(Modifier.width(8.dp)); Text("Tocca a tempo")
            }
            1 -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Each tap flashes the pad; onPress fires on touch down (lowest latency).
                val flash = remember { Animatable(0f) }
                LaunchedEffect(taps.size) { if (taps.isNotEmpty()) { flash.snapTo(1f); flash.animateTo(0f, tween(220)) } }
                val bpm = vm.tapBpm(taps)
                Box(
                    Modifier.fillMaxWidth().height(160.dp).clip(MaterialTheme.shapes.extraLarge)
                        .background(lerp(cs.primaryContainer, cs.primary, flash.value))
                        .pointerInput(Unit) { detectTapGestures(onPress = { vm.tap() }) },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("TOCCA QUI A TEMPO", style = MaterialTheme.typography.titleLargeEmphasized, color = cs.onPrimaryContainer)
                        Text(
                            when {
                                !playing.isPlaying -> "Avvia la riproduzione"
                                taps.isEmpty() -> "Il primo tocco su un \"uno\""
                                else -> listOfNotNull("${taps.size} tocchi", bpm?.let { "≈ %.1f BPM".format(it) }).joinToString(" · ")
                            },
                            style = MaterialTheme.typography.bodyMedium, color = cs.onPrimaryContainer,
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = taps.size >= 4, onClick = { active = false; vm.applyTaps() }, shapes = ButtonDefaults.shapes()) { Text("Applica") }
                    OutlinedButton(enabled = taps.isNotEmpty(), onClick = { vm.clearTaps() }, shapes = ButtonDefaults.shapes()) { Text("Ricomincia") }
                    TextButton(onClick = { active = false; vm.clearTaps() }, shapes = ButtonDefaults.shapes()) { Text("Chiudi") }
                }
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Aggancio dei battiti alla traccia…", style = MaterialTheme.typography.bodyMedium)
                val shown by animateFloatAsState(aligning ?: 0f, motion.defaultEffectsSpec(), label = "align")
                LinearWavyProgressIndicator(progress = { shown }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Text(title, style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(6.dp))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    Spacer(Modifier.height(8.dp))
}
