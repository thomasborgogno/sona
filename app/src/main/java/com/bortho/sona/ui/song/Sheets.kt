package com.bortho.sona.ui.song

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.beatIntervalAt
import com.bortho.sona.data.beats
import com.bortho.sona.domain.Stem
import com.bortho.sona.domain.StemLayout
import com.bortho.sona.ui.common.ActionIcon
import com.bortho.sona.ui.common.connectedButtonShapes

@Composable
fun MixerSheet(song: SongEntity, vm: SongViewModel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
        Text("Mixer", style = MaterialTheme.typography.headlineSmallEmphasized)
        Spacer(Modifier.height(4.dp))
        Text("Il volume si somma alle scelte per sezione: le chitarre suonano solo dove il ruolo della sezione le attiva.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        GainRow("Band", song.gainRest) { g -> vm.updateSong { it.copy(gainRest = g) } }
        if (song.stemLayout == StemLayout.LEAD_RHYTHM) {
            GainRow("Chitarra solista", song.gainLead) { g -> vm.updateSong { it.copy(gainLead = g) } }
            GainRow("Chitarra ritmica", song.gainRhythm) { g -> vm.updateSong { it.copy(gainRhythm = g) } }
        } else {
            GainRow("Chitarra", song.gainGuitar) { g -> vm.updateSong { it.copy(gainGuitar = g) } }
        }
        if (song.hasClick) GainRow("Click", song.gainClick) { g -> vm.updateSong { it.copy(gainClick = g) } }
        if (song.hasCounter) GainRow("Counter", song.gainCounter) { g -> vm.updateSong { it.copy(gainCounter = g) } }
        GainRow("Metronomo", song.metronomeGain, max = 1f) { g -> vm.updateSong { it.copy(metronomeGain = g) } }
    }
}

@Composable
private fun GainRow(label: String, value: Float, max: Float = 2f, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(130.dp), style = MaterialTheme.typography.bodyLarge)
        // Controlled slider (the value comes from the song); same wiring as the deprecated value-based overload.
        val state = remember(max) { SliderState(value, 0, 0f..max) }
        state.value = value
        Slider(state = state, onValueChange = onChange, modifier = Modifier.weight(1f))
        Text("${(value * 100).toInt()}%", Modifier.width(56.dp).padding(start = 8.dp), style = MaterialTheme.typography.labelLargeEmphasized)
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun InEarSheet(song: SongEntity, vm: SongViewModel) {
    val clickPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { u -> vm.importInEar(Stem.CLICK, u) } }
    val counterPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { u -> vm.importInEar(Stem.COUNTER, u) } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Click e counter", style = MaterialTheme.typography.headlineSmallEmphasized)
        TrackLine("Click", song.hasClick, onImport = { clickPicker.launch(arrayOf("audio/*")) }, onRemove = { vm.removeInEar(Stem.CLICK) })
        TrackLine("Counter", song.hasCounter, onImport = { counterPicker.launch(arrayOf("audio/*")) }, onRemove = { vm.removeInEar(Stem.COUNTER) })
        if (song.hasClick || song.hasCounter) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Text("Allineamento al live", style = MaterialTheme.typography.titleMediumEmphasized)
            Text("Click e counter si spostano insieme. Offset: ${song.inEarOffsetMs} ms", style = MaterialTheme.typography.bodyMedium)
            // Fine nudges as two connected button groups (earlier / later).
            val nudge = nudgeColors()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(listOf(-1000L, -100L, -10L, -1L), listOf(1L, 10L, 100L, 1000L)).forEach { group ->
                    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                        group.forEachIndexed { i, d ->
                            FilledTonalButton(
                                onClick = { vm.updateSong { it.copy(inEarOffsetMs = it.inEarOffsetMs + d) } },
                                shapes = connectedButtonShapes(i, group.size), colors = nudge, contentPadding = PaddingValues(horizontal = 14.dp),
                            ) { Text(if (d > 0) "+$d" else "$d") }
                        }
                    }
                }
            }
            // The automatic suggestion can be off by whole beats on steady tempos: nudge by one beat.
            val beatMs = song.beats().let { b -> if (b.size > 1) b.beatIntervalAt(b[b.size / 2].timeMs) else 500L }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(listOf("−1 battito" to -beatMs, "+1 battito" to beatMs), listOf("−1 battuta" to -4 * beatMs, "+1 battuta" to 4 * beatMs)).forEach { group ->
                    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                        group.forEachIndexed { i, (label, d) ->
                            FilledTonalButton(
                                onClick = { vm.updateSong { it.copy(inEarOffsetMs = it.inEarOffsetMs + d) } },
                                shapes = connectedButtonShapes(i, group.size), colors = nudge,
                            ) { Text(label) }
                        }
                    }
                }
            }
            if (song.hasClick) Button(onClick = vm::suggestOffset, shapes = ButtonDefaults.shapes(), modifier = Modifier.padding(top = 4.dp)) {
                Icon(Icons.Default.AutoFixHigh, null); Spacer(Modifier.width(8.dp)); Text("Suggerisci automaticamente")
            }
            Text("Valori positivi: il click parte dopo l'inizio della registrazione.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun nudgeColors(): ButtonColors = ButtonDefaults.filledTonalButtonColors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface,
)

@Composable
private fun TrackLine(label: String, present: Boolean, onImport: () -> Unit, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(90.dp), style = MaterialTheme.typography.bodyLarge)
        Text(if (present) "caricato" else "assente", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = onImport, shapes = ButtonDefaults.shapes()) { Text(if (present) "Sostituisci" else "Importa") }
        if (present) ActionIcon(Icons.Default.Delete, "Rimuovi", onClick = onRemove)
    }
}
