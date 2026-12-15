package com.bortho.sona.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import com.bortho.sona.data.SonaDatabase
import com.bortho.sona.data.SongStatus
import com.bortho.sona.data.SyncBacklog
import com.bortho.sona.data.SyncPrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Everything the UI shows about the sync. */
data class SyncStatus(
    val account: Account? = null,
    val running: Boolean = false,
    val lastSyncAt: Long? = null,
    val error: String? = null,
    /** Local changes not in the cloud yet (rows + deletions). */
    val pendingChanges: Int = 0,
    /** Songs whose audio still has to be uploaded. */
    val pendingUploads: Int = 0,
    val storageUnavailable: Boolean = false,
    val wifiOnly: Boolean = true,
)

/**
 * Schedules the sync while signed in: right away (app start, sign-in), ~10 s after local changes, every 6 hours,
 * and once on Wi-Fi when audio is waiting for an unmetered network. Signing out stops it; local data stays.
 */
@Singleton
class SyncManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accounts: AccountRepository,
    private val db: SonaDatabase,
    private val prefs: SyncPrefs,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val work get() = WorkManager.getInstance(context)
    private val songs = db.songDao()

    // Lazy: WorkManager must not be initialised while Hilt is still injecting the Application (worker factory).
    val status: Flow<SyncStatus> by lazy { statusFlow() }

    private fun statusFlow(): Flow<SyncStatus> = combine(
        accounts.account,
        work.getWorkInfosForUniqueWorkFlow(WORK_SYNC).map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } },
        prefs.state,
        db.syncDao().observeBacklog(),
    ) { account, running, p, backlog ->
        SyncStatus(account, running, p.lastSyncAt, p.lastError, backlog.dirty, backlog.pendingUploads, p.storageUnavailable, p.wifiOnly)
    }.distinctUntilChanged()

    @OptIn(FlowPreview::class)
    fun start() {
        scope.launch {
            accounts.account.map { it?.uid }.distinctUntilChanged().collectLatest { uid ->
                if (uid == null) {
                    stop()
                    return@collectLatest
                }
                requestSync()
                work.enqueueUniquePeriodicWork(
                    WORK_PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS).setConstraints(connected()).build(),
                ).await()
                // Debounced sync after local changes. The signature changes with every new local change, not with
                // the sync's own bookkeeping, so the sync doesn't retrigger itself.
                db.syncDao().observeBacklog()
                    .filter { it.dirty > 0 || it.pendingUploads > 0 }
                    .distinctUntilChanged()
                    .debounce(DEBOUNCE_MS)
                    .collect { backlog -> onBacklog(backlog) }
            }
        }
    }

    private suspend fun onBacklog(backlog: SyncBacklog) {
        requestSync()
        // Audio waiting for Wi-Fi: one more run as soon as an unmetered network shows up.
        if (backlog.pendingUploads > 0 && prefs.current().wifiOnly) {
            work.enqueueUniqueWork(
                WORK_WIFI, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(Constraints(requiredNetworkType = NetworkType.UNMETERED)).build(),
            ).await()
        }
    }

    /** "Sincronizza ora", sign-in, app start. Doesn't pile up runs: one waiting run is enough. */
    fun syncNow() = scope.launch { requestSync() }

    private suspend fun requestSync() {
        val states = work.getWorkInfosForUniqueWorkFlow(WORK_SYNC).first().map { it.state }
        if (WorkInfo.State.ENQUEUED in states || WorkInfo.State.BLOCKED in states) return
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(connected())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // While a run is going, the new one follows it (it will see the changes made meanwhile).
        work.enqueueUniqueWork(WORK_SYNC, ExistingWorkPolicy.APPEND_OR_REPLACE, request).await()
    }

    private suspend fun stop() {
        listOf(WORK_SYNC, WORK_WIFI, WORK_PERIODIC).forEach { work.cancelUniqueWork(it).await() }
    }

    fun setWifiOnly(enabled: Boolean) = scope.launch {
        prefs.setWifiOnly(enabled)
        if (!enabled) requestSync()
    }

    /** Downloads the cloud audio of a song (explicit request: allowed on any network). */
    fun download(songId: Long) = scope.launch { enqueueDownload(songId) }

    /** "Scarica tutto l'audio" of a band: songs only in the cloud or with newer audio there. */
    fun downloadAll(bandId: Long) = scope.launch {
        db.syncDao().songsToDownload(bandId).forEach { enqueueDownload(it.id) }
    }

    private suspend fun enqueueDownload(songId: Long) {
        val song = songs.get(songId) ?: return
        if (song.status !in setOf(SongStatus.REMOTE, SongStatus.READY, SongStatus.ERROR, SongStatus.DOWNLOADING)) return
        if (song.status != SongStatus.DOWNLOADING) songs.setStatus(songId, SongStatus.DOWNLOADING, "In attesa della rete…", 0f)
        val request = OneTimeWorkRequestBuilder<StemDownloadWorker>()
            .setInputData(workDataOf(StemDownloadWorker.KEY_SONG_ID to songId))
            .setConstraints(connected())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()
        work.enqueueUniqueWork("$WORK_DOWNLOAD$songId", ExistingWorkPolicy.KEEP, request).await()
    }

    /** Stops a download (e.g. the song is being deleted). */
    fun cancelDownload(songId: Long) = work.cancelUniqueWork("$WORK_DOWNLOAD$songId")

    private fun connected() = Constraints(requiredNetworkType = NetworkType.CONNECTED)

    companion object {
        private const val WORK_SYNC = "sync"
        private const val WORK_WIFI = "sync-wifi"
        private const val WORK_PERIODIC = "sync-periodic"
        private const val WORK_DOWNLOAD = "stems-download-"
        private const val DEBOUNCE_MS = 10_000L
    }
}
