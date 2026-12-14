package com.bortho.sona.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore(name = "settings")

data class SpeedTrainerSettings(val startPercent: Int = 70, val stepPercent: Int = 5, val targetPercent: Int = 100, val repsPerStep: Int = 2)

data class AppSettings(
    val mvsepToken: String = "",
    val tunerReferenceHz: Float = 440f,
    val speedTrainer: SpeedTrainerSettings = SpeedTrainerSettings(),
    val countInEnabled: Boolean = true,
)

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private object Keys {
        val mvsepToken = stringPreferencesKey("mvsep_token")
        val tunerRef = floatPreferencesKey("tuner_ref")
        val stStart = intPreferencesKey("st_start")
        val stStep = intPreferencesKey("st_step")
        val stTarget = intPreferencesKey("st_target")
        val stReps = intPreferencesKey("st_reps")
        val countIn = booleanPreferencesKey("count_in")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { p ->
        val d = SpeedTrainerSettings()
        AppSettings(
            mvsepToken = p[Keys.mvsepToken] ?: "",
            tunerReferenceHz = p[Keys.tunerRef] ?: 440f,
            speedTrainer = SpeedTrainerSettings(
                startPercent = p[Keys.stStart] ?: d.startPercent,
                stepPercent = p[Keys.stStep] ?: d.stepPercent,
                targetPercent = p[Keys.stTarget] ?: d.targetPercent,
                repsPerStep = p[Keys.stReps] ?: d.repsPerStep,
            ),
            countInEnabled = p[Keys.countIn] ?: true,
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setMvsepToken(token: String) = context.dataStore.edit { it[Keys.mvsepToken] = token.trim() }
    suspend fun setCountInEnabled(enabled: Boolean) = context.dataStore.edit { it[Keys.countIn] = enabled }
    suspend fun setTunerReference(hz: Float) = context.dataStore.edit { it[Keys.tunerRef] = hz }
    suspend fun setSpeedTrainer(s: SpeedTrainerSettings) = context.dataStore.edit {
        it[Keys.stStart] = s.startPercent; it[Keys.stStep] = s.stepPercent
        it[Keys.stTarget] = s.targetPercent; it[Keys.stReps] = s.repsPerStep
    }
}
