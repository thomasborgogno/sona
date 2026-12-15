package com.bortho.sona.sync

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.bortho.sona.data.SonaDatabase
import com.bortho.sona.data.SongStatus
import com.bortho.sona.data.SyncPrefs
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** One sync run: account check, pull, push, stems. Serialized (sync worker and "Sincronizza ora" share it). */
@Singleton
class SyncRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val account: AccountRepository,
    private val engine: SyncEngine,
    private val local: RoomLocalStore,
    private val stems: StemSync,
    private val prefs: SyncPrefs,
) {
    enum class Outcome { DONE, SIGNED_OUT, RETRY, FAILED }

    private val mutex = Mutex()

    suspend fun run(): Outcome = mutex.withLock {
        val uid = account.uid ?: return@withLock Outcome.SIGNED_OUT
        try {
            bindAccount(uid)
            engine.pull(uid)
            engine.push(uid)
            syncStems(uid)
            prefs.setResult(System.currentTimeMillis(), null)
            Outcome.DONE
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            Log.w(TAG, "sync failed", e)
            val (message, transient) = describe(e)
            prefs.setResult(null, message)
            if (transient) Outcome.RETRY else Outcome.FAILED
        }
    }

    /** First sync with an account on this device, or a different account than last time. */
    private suspend fun bindAccount(uid: String) {
        val previous = prefs.syncedUid()
        if (previous == uid) return
        // Another account's cloud ids would be refused (and mix the two clouds): start afresh with this one.
        if (previous != null) local.rebind()
        Kind.entries.forEach { prefs.setWatermark(it.key, null) }
        prefs.setSyncedUid(uid)
    }

    private suspend fun syncStems(uid: String) {
        try {
            // Deleting is cheap: always. Uploads only when the network allows them.
            stems.deleteRemoteOfDeletedSongs()
            if (uploadsAllowed() && stems.uploadPending() > 0) engine.push(uid)
            prefs.setStorageUnavailable(false)
        } catch (e: StorageUnavailableException) {
            // Data sync goes on; stems are retried in the next syncs.
            Log.i(TAG, "cloud storage unavailable", e)
            prefs.setStorageUnavailable(true)
        }
    }

    private suspend fun uploadsAllowed(): Boolean {
        if (!prefs.current().wifiOnly) return true
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return !cm.isActiveNetworkMetered
    }

    private fun describe(e: Exception): Pair<String, Boolean> = when {
        e is TimeoutCancellationException || e is FirebaseNetworkException || e is IOException ->
            "Cloud non raggiungibile, riprovo più tardi" to true
        e is FirebaseFirestoreException -> when (e.code) {
            Code.PERMISSION_DENIED -> "Accesso negato dal cloud (regole di sicurezza)" to false
            Code.UNAUTHENTICATED -> "Sessione scaduta: esci e accedi di nuovo" to false
            Code.FAILED_PRECONDITION -> "Il cloud non è ancora pronto (indici in preparazione), riprovo più tardi" to true
            Code.UNAVAILABLE, Code.DEADLINE_EXCEEDED, Code.ABORTED, Code.INTERNAL, Code.RESOURCE_EXHAUSTED ->
                "Cloud non raggiungibile, riprovo più tardi" to true
            else -> "Sincronizzazione non riuscita (${e.code.name.lowercase()})" to false
        }
        else -> "Sincronizzazione non riuscita: ${e.message ?: e.javaClass.simpleName}" to false
    }

    companion object {
        private const val TAG = "SonaSync"
    }
}

/** Background sync (unique work, network required). */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val runner: SyncRunner,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when (runner.run()) {
        SyncRunner.Outcome.DONE, SyncRunner.Outcome.SIGNED_OUT -> Result.success()
        SyncRunner.Outcome.RETRY -> if (runAttemptCount < 5) Result.retry() else Result.failure()
        SyncRunner.Outcome.FAILED -> Result.failure()
    }
}

/** Downloads the cloud stems of one song (user request: opening the song, "Scarica tutto l'audio"). */
@HiltWorker
class StemDownloadWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val db: SonaDatabase,
    private val stems: StemSync,
    private val account: AccountRepository,
) : CoroutineWorker(context, params) {
    private val songs = db.songDao()

    override suspend fun doWork(): Result {
        val songId = inputData.getLong(KEY_SONG_ID, -1)
        val song = songs.get(songId) ?: return Result.success()
        // Back to this state if the download fails: playable old stems, or still only in the cloud.
        val fallback = if (song.stemsVersion > 0) SongStatus.READY else SongStatus.REMOTE
        if (account.uid == null) {
            songs.setStatus(songId, fallback, "Accedi per scaricare l'audio", 0f)
            return Result.success()
        }
        songs.setStatus(songId, SongStatus.DOWNLOADING, "Scaricamento audio…", 0f)
        var lastPct = -1
        return try {
            stems.download(songId) { f ->
                val pct = (f * 100).toInt()
                if (pct != lastPct) { lastPct = pct; songs.setStatus(songId, SongStatus.DOWNLOADING, "Scaricamento audio… $pct%", f) }
            }
            Result.success()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { songs.setStatus(songId, fallback, null, 0f) }
            throw e
        } catch (e: NoRemoteStemsException) {
            songs.setStatus(songId, fallback, e.message, 0f)
            Result.success()
        } catch (e: StorageUnavailableException) {
            songs.setStatus(songId, fallback, "Archivio audio cloud non disponibile", 0f)
            Result.success()
        } catch (e: Exception) {
            Log.w("SonaSync", "stem download failed", e)
            if (runAttemptCount < 3 && (e is IOException || e is FirebaseNetworkException || e.cause is IOException)) {
                songs.setStatus(songId, SongStatus.DOWNLOADING, "In attesa della rete…", 0f)
                Result.retry()
            } else {
                songs.setStatus(songId, fallback, "Download non riuscito: ${e.message ?: e.javaClass.simpleName}", 0f)
                Result.success()
            }
        }
    }

    companion object {
        const val KEY_SONG_ID = "songId"
    }
}
