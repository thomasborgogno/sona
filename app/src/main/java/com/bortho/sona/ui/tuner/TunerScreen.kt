package com.bortho.sona.ui.tuner

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bortho.sona.data.SettingsRepository
import com.bortho.sona.tuner.Tuner
import com.bortho.sona.tuner.TunerReading
import com.bortho.sona.ui.common.BackButton
import com.bortho.sona.ui.common.KeepScreenOn
import com.bortho.sona.ui.common.connectedButtonShapes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs

@HiltViewModel
class TunerViewModel @Inject constructor(val tuner: Tuner, private val settings: SettingsRepository) : ViewModel() {
    val reference = settings.settings.map { it.tunerReferenceHz }.stateIn(viewModelScope, SharingStarted.Eagerly, 440f)
    fun setReference(hz: Float) = viewModelScope.launch { settings.setTunerReference(hz.coerceIn(430f, 450f)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TunerScreen(onBack: () -> Unit, vm: TunerViewModel = hiltViewModel()) {
    KeepScreenOn()
    val context = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.RECORD_AUDIO) }
    val ref by vm.reference.collectAsState()
    Scaffold(topBar = {
        TopAppBar(title = { Text("Accordatore") }, navigationIcon = { BackButton(onBack) })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (!granted) {
                Text("Serve il permesso del microfono per accordare.")
                Spacer(Modifier.height(12.dp))
                Button(onClick = { launcher.launch(Manifest.permission.RECORD_AUDIO) }, shapes = ButtonDefaults.shapes()) { Text("Concedi") }
                return@Column
            }
            val reading by produceState<TunerReading?>(null, ref) {
                vm.tuner.readings(ref).catch { value = null }.collect { value = it }
            }
            Spacer(Modifier.weight(1f))
            val r = reading
            val inTune = r != null && abs(r.cents) <= 3f
            val motion = MaterialTheme.motionScheme
            val color by animateColorAsState(
                when { r == null -> MaterialTheme.colorScheme.onSurfaceVariant; inTune -> Color(0xFF66BB6A); else -> MaterialTheme.colorScheme.primary },
                motion.fastEffectsSpec(), label = "tuneColor",
            )
            // The note pops in when it changes; the needle glides (read only while drawing).
            AnimatedContent(
                targetState = r?.noteName ?: "–",
                transitionSpec = { (fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = 0.8f)).togetherWith(fadeOut(motion.fastEffectsSpec())) },
                label = "note",
            ) { note -> Text(note, style = MaterialTheme.typography.displayLargeEmphasized, fontSize = 120.sp, lineHeight = 132.sp, color = color) }
            val cents by animateFloatAsState(r?.cents?.coerceIn(-50f, 50f) ?: 0f, motion.fastSpatialSpec(), label = "needle")
            val needleAlpha by animateFloatAsState(if (r == null) 0f else 1f, motion.fastEffectsSpec(), label = "needleAlpha")
            Text(r?.let { "%+.0f cent · %.1f Hz".format(it.cents, it.frequencyHz) } ?: "Suona una corda", style = MaterialTheme.typography.titleLargeEmphasized)
            Spacer(Modifier.height(32.dp))
            val needleColor = color
            val track = MaterialTheme.colorScheme.outline
            // Cents meter on a rounded container, so it reads as a control on the black background.
            Canvas(
                Modifier.widthIn(max = 720.dp).fillMaxWidth().height(96.dp)
                    .clip(MaterialTheme.shapes.extraLarge).background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            ) {
                val mid = size.width / 2
                drawLine(track, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 6f)
                for (c in -50..50 step 10) {
                    val x = mid + c / 50f * mid
                    drawLine(track, Offset(x, size.height * (if (c == 0) 0.1f else 0.3f)), Offset(x, size.height * (if (c == 0) 0.9f else 0.7f)), strokeWidth = if (c == 0) 4f else 2f)
                }
                if (needleAlpha > 0f) {
                    val x = mid + (cents / 50f) * mid
                    drawLine(needleColor.copy(alpha = needleAlpha), Offset(x, 0f), Offset(x, size.height), strokeWidth = 8f)
                }
            }
            Spacer(Modifier.weight(1f))
            // Reference pitch as a connected −/value/+ group.
            val side = ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = { vm.setReference(ref - 1) }, modifier = Modifier.height(48.dp), shapes = connectedButtonShapes(0, 3), colors = side) { Text("−", style = MaterialTheme.typography.titleLarge) }
                Box(
                    Modifier.height(48.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center,
                ) { Text("La = %.0f Hz".format(ref), style = MaterialTheme.typography.bodyLargeEmphasized) }
                FilledTonalButton(onClick = { vm.setReference(ref + 1) }, modifier = Modifier.height(48.dp), shapes = connectedButtonShapes(2, 3), colors = side) { Text("+", style = MaterialTheme.typography.titleLarge) }
            }
        }
    }
}
