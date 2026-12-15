package com.bortho.sona.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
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

/** Cloud sync bookkeeping and preferences (same DataStore file as [SettingsRepository]). */
data class SyncPrefsState(
    /** Stem uploads in the background only on unmetered networks (downloads the user asks for always run). */
    val wifiOnly: Boolean = true,
    val lastSyncAt: Long? = null,
    /** Italian message of the last failed sync, null after a successful one. */
    val lastError: String? = null,
    /** Cloud storage for the audio isn't set up / reachable: data sync goes on, stems wait. */
    val storageUnavailable: Boolean = false,
)

@Singleton
class SyncPrefs @Inject constructor(@ApplicationContext private val context: Context) {
    private object Keys {
        val wifiOnly = booleanPreferencesKey("sync_wifi_only")
        val lastSyncAt = longPreferencesKey("sync_last_at")
        val lastError = stringPreferencesKey("sync_last_error")
        val storageUnavailable = booleanPreferencesKey("sync_storage_unavailable")
        val uid = stringPreferencesKey("sync_uid")
        fun watermark(kind: String) = stringPreferencesKey("sync_wm_$kind")
    }

    val state: Flow<SyncPrefsState> = context.dataStore.data.map { p ->
        SyncPrefsState(
            wifiOnly = p[Keys.wifiOnly] ?: true,
            lastSyncAt = p[Keys.lastSyncAt],
            lastError = p[Keys.lastError],
            storageUnavailable = p[Keys.storageUnavailable] ?: false,
        )
    }

    suspend fun current(): SyncPrefsState = state.first()
    suspend fun setWifiOnly(v: Boolean) = context.dataStore.edit { it[Keys.wifiOnly] = v }
    suspend fun setStorageUnavailable(v: Boolean) = context.dataStore.edit { it[Keys.storageUnavailable] = v }
    suspend fun setResult(at: Long?, error: String?) = context.dataStore.edit { p ->
        at?.let { p[Keys.lastSyncAt] = it }
        if (error == null) p.remove(Keys.lastError) else p[Keys.lastError] = error
    }

    /** Uid of the account the local rows were last synced with. */
    suspend fun syncedUid(): String? = context.dataStore.data.first()[Keys.uid]
    suspend fun setSyncedUid(uid: String) = context.dataStore.edit { it[Keys.uid] = uid }

    /** Pull watermark per collection (opaque token of the remote store), null = pull everything. */
    suspend fun watermark(kind: String): String? = context.dataStore.data.first()[Keys.watermark(kind)]
    suspend fun setWatermark(kind: String, token: String?) = context.dataStore.edit { if (token == null) it.remove(Keys.watermark(kind)) else it[Keys.watermark(kind)] = token }
}
