package com.bortho.sona.ui.bands

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.GuitarMode
import com.bortho.sona.data.SonaRepository
import com.bortho.sona.ui.band.BandEditDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BandsViewModel @Inject constructor(private val repo: SonaRepository) : ViewModel() {
    val bands = repo.observeBands().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun create(band: BandEntity) = viewModelScope.launch { repo.createBand(band) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BandsScreen(onOpenBand: (Long) -> Unit, onTuner: () -> Unit, onSettings: () -> Unit, vm: BandsViewModel = hiltViewModel()) {
    val bands by vm.bands.collectAsState()
    var adding by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Sóna") },
                actions = {
                    IconButton(onClick = onTuner) { Icon(Icons.Default.GraphicEq, "Accordatore") }
                    IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Impostazioni") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Nuova band") })
        },
    ) { padding ->
        if (bands.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(padding).padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Nessuna band", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text("Crea una band, poi aggiungi le registrazioni dei live alla scaletta.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(bands, key = { it.id }) { band ->
                Card(Modifier.fillMaxWidth().clickable { onOpenBand(band.id) }) {
                    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(band.name, style = MaterialTheme.typography.titleLarge)
                            Text(
                                if (band.guitarMode == GuitarMode.SINGLE) "Una chitarra"
                                else "Due chitarre" + band.otherGuitarist.takeIf { it.isNotBlank() }?.let { " · con $it" }.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
    if (adding) BandEditDialog(initial = null, onDismiss = { adding = false }) { vm.create(it); adding = false }
}
