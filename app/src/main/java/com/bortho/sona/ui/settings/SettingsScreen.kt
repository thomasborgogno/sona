package com.bortho.sona.ui.settings

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bortho.sona.data.AppSettings
import com.bortho.sona.data.SettingsRepository
import com.bortho.sona.data.SpeedTrainerSettings
import com.bortho.sona.ui.common.BackButton
import com.bortho.sona.sync.AccountRepository
import com.bortho.sona.sync.CodeRequest
import com.google.firebase.auth.PhoneAuthProvider
import com.bortho.sona.sync.SignInResult
import com.bortho.sona.sync.SyncManager
import com.bortho.sona.sync.SyncStatus
import com.bortho.sona.work.OnDeviceModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val model: OnDeviceModel,
    private val accounts: AccountRepository,
    private val sync: SyncManager,
) : ViewModel() {
    val state = settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val syncStatus = sync.status.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SyncStatus(account = accounts.account.value))
    val signingIn = MutableStateFlow(false)
    val accountError = MutableStateFlow<String?>(null)

    /** Phone sign-in: number → SMS code → signed in. */
    sealed interface PhoneStep {
        data object EnterNumber : PhoneStep
        data class EnterCode(val phone: String, val verificationId: String, val resend: PhoneAuthProvider.ForceResendingToken) : PhoneStep
    }
    val phoneStep = MutableStateFlow<PhoneStep>(PhoneStep.EnterNumber)

    /** Needs the Activity: Firebase may show a reCAPTCHA page over it. */
    fun requestCode(activity: Activity, input: String, resend: PhoneAuthProvider.ForceResendingToken? = null) = viewModelScope.launch {
        accountError.value = null
        val phone = AccountRepository.normalizePhone(input) ?: run { accountError.value = "Numero di telefono non valido"; return@launch }
        signingIn.value = true
        when (val r = accounts.requestCode(activity, phone, resend)) {
            is CodeRequest.Sent -> phoneStep.value = PhoneStep.EnterCode(phone, r.verificationId, r.resendToken)
            CodeRequest.SignedIn -> { phoneStep.value = PhoneStep.EnterNumber; sync.syncNow() }
            is CodeRequest.Failed -> accountError.value = "Accesso non riuscito: ${r.message}"
        }
        signingIn.value = false
    }

    fun verifyCode(code: String) = viewModelScope.launch {
        val step = phoneStep.value as? PhoneStep.EnterCode ?: return@launch
        accountError.value = null
        signingIn.value = true
        when (val r = accounts.verifyCode(step.verificationId, code)) {
            SignInResult.Success -> { phoneStep.value = PhoneStep.EnterNumber; sync.syncNow() }
            SignInResult.Cancelled -> Unit
            is SignInResult.Failed -> accountError.value = r.message
        }
        signingIn.value = false
    }

    fun changeNumber() { accountError.value = null; phoneStep.value = PhoneStep.EnterNumber }

    fun signOut() = accounts.signOut()
    fun syncNow() = sync.syncNow()
    fun setWifiOnly(enabled: Boolean) = sync.setWifiOnly(enabled)
    val modelReady = MutableStateFlow(model.isReady())
    val modelProgress = MutableStateFlow<Float?>(null)
    val modelError = MutableStateFlow<String?>(null)

    fun saveToken(t: String) = viewModelScope.launch { settings.setMvsepToken(t) }
    fun saveTrainer(s: SpeedTrainerSettings) = viewModelScope.launch { settings.setSpeedTrainer(s) }
    fun downloadModel() = viewModelScope.launch {
        modelError.value = null
        modelProgress.value = 0f
        try {
            model.download { modelProgress.value = it }
        } catch (e: Exception) {
            modelError.value = e.message ?: "Download non riuscito"
        } finally {
            modelProgress.value = null
            modelReady.value = model.isReady()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val s by vm.state.collectAsState()
    val ready by vm.modelReady.collectAsState()
    val progress by vm.modelProgress.collectAsState()
    val error by vm.modelError.collectAsState()
    var token by remember { mutableStateOf("") }
    LaunchedEffect(s.mvsepToken) { token = s.mvsepToken }
    var st by remember { mutableStateOf(s.speedTrainer) }
    LaunchedEffect(s.speedTrainer) { st = s.speedTrainer }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Impostazioni") }, navigationIcon = { BackButton(onBack) })
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AccountGroup(vm)

            SettingsGroup("Separazione sul dispositivo") {
                Text(
                    if (ready) "Modello Demucs pronto." else "Il modello Demucs (~55 MB) viene scaricato una volta sola. Si scarica anche in automatico alla prima elaborazione.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                val motion = MaterialTheme.motionScheme
                val enter = fadeIn(motion.defaultEffectsSpec()) + expandVertically(motion.defaultSpatialSpec())
                val exit = fadeOut(motion.fastEffectsSpec()) + shrinkVertically(motion.fastSpatialSpec())
                AnimatedVisibility(progress != null, enter = enter, exit = exit) {
                    val shown by animateFloatAsState(progress ?: 1f, motion.defaultEffectsSpec(), label = "download")
                    LinearWavyProgressIndicator(progress = { shown }, modifier = Modifier.fillMaxWidth())
                }
                AnimatedVisibility(error != null, enter = enter, exit = exit) { Text(error ?: "", color = MaterialTheme.colorScheme.error) }
                AnimatedVisibility(!ready && progress == null, enter = enter, exit = exit) {
                    Button(onClick = vm::downloadModel, shapes = ButtonDefaults.shapes()) { Text("Scarica il modello") }
                }
            }

            SettingsGroup("MVSEP") {
                Text("Serve per separare chitarra solista e ritmica. Il token si trova nel tuo profilo su mvsep.com. I brani vengono caricati sul servizio MVSEP. Con l'account attivo il token è salvato nel tuo profilo cloud, come conteggio, accordatore e speed trainer.",
                    style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(token, { token = it }, label = { Text("API token") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                FilledTonalButton(enabled = token != s.mvsepToken, onClick = { vm.saveToken(token) }, shapes = ButtonDefaults.shapes()) { Text("Salva token") }
            }

            SettingsGroup("Speed trainer") {
                NumberField("Velocità iniziale (%)", st.startPercent) { st = st.copy(startPercent = it.coerceIn(25, 100)) }
                NumberField("Incremento (%)", st.stepPercent) { st = st.copy(stepPercent = it.coerceIn(1, 25)) }
                NumberField("Velocità finale (%)", st.targetPercent) { st = st.copy(targetPercent = it.coerceIn(50, 150)) }
                NumberField("Ripetizioni per step", st.repsPerStep) { st = st.copy(repsPerStep = it.coerceIn(1, 20)) }
                FilledTonalButton(enabled = st != s.speedTrainer, onClick = { vm.saveTrainer(st) }, shapes = ButtonDefaults.shapes()) { Text("Salva") }
            }
        }
    }
}

/** A settings group on a large rounded container (readable on the pitch-black background). */
@Composable
internal fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.widthIn(max = 760.dp).fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLargeEmphasized, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun NumberField(label: String, value: Int, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        OutlinedTextField(text, { text = it.filter(Char::isDigit); text.toIntOrNull()?.let(onChange) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(96.dp))
    }
}
