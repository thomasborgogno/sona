package com.bortho.sona.data

import android.net.Uri
import com.bortho.sona.audio.PcmFile
import com.bortho.sona.audio.codec.AudioCodec
import com.bortho.sona.domain.Stem
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Decoded playback cache: Opus stems decoded once to PCM so the native engine can memory-map them. */
@Singleton
class PcmCache @Inject constructor(private val files: SongFiles, private val codec: AudioCodec) {
    private val mutex = Mutex()
    private val recent = ArrayDeque<Long>()

    /** Returns the PCM of a stem, decoding it if needed. Null if the song has no such stem. */
    suspend fun get(songId: Long, stem: Stem): PcmFile? = mutex.withLock {
        val ogg = files.stem(songId, stem)
        if (!ogg.exists()) return null
        touch(songId)
        val out = files.pcm(songId, stem)
        val channels = if (stem == Stem.CLICK || stem == Stem.COUNTER) 1 else 2
        if (out.exists() && out.length() > 0 && out.lastModified() >= ogg.lastModified()) return PcmFile(out, channels)
        val tmp = File(out.parentFile, out.name + ".tmp")
        val pcm = codec.decodeToPcm(Uri.fromFile(ogg), tmp, forceStereo = channels == 2)
        val finalChannels = pcm.channels
        if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
        PcmFile(out, finalChannels)
    }

    fun invalidate(songId: Long, stem: Stem? = null) {
        if (stem == null) files.pcmDir(songId).deleteRecursively() else files.pcm(songId, stem).delete()
    }

    /** Keeps the decoded cache of the most recently used songs only (each song is ~200 MB of PCM). */
    private fun touch(songId: Long) {
        recent.remove(songId)
        recent.addLast(songId)
        while (recent.size > MAX_SONGS) invalidate(recent.removeFirst())
    }

    companion object {
        private const val MAX_SONGS = 3
    }
}
