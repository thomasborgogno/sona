package com.bortho.sona.ui.settings

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Password
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.unit.dp
import com.bortho.sona.sync.SyncStatus
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Account (phone sign-in) and cloud sync. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun AccountGroup(vm: SettingsViewModel) {
    val status by vm.syncStatus.collectAsState()
    val signingIn by vm.signingIn.collectAsState()
    val error by vm.accountError.collectAsState()
    val activity = LocalActivity.current
    val motion = MaterialTheme.motionScheme
    SettingsGroup("Account e sincronizzazione") {
        AnimatedContent(
            targetState = status.account != null,
            transitionSpec = { (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.96f)).togetherWith(fadeOut(motion.fastEffectsSpec())) },
            label = "account",
        ) { signedIn ->
            Column(Modifier.fillMaxWidth().animateContentSize(motion.defaultSpatialSpec()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!signedIn) {
                    PhoneSignIn(vm, signingIn, activity)
                } else {
                    SignedIn(status, vm, onSignOut = vm::signOut)
                }
            }
        }
        AnimatedVisibility(
            error != null,
            enter = fadeIn(motion.defaultEffectsSpec()) + expandVertically(motion.defaultSpatialSpec()),
            exit = fadeOut(motion.fastEffectsSpec()) + shrinkVertically(motion.fastSpatialSpec()),
        ) { Text(error ?: "", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SignedIn(status: SyncStatus, vm: SettingsViewModel, onSignOut: () -> Unit) {
    val account = status.account ?: return
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(48.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(cs.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                (account.name ?: "S").trim().take(1).uppercase(),
                style = MaterialTheme.typography.titleLargeEmphasized, color = cs.onPrimaryContainer,
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(account.phone ?: account.name ?: "Account Sóna", style = MaterialTheme.typography.titleMedium)
            Text("Accesso con numero di telefono", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }

    // Status line: running, error, or the time of the last sync.
    val motion = MaterialTheme.motionScheme
    val line = statusLine(status)
    AnimatedContent(
        targetState = line,
        transitionSpec = { fadeIn(motion.defaultEffectsSpec()).togetherWith(fadeOut(motion.fastEffectsSpec())) },
        label = "syncStatus",
    ) { l ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                when (l.kind) {
                    LineKind.RUNNING -> LoadingIndicator(Modifier.size(28.dp))
                    LineKind.ERROR -> Icon(Icons.Default.SyncProblem, null, tint = cs.error)
                    LineKind.DONE -> Icon(Icons.Default.CloudDone, null, tint = cs.primary)
                    LineKind.NEVER -> Icon(Icons.Default.CloudQueue, null, tint = cs.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(l.text, style = MaterialTheme.typography.bodyLarge, color = if (l.kind == LineKind.ERROR) cs.error else cs.onSurface)
        }
    }

    val details = buildList {
        if (status.pendingChanges > 0 && !status.running) add(if (status.pendingChanges == 1) "1 modifica da inviare" else "${status.pendingChanges} modifiche da inviare")
        if (status.pendingUploads > 0) {
            val songs = if (status.pendingUploads == 1) "1 brano" else "${status.pendingUploads} brani"
            add(
                when {
                    status.storageUnavailable -> "Audio di $songs in attesa: l'archivio audio nel cloud non è ancora disponibile. Band, brani e sezioni si sincronizzano comunque."
                    status.wifiOnly -> "Audio di $songs da caricare (alla prossima connessione Wi-Fi)"
                    else -> "Audio di $songs da caricare"
                },
            )
        }
    }
    details.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Trasferisci audio solo su Wi-Fi", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Vale per i caricamenti automatici; i download che chiedi tu partono su qualsiasi rete.",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = status.wifiOnly, onCheckedChange = vm::setWifiOnly)
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = vm::syncNow, enabled = !status.running, shapes = ButtonDefaults.shapes()) {
            Icon(Icons.Default.Sync, null); Spacer(Modifier.width(8.dp)); Text("Sincronizza ora")
        }
        OutlinedButton(onClick = onSignOut, shapes = ButtonDefaults.shapes()) {
            Icon(Icons.AutoMirrored.Filled.Logout, null); Spacer(Modifier.width(8.dp)); Text("Esci")
        }
    }
    Text(
        "Uscendo, i dati restano su questo dispositivo e la sincronizzazione si ferma.",
        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
    )
}

/** Phone number → SMS code. The code is read automatically when Android can; otherwise the user types it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PhoneSignIn(vm: SettingsViewModel, busy: Boolean, activity: Activity?) {
    val step by vm.phoneStep.collectAsState()
    val motion = MaterialTheme.motionScheme
    Text(
        "Accedi con il tuo numero di telefono per avere band, scalette, sezioni e audio su tutti i tuoi dispositivi. " +
            "Senza account Sóna funziona comunque, solo su questo dispositivo.",
        style = MaterialTheme.typography.bodyMedium,
    )
    AnimatedContent(
        targetState = step,
        transitionSpec = { (fadeIn(motion.defaultEffectsSpec()) + slideInHorizontally(motion.defaultSpatialSpec()) { it / 8 }).togetherWith(fadeOut(motion.fastEffectsSpec())) },
        contentKey = { it is SettingsViewModel.PhoneStep.EnterCode },
        label = "phoneStep",
    ) { s ->
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (s) {
                SettingsViewModel.PhoneStep.EnterNumber -> {
                    var phone by rememberSaveable { mutableStateOf("+39 ") }
                    OutlinedTextField(
                        phone, { phone = it },
                        label = { Text("Numero di telefono") },
                        leadingIcon = { Icon(Icons.Default.Phone, null) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { activity?.let { vm.requestCode(it, phone) } }),
                        modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                    )
                    Button(
                        onClick = { activity?.let { vm.requestCode(it, phone) } },
                        enabled = !busy && activity != null && phone.count(Char::isDigit) >= 8,
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        if (busy) LoadingIndicator(Modifier.size(20.dp)) else Icon(Icons.Default.Sms, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Invia codice SMS")
                    }
                }
                is SettingsViewModel.PhoneStep.EnterCode -> {
                    var code by rememberSaveable(s.verificationId) { mutableStateOf("") }
                    Text("Abbiamo inviato un codice a ${s.phone}.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        code, { v -> code = v.filter(Char::isDigit).take(6); if (code.length == 6 && !busy) vm.verifyCode(code) },
                        label = { Text("Codice di 6 cifre") },
                        leadingIcon = { Icon(Icons.Default.Password, null) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (code.length == 6) vm.verifyCode(code) }),
                        modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.verifyCode(code) }, enabled = !busy && code.length == 6, shapes = ButtonDefaults.shapes()) {
                            if (busy) LoadingIndicator(Modifier.size(20.dp)) else Icon(Icons.Default.Check, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Accedi")
                        }
                        OutlinedButton(onClick = { activity?.let { vm.requestCode(it, s.phone, s.resend) } }, enabled = !busy && activity != null, shapes = ButtonDefaults.shapes()) {
                            Text("Invia di nuovo")
                        }
                        TextButton(onClick = vm::changeNumber, enabled = !busy, shapes = ButtonDefaults.shapes()) { Text("Cambia numero") }
                    }
                }
            }
        }
    }
}

private enum class LineKind { RUNNING, ERROR, DONE, NEVER }
private data class StatusLine(val kind: LineKind, val text: String)

private fun statusLine(s: SyncStatus): StatusLine = when {
    s.running -> StatusLine(LineKind.RUNNING, "Sincronizzazione…")
    s.error != null -> StatusLine(LineKind.ERROR, s.error)
    s.lastSyncAt != null -> StatusLine(LineKind.DONE, "Sincronizzato ${formatWhen(s.lastSyncAt)}")
    else -> StatusLine(LineKind.NEVER, "Non ancora sincronizzato")
}

/** "alle 14:32" today, "ieri alle 14:32", otherwise "il 12/12 alle 14:32". */
internal fun formatWhen(ms: Long, now: Long = System.currentTimeMillis()): String {
    val time = SimpleDateFormat("HH:mm", Locale.ITALIAN).format(Date(ms))
    val day = Calendar.getInstance().apply { timeInMillis = ms }
    val today = Calendar.getInstance().apply { timeInMillis = now }
    fun Calendar.sameDay(o: Calendar) = get(Calendar.YEAR) == o.get(Calendar.YEAR) && get(Calendar.DAY_OF_YEAR) == o.get(Calendar.DAY_OF_YEAR)
    val yesterday = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    return when {
        day.sameDay(today) -> "alle $time"
        day.sameDay(yesterday) -> "ieri alle $time"
        else -> "il ${SimpleDateFormat("d/M", Locale.ITALIAN).format(Date(ms))} alle $time"
    }
}

/** Small cloud icon for top bars: sync state at a glance. */
@Composable
fun CloudStatusIcon(status: SyncStatus) {
    val cs = MaterialTheme.colorScheme
    when {
        status.running -> {
            // Spins while syncing (the sync arrows turn counter-clockwise).
            val angle by rememberInfiniteTransition(label = "sync").animateFloat(
                0f, -360f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "syncAngle",
            )
            Icon(Icons.Default.Sync, "Sincronizzazione in corso", Modifier.rotate(angle))
        }
        status.error != null -> Icon(Icons.Default.SyncProblem, "Errore di sincronizzazione", tint = cs.error)
        status.lastSyncAt == null -> Icon(Icons.Default.CloudOff, "Non ancora sincronizzato")
        else -> Icon(Icons.Default.CloudDone, "Sincronizzato")
    }
}
