package com.bortho.sona.data

import android.content.Context
import com.bortho.sona.domain.Stem
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * On-disk layout:
 * - filesDir/songs/<id>/<stem>.ogg  persistent Opus stems
 * - filesDir/songs/<id>/source.<ext> original import, deleted once the stems exist
 * - filesDir/songs/<id>/peaks.bin    waveform overview (unsigned bytes, one per [PEAK_WINDOW_MS])
 * - cacheDir/pcm/<id>/<stem>.pcm     decoded playback cache (memory-mapped by the engine)
 * - cacheDir/work/<id>/              scratch space of the processing worker
 */
@Singleton
class SongFiles @Inject constructor(@ApplicationContext private val context: Context) {
    fun songDir(songId: Long) = File(context.filesDir, "songs/$songId").apply { mkdirs() }
    fun stem(songId: Long, stem: Stem) = File(songDir(songId), "${stem.fileName}.ogg")
    fun hasStem(songId: Long, stem: Stem) = stem(songId, stem).let { it.exists() && it.length() > 0 }
    fun source(songId: Long): File? = songDir(songId).listFiles()?.firstOrNull { it.name.startsWith("source.") }
    fun peaks(songId: Long) = File(songDir(songId), "peaks.bin")

    /** Persistent files synced to the cloud (stems and waveform), by file name. Never the source or partial files. */
    fun syncedFiles(songId: Long): Map<String, File> =
        songDir(songId).listFiles().orEmpty().filter { it.isFile && it.length() > 0 && isSyncedName(it.name) }.associateBy { it.name }

    fun pcmDir(songId: Long) = File(context.cacheDir, "pcm/$songId").apply { mkdirs() }
    fun pcm(songId: Long, stem: Stem) = File(pcmDir(songId), "${stem.fileName}.pcm")
    fun workDir(songId: Long) = File(context.cacheDir, "work/$songId").apply { mkdirs() }

    fun deleteSong(songId: Long) {
        File(context.filesDir, "songs/$songId").deleteRecursively()
        File(context.cacheDir, "pcm/$songId").deleteRecursively()
        File(context.cacheDir, "work/$songId").deleteRecursively()
    }

    /** Bytes used by the persistent files of a song. */
    fun storageBytes(songId: Long): Long =
        File(context.filesDir, "songs/$songId").walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    companion object {
        const val PEAK_WINDOW_MS = 50
        private val SYNCED_NAME = Regex("^(?:[a-z]+\\.ogg|peaks\\.bin)$")

        /** Names of stems/peaks files (also guards file names coming from the cloud against path tricks). */
        fun isSyncedName(name: String) = SYNCED_NAME.matches(name)
    }
}
