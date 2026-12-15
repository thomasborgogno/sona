package com.bortho.sona.ui.band

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.GuitarMode
import com.bortho.sona.separation.SeparationEngineType
import com.bortho.sona.ui.common.DialogButton
import com.bortho.sona.ui.common.connectedToggleShapes
import com.bortho.sona.ui.common.sonaToggleColors

@Composable
fun BandEditDialog(initial: BandEntity?, onDismiss: () -> Unit, onSave: (BandEntity) -> Unit) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var mode by remember { mutableStateOf(initial?.guitarMode ?: GuitarMode.SINGLE) }
    var other by remember { mutableStateOf(initial?.otherGuitarist ?: "") }
    var pause by remember { mutableStateOf((initial?.defaultPauseSec ?: 20).toString()) }
    var engine by remember { mutableStateOf(initial?.separationEngine ?: SeparationEngineType.ON_DEVICE) }
    var countIn by remember { mutableStateOf((initial?.countInBeats ?: 4).toString()) }
    var preroll by remember { mutableStateOf((initial?.prerollBars ?: 2).toString()) }
    var postroll by remember { mutableStateOf((initial?.postrollBars ?: 1).toString()) }
    var fade by remember { mutableStateOf(((initial?.fadeMs ?: 1500) / 100 / 10.0).toString()) }
    val number = KeyboardOptions(keyboardType = KeyboardType.Number)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Nuova band" else "Impostazioni band") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Nome") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Chitarre", style = MaterialTheme.typography.labelLargeEmphasized)
                // Single-select connected button group
                Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                    ChoiceButton("Solo io", mode == GuitarMode.SINGLE, 0, 2, Modifier.weight(1f)) { mode = GuitarMode.SINGLE }
                    ChoiceButton("Due chitarristi", mode == GuitarMode.DUAL, 1, 2, Modifier.weight(1f)) { mode = GuitarMode.DUAL }
                }
                if (mode == GuitarMode.DUAL) {
                    OutlinedTextField(other, { other = it }, label = { Text("Nome dell'altro chitarrista") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                Text("Separazione", style = MaterialTheme.typography.labelLargeEmphasized)
                Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                    ChoiceButton("Sul dispositivo", engine == SeparationEngineType.ON_DEVICE, 0, 2, Modifier.weight(1f)) { engine = SeparationEngineType.ON_DEVICE }
                    ChoiceButton("MVSEP", engine == SeparationEngineType.MVSEP, 1, 2, Modifier.weight(1f)) { engine = SeparationEngineType.MVSEP }
                }
                Text(
                    when {
                        engine == SeparationEngineType.MVSEP && mode == GuitarMode.DUAL -> "Chitarra solista e ritmica separate (serve il token MVSEP nelle impostazioni)."
                        engine == SeparationEngineType.MVSEP -> "Traccia chitarra separata con MVSEP (serve il token)."
                        mode == GuitarMode.DUAL -> "Un'unica traccia chitarra: accesa negli assoli dell'altro chitarrista, muta altrove."
                        else -> "Un'unica traccia chitarra, elaborata offline sul dispositivo."
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(pause, { pause = it }, label = { Text("Pausa tra i brani (s)") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(countIn, { countIn = it }, label = { Text("Conteggio iniziale (battiti, 0 = no)") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(preroll, { preroll = it }, label = { Text("Pre-roll prima delle sezioni (battute)") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(postroll, { postroll = it }, label = { Text("Post-roll dopo le sezioni (battute)") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(fade, { fade = it }, label = { Text("Dissolvenza studio concentrato (s)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), shapes = ButtonDefaults.shapes(), onClick = {
                val base = initial ?: BandEntity(name = name)
                onSave(
                    base.copy(
                        name = name.trim(), guitarMode = mode, otherGuitarist = other.trim(), separationEngine = engine,
                        defaultPauseSec = pause.toIntOrNull()?.coerceIn(0, 600) ?: base.defaultPauseSec,
                        countInBeats = countIn.toIntOrNull()?.coerceIn(0, 16) ?: base.countInBeats,
                        prerollBars = preroll.toIntOrNull()?.coerceIn(0, 16) ?: base.prerollBars,
                        postrollBars = postroll.toIntOrNull()?.coerceIn(0, 16) ?: base.postrollBars,
                        fadeMs = fade.replace(',', '.').toDoubleOrNull()?.let { (it * 1000).toInt().coerceIn(0, 10000) } ?: base.fadeMs,
                    ),
                )
            }) { Text("Salva") }
        },
        dismissButton = { DialogButton("Annulla", onClick = onDismiss) },
    )
}

/** One option of a single-select connected button group. */
@Composable
private fun ChoiceButton(label: String, selected: Boolean, index: Int, count: Int, modifier: Modifier, onSelect: () -> Unit) {
    ToggleButton(
        checked = selected, onCheckedChange = { onSelect() }, modifier = modifier.semantics { role = Role.RadioButton },
        shapes = connectedToggleShapes(index, count), colors = sonaToggleColors(),
    ) { Text(label, maxLines = 1) }
}
