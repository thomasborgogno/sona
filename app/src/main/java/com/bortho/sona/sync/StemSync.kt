package com.bortho.sona.sync

import com.bortho.sona.data.PcmCache
import com.bortho.sona.data.SonaDatabase
import com.bortho.sona.data.SongFiles
import com.bortho.sona.data.SongStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** The song has no stems in the cloud yet (not uploaded by the device that separated it). */
class NoRemoteStemsException : Exception("L'audio di questo brano non è ancora nel cloud")

/**
 * Stems (Opus files and waveform peaks) between `filesDir/songs/<id>/` and cloud storage
 * (`bands/{band}/songs/{song}/{file}`). Files are compared by MD5, so only changed files travel.
 * Uploads run in the background sync; downloads only on demand (opening the song, "Scarica tutto").
 */
@Singleton
class StemSync @Inject constructor(
    private val db: SonaDatabase,
    private val files: SongFiles,
    private val pcmCache: PcmCache,
    private val store: StemStore,
) {
    private val dao = db.syncDao()
    private val songs = db.songDao()

    /**
     * Uploads the stems that changed locally. Marks the song's cloud stems version, which makes the song dirty so
     * the next push publishes it. Throws [StorageUnavailableException] when cloud storage isn't usable.
     */
    suspend fun uploadPending(): Int = withContext(Dispatchers.IO) {
        var uploaded = 0
        for (song in dao.songsToUpload()) {
            val bandCloudId = dao.bandCloudId(song.bandId) ?: continue
            val local = files.syncedFiles(song.id)
            if (local.isEmpty()) continue
            val md5s = local.mapValues { md5(it.value) }
            val remote = CloudMapper.parseStemFiles(song.remoteStemFiles)
            for ((name, file) in local) {
                if (remote[name] != md5s[name]) store.upload(path(bandCloudId, song.cloudId, name), file, contentType(name))
            }
            for (name in remote.keys - local.keys) store.delete(path(bandCloudId, song.cloudId, name))
            // Stems replaced while uploading: leave it for the next sync.
            if (songs.get(song.id)?.stemsVersion != song.stemsVersion) continue
            dao.setRemoteStems(song.id, song.stemsVersion, CloudMapper.stemFilesJson(md5s))
            uploaded++
        }
        uploaded
    }

    /** Deletes the cloud files of deleted songs (their tombstones wait for this, see SyncEngine.push). */
    suspend fun deleteRemoteOfDeletedSongs() = withContext(Dispatchers.IO) {
        for (t in dao.tombstones()) {
            if (t.kind != Kind.SONG.key || t.remoteFiles == 0) continue
            val band = t.parentCloudId
            if (band != null) store.list("bands/$band/songs/${t.cloudId}").forEach { store.delete(it) }
            dao.removeTombstone(t.cloudId, t.deletedAt)
        }
    }

    /** Downloads the cloud stems of a song, replacing the local ones. Progress 0..1 (conflated). */
    suspend fun download(songId: Long, onProgress: suspend (Float) -> Unit) = withContext(Dispatchers.IO) {
        val song = songs.get(songId) ?: return@withContext
        val bandCloudId = dao.bandCloudId(song.bandId) ?: return@withContext
        val remote = CloudMapper.parseStemFiles(song.remoteStemFiles).filterKeys(SongFiles::isSyncedName)
        if (song.remoteStemsVersion == 0L || remote.isEmpty()) throw NoRemoteStemsException()
        val dir = files.songDir(songId)
        val local = files.syncedFiles(songId)
        val todo = remote.filter { (name, md5) -> local[name]?.let(::md5) != md5 }.entries.toList()
        coroutineScope {
            // The storage callbacks come from another thread: hand the progress over through a StateFlow.
            val progress = MutableStateFlow(0f)
            val reporter = launch { progress.collect { onProgress(it) } }
            try {
                todo.forEachIndexed { i, (name, md5) ->
                    val part = File(dir, "$name.part")
                    store.download(path(bandCloudId, song.cloudId, name), part) { f -> progress.value = (i + f) / todo.size }
                    if (md5(part) != md5) { part.delete(); error("File audio scaricato danneggiato: $name") }
                    val dest = File(dir, name)
                    if (!part.renameTo(dest)) { part.copyTo(dest, overwrite = true); part.delete() }
                    progress.value = (i + 1f) / todo.size
                }
            } finally {
                reporter.cancel()
            }
        }
        (local.keys - remote.keys).forEach { File(dir, it).delete() }
        pcmCache.invalidate(songId)
        dao.setDownloaded(songId, SongStatus.READY, null, 1f, song.remoteStemsVersion)
    }

    private fun path(band: String, song: String, name: String) = "bands/$band/songs/$song/$name"
    private fun contentType(name: String) = if (name.endsWith(".ogg")) "audio/ogg" else "application/octet-stream"

    companion object {
        fun md5(file: File): String {
            val digest = MessageDigest.getInstance("MD5")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
