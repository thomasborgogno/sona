package com.bortho.sona.ui.bands

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumExtendedFloatingActionButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.GuitarMode
import com.bortho.sona.data.SonaRepository
import com.bortho.sona.ui.band.BandEditDialog
import com.bortho.sona.sync.SyncManager
import com.bortho.sona.sync.SyncStatus
import com.bortho.sona.ui.common.ActionIcon
import com.bortho.sona.ui.settings.CloudStatusIcon
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BandsViewModel @Inject constructor(private val repo: SonaRepository, sync: SyncManager) : ViewModel() {
    val bands = repo.observeBands().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val syncStatus = sync.status.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SyncStatus())
    fun create(band: BandEntity) = viewModelScope.launch { repo.createBand(band) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BandsScreen(onOpenBand: (Long) -> Unit, onTuner: () -> Unit, onSettings: () -> Unit, vm: BandsViewModel = hiltViewModel()) {
    val bands by vm.bands.collectAsState()
    val sync by vm.syncStatus.collectAsState()
    var adding by remember { mutableStateOf(false) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val listState = rememberLazyListState()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Sóna") },
                actions = {
                    // Sync state at a glance when signed in; opens the account settings.
                    val motion = MaterialTheme.motionScheme
                    AnimatedVisibility(sync.account != null, enter = fadeIn(motion.defaultEffectsSpec()), exit = fadeOut(motion.fastEffectsSpec())) {
                        IconButton(onClick = onSettings, shapes = IconButtonDefaults.shapes()) { CloudStatusIcon(sync) }
                    }
                    ActionIcon(Icons.Default.GraphicEq, "Accordatore", onClick = onTuner)
                    ActionIcon(Icons.Default.Settings, "Impostazioni", onClick = onSettings)
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            // Expressive medium FAB that collapses to its icon while scrolling down the list.
            MediumExtendedFloatingActionButton(
                text = { Text("Nuova band") },
                icon = { Icon(Icons.Default.Add, null) },
                onClick = { adding = true },
                expanded = listState.firstVisibleItemIndex == 0,
            )
        },
    ) { padding ->
        val motion = MaterialTheme.motionScheme
        AnimatedVisibility(bands.isEmpty(), enter = fadeIn(motion.slowEffectsSpec()), exit = fadeOut(motion.fastEffectsSpec())) {
            Column(Modifier.fillMaxSize().padding(padding).padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Nessuna band", style = MaterialTheme.typography.titleLargeEmphasized)
                Spacer(Modifier.height(8.dp))
                Text("Crea una band, poi aggiungi le registrazioni dei live alla scaletta.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            itemsIndexed(bands, key = { _, b -> b.id }) { i, band ->
                SegmentedListItem(
                    onClick = { onOpenBand(band.id) },
                    modifier = Modifier.animateItem(fadeInSpec = motion.defaultEffectsSpec(), placementSpec = motion.defaultSpatialSpec(), fadeOutSpec = motion.fastEffectsSpec()),
                    shapes = ListItemDefaults.segmentedShapes(i, bands.size),
                    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    leadingContent = {
                        Box(
                            Modifier.size(48.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                band.name.trim().take(1).uppercase(), style = MaterialTheme.typography.titleLargeEmphasized,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    },
                    supportingContent = {
                        Text(
                            if (band.guitarMode == GuitarMode.SINGLE) "Una chitarra"
                            else "Due chitarre" + band.otherGuitarist.takeIf { it.isNotBlank() }?.let { " · con $it" }.orEmpty(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Text(band.name, style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
    if (adding) BandEditDialog(initial = null, onDismiss = { adding = false }) { vm.create(it); adding = false }
}
