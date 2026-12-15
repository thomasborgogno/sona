package com.bortho.sona.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.bortho.sona.analysis.ClickAligner
import com.bortho.sona.analysis.OffsetSuggestion
import com.bortho.sona.audio.codec.AudioCodec
import com.bortho.sona.domain.Stem
import com.bortho.sona.work.ProcessSongWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

@Singleton
class SonaRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    db: SonaDatabase,
    private val files: SongFiles,
    private val pcmCache: PcmCache,
    private val codec: AudioCodec,
    private val clickAligner: ClickAligner,
) {
    private val bands = db.bandDao()
    private val songs = db.songDao()
    private val sections = db.sectionDao()

    // ---- bands ----
    fun observeBands(): Flow<List<BandEntity>> = bands.observeAll()
    fun observeBand(id: Long): Flow<BandEntity?> = bands.observe(id)
    suspend fun band(id: Long) = bands.get(id)
    suspend fun createBand(band: BandEntity): Long = bands.insert(band)
    suspend fun updateBand(band: BandEntity) = bands.update(band)
    suspend fun deleteBand(band: BandEntity) {
        songs.getByBand(band.id).forEach { files.deleteSong(it.id) }
        bands.delete(band)
    }

    // ---- songs ----
    fun observeSongs(bandId: Long): Flow<List<SongEntity>> = songs.observeByBand(bandId)
    fun observeSong(id: Long): Flow<SongEntity?> = songs.observe(id)
    suspend fun song(id: Long) = songs.get(id)
    suspend fun songs(bandId: Long) = songs.getByBand(bandId)
    suspend fun updateSong(song: SongEntity) = songs.update(song)

    /** Copies the picked files into the app storage and queues them for separation and analysis. */
    suspend fun importSongs(bandId: Long, uris: List<Uri>) = withContext(Dispatchers.IO) {
        var pos = songs.maxPosition(bandId)
        for (uri in uris) {
            val name = displayName(uri) ?: "Brano"
            val id = songs.insert(SongEntity(bandId = bandId, position = ++pos, title = name.substringBeforeLast('.').trim(), status = SongStatus.QUEUED))
            val ext = name.substringAfterLast('.', "audio").lowercase().take(5)
            context.contentResolver.openInputStream(uri)!!.use { input ->
                File(files.songDir(id), "source.$ext").outputStream().use { input.copyTo(it) }
            }
            enqueueProcessing(id)
        }
    }

    /** Re-runs separation (e.g. after changing the band's engine). Uses the original file, or the stems summed back. */
    suspend fun reprocess(songId: Long) {
        songs.setStatus(songId, SongStatus.QUEUED, null, 0f)
        enqueueProcessing(songId)
    }

    private fun enqueueProcessing(songId: Long) {
        val request = OneTimeWorkRequestBuilder<ProcessSongWorker>()
            .setInputData(workDataOf(ProcessSongWorker.KEY_SONG_ID to songId))
            .addTag(ProcessSongWorker.TAG)
            .addTag(songTag(songId))
            .build()
        // One song at a time: separation is CPU/memory heavy (on-device) or limited to one job (MVSEP free tier).
        WorkManager.getInstance(context).enqueueUniqueWork(ProcessSongWorker.QUEUE, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /**
     * Cancels the processing of a song. Works in the queue are chained, so cancelling one also cancels the songs
     * queued after it: those are queued again.
     */
    suspend fun cancelProcessing(songId: Long) {
        val wm = WorkManager.getInstance(context)
        wm.cancelAllWorkByTag(songTag(songId)).result.get()
        songs.setStatus(songId, SongStatus.ERROR, "Elaborazione annullata", 0f)
        songs.getAll().filter { it.id != songId && (it.status == SongStatus.QUEUED || it.status == SongStatus.PROCESSING) }
            .sortedBy { it.status != SongStatus.PROCESSING }
            .forEach { songs.setStatus(it.id, SongStatus.QUEUED, null, 0f); enqueueProcessing(it.id) }
    }

    private fun songTag(songId: Long) = "song-$songId"

    suspend fun reorder(bandId: Long, orderedIds: List<Long>) {
        val current = songs.getByBand(bandId).associateBy { it.id }
        songs.updateAll(orderedIds.mapIndexedNotNull { i, id -> current[id]?.copy(position = i) })
    }

    suspend fun deleteSong(song: SongEntity) {
        if (song.status == SongStatus.QUEUED || song.status == SongStatus.PROCESSING) withContext(Dispatchers.IO) { cancelProcessing(song.id) }
        songs.delete(song)
        files.deleteSong(song.id)
    }

    // ---- in-ear tracks ----
    /** Imports click or counter (mono Opus). Returns an automatic offset suggestion after importing the click. */
    suspend fun importInEar(songId: Long, stem: Stem, uri: Uri): OffsetSuggestion? = withContext(Dispatchers.IO) {
        require(stem == Stem.CLICK || stem == Stem.COUNTER)
        val work = files.workDir(songId)
        val pcm = codec.decodeToPcm(uri, File(work, "${stem.fileName}.pcm"))
        val mono = if (pcm.channels == 1) pcm else downmix(pcm, File(work, "${stem.fileName}.mono.pcm"))
        val tmp = File(work, "${stem.fileName}.ogg")
        codec.encodeOpus(mono, tmp, IN_EAR_BITRATE)
        val dest = files.stem(songId, stem)
        tmp.copyTo(dest, overwrite = true)
        work.deleteRecursively()
        pcmCache.invalidate(songId, stem)
        val song = songs.get(songId) ?: return@withContext null
        // New stems version: the sync uploads the changed files.
        val now = System.currentTimeMillis()
        songs.update(if (stem == Stem.CLICK) song.copy(hasClick = true, stemsVersion = now) else song.copy(hasCounter = true, stemsVersion = now))
        if (stem == Stem.CLICK) suggestInEarOffset(songId) else null
    }

    suspend fun removeInEar(songId: Long, stem: Stem) {
        files.stem(songId, stem).delete()
        pcmCache.invalidate(songId, stem)
        val song = songs.get(songId) ?: return
        val now = System.currentTimeMillis()
        songs.update(if (stem == Stem.CLICK) song.copy(hasClick = false, stemsVersion = now) else song.copy(hasCounter = false, stemsVersion = now))
    }

    /** Aligns the click with the drums, which live in the "rest" stem. */
    suspend fun suggestInEarOffset(songId: Long): OffsetSuggestion? {
        val click = pcmCache.get(songId, Stem.CLICK) ?: return null
        val rest = pcmCache.get(songId, Stem.REST) ?: return null
        return clickAligner.suggestOffset(rest, click)
    }

    // ---- sections ----
    fun observeSections(songId: Long): Flow<List<SectionEntity>> = sections.observeBySong(songId)
    fun observeBandSections(bandId: Long): Flow<List<SectionEntity>> = sections.observeByBand(bandId)
    suspend fun sections(songId: Long) = sections.getBySong(songId)
    suspend fun bandSections(bandId: Long) = sections.getByBand(bandId)
    suspend fun updateSection(section: SectionEntity) = sections.update(section)

    /** Splits the section containing [atMs]; the new part copies name and role. */
    suspend fun splitAt(songId: Long, atMs: Long, newName: String? = null) {
        val list = sections.getBySong(songId)
        val song = songs.get(songId) ?: return
        if (list.isEmpty()) {
            sections.insert(SectionEntity(songId = songId, startMs = 0, name = "Intro"))
            if (atMs > 0) sections.insert(SectionEntity(songId = songId, startMs = atMs, name = newName ?: "Sezione"))
            return
        }
        val idx = list.indexOfLast { it.startMs <= atMs }.coerceAtLeast(0)
        val cur = list[idx]
        val end = list.endOf(idx, song.durationMs)
        if (atMs - cur.startMs < MIN_SECTION_MS || end - atMs < MIN_SECTION_MS) return
        sections.insert(cur.copy(id = 0, cloudId = newCloudId(), startMs = atMs, name = newName ?: cur.name, srsDueAt = 0, srsReps = 0, srsIntervalDays = 0f))
    }

    /** Merges a section into the previous one (the first section is merged with the next). */
    suspend fun deleteSection(section: SectionEntity) {
        val list = sections.getBySong(section.songId)
        val idx = list.indexOfFirst { it.id == section.id }
        if (list.size <= 1 || idx < 0) return
        if (idx == 0) {
            val next = list[1]
            sections.delete(next)
            sections.update(section.copy(startMs = 0))
        } else {
            sections.delete(section)
        }
    }

    /** Moves the start of a section, keeping it between its neighbours. The first section always starts at 0. */
    suspend fun moveSectionStart(section: SectionEntity, newStartMs: Long) {
        val list = sections.getBySong(section.songId)
        val idx = list.indexOfFirst { it.id == section.id }
        if (idx <= 0) return
        val song = songs.get(section.songId) ?: return
        val lo = list[idx - 1].startMs + MIN_SECTION_MS
        val hi = list.endOf(idx, song.durationMs) - MIN_SECTION_MS
        if (lo > hi) return
        sections.update(section.copy(startMs = newStartMs.coerceIn(lo, hi)))
    }

    /** Smart review rating: 0 = da rifare, 1 = incerta, 2 = sicura. Simplified SM-2. */
    suspend fun rateSection(section: SectionEntity, rating: Int) {
        val now = System.currentTimeMillis()
        val interval = when (rating) {
            0 -> 0f
            1 -> max(1f, section.srsIntervalDays * 1.2f)
            else -> if (section.srsIntervalDays < 1f) 2f else min(60f, section.srsIntervalDays * 2.5f)
        }
        val due = if (rating == 0) now else now + (interval * DAY_MS).roundToLong()
        sections.update(section.copy(mastery = rating, srsIntervalDays = interval, srsDueAt = due, srsReps = section.srsReps + 1))
    }

    private fun displayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment

    private fun downmix(pcm: com.bortho.sona.audio.PcmFile, out: File): com.bortho.sona.audio.PcmFile {
        val ch = pcm.channels
        val inBuf = ByteArray(4096 * 2 * ch)
        val outBuf = ByteArray(4096 * 2)
        out.outputStream().buffered().use { o ->
            pcm.file.inputStream().buffered().use { input ->
                while (true) {
                    var n = 0
                    while (n < inBuf.size) { val r = input.read(inBuf, n, inBuf.size - n); if (r < 0) break; n += r }
                    val frames = n / (2 * ch)
                    if (frames == 0) break
                    for (f in 0 until frames) {
                        var sum = 0
                        for (c in 0 until ch) {
                            val i = (f * ch + c) * 2
                            sum += (inBuf[i + 1].toInt() shl 8) or (inBuf[i].toInt() and 0xff)
                        }
                        val v = sum / ch
                        outBuf[2 * f] = v.toByte(); outBuf[2 * f + 1] = (v shr 8).toByte()
                    }
                    o.write(outBuf, 0, frames * 2)
                }
            }
        }
        return com.bortho.sona.audio.PcmFile(out, 1)
    }

    companion object {
        const val IN_EAR_BITRATE = 24_000
        const val MIN_SECTION_MS = 1000L
        private const val DAY_MS = 24L * 3600 * 1000
    }
}
