package com.bortho.sona.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.bortho.sona.R
import com.bortho.sona.analysis.AudioAnalyzer
import com.bortho.sona.audio.PcmFile
import com.bortho.sona.audio.codec.AudioCodec
import com.bortho.sona.data.GuitarMode
import com.bortho.sona.data.PcmCache
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SonaDatabase
import com.bortho.sona.data.SongFiles
import com.bortho.sona.data.SongStatus
import com.bortho.sona.data.computePeaks
import com.bortho.sona.data.encodeBeats
import com.bortho.sona.data.sumPcm
import com.bortho.sona.data.toWav
import com.bortho.sona.domain.Stem
import com.bortho.sona.domain.StemLayout
import com.bortho.sona.separation.SeparationEngineType
import com.bortho.sona.separation.SeparationRequest
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Processes one song: decode → analysis (tempo map, key, sections) → guitar separation → rest = mix − guitars → Opus.
 * Songs run one at a time (unique work queue). Failures mark the song ERROR and still return success, so the queue goes on.
 */
@HiltWorker
class ProcessSongWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val db: SonaDatabase,
    private val files: SongFiles,
    private val pcmCache: PcmCache,
    private val codec: AudioCodec,
    private val analyzer: AudioAnalyzer,
    private val engines: SeparationEngines,
    private val stemOps: StemOps,
) : CoroutineWorker(context, params) {

    private val songs = db.songDao()
    private val sections = db.sectionDao()

    override suspend fun doWork(): Result {
        val songId = inputData.getLong(KEY_SONG_ID, -1)
        val song = songs.get(songId) ?: return Result.success()
        val band = db.bandDao().get(song.bandId) ?: return Result.success()
        runCatching { setForeground(foregroundInfo(song.title, 0f)) }
        val work = files.workDir(songId).apply { deleteRecursively(); mkdirs() }
        var lastPct = -1
        suspend fun progress(fraction: Float, message: String) {
            val f = fraction.coerceIn(0f, 1f)
            val pct = (f * 100).toInt()
            if (pct == lastPct) return
            lastPct = pct
            songs.setStatus(songId, SongStatus.PROCESSING, message, f)
            runCatching { setForeground(foregroundInfo(song.title, f, message)) }
        }
        return try {
            progress(0f, "Decodifica…")
            val source = files.source(songId)
            val mix: PcmFile = if (source != null) {
                codec.decodeToPcm(Uri.fromFile(source), File(work, "mix.pcm"), forceStereo = true) { /* fast */ }
            } else {
                // Original already deleted: rebuild the mix from the existing stems.
                val stems = listOf(Stem.REST, Stem.GUITAR, Stem.LEAD, Stem.RHYTHM).mapNotNull { s ->
                    if (!files.hasStem(songId, s)) null
                    else codec.decodeToPcm(Uri.fromFile(files.stem(songId, s)), File(work, "${s.fileName}.in.pcm"), forceStereo = true)
                }
                if (stems.isEmpty()) error("File audio originale non trovato")
                sumPcm(stems, File(work, "mix.pcm")).also { stems.forEach { s -> s.file.delete() } }
            }
            songs.get(songId)?.let { songs.update(it.copy(durationMs = mix.durationMs)) }
            computePeaks(mix, SongFiles.PEAK_WINDOW_MS, files.peaks(songId))

            // Analysis only the first time: never overwrite sections the user already edited.
            val current = songs.get(songId)!!
            if (current.beatsJson == null || sections.getBySong(songId).isEmpty()) {
                progress(0.03f, "Analisi di tempo, tonalità e sezioni…")
                val analysis = analyzer.analyze(mix)
                songs.update(current.copy(bpm = analysis.bpm, keyName = analysis.key, beatsJson = encodeBeats(analysis.beats)))
                if (sections.getBySong(songId).isEmpty()) {
                    val detected = analysis.sections.ifEmpty { listOf(com.bortho.sona.analysis.DetectedSection(0, mix.durationMs, "Brano")) }
                    sections.insertAll(detected.mapIndexed { i, d ->
                        SectionEntity(songId = songId, startMs = if (i == 0) 0 else d.startMs, name = d.name)
                    })
                }
            }

            val layout = if (band.guitarMode == GuitarMode.DUAL && band.separationEngine == SeparationEngineType.MVSEP) StemLayout.LEAD_RHYTHM else StemLayout.SINGLE_GUITAR
            val engine = engines.get(band.separationEngine)
            progress(0.1f, "Separazione chitarre…")
            val upload = source?.let { Uri.fromFile(it) } ?: Uri.fromFile(mix.toWav(File(work, "mix.wav")))
            // Engines report from any thread: hand progress over through a conflated StateFlow.
            val sepProgress = MutableStateFlow(0f to "Separazione chitarre…")
            val result = coroutineScope {
                // Remaining time is estimated from the rate within the current phase only (download, model
                // loading and separation advance at very different speeds; mixing them made the estimate far too
                // optimistic). On-device only: MVSEP waits in a remote queue.
                var phase = ""
                var phaseStart = 0L
                var phaseFrom = 0f
                val reporter = launch {
                    sepProgress.collect { (f, msg) ->
                        val overall = 0.1f + 0.75f * f
                        val label = msg.substringBefore(" (").removeSuffix("…")
                        val now = System.currentTimeMillis()
                        if (label != phase) { phase = label; phaseStart = now; phaseFrom = f }
                        val elapsed = now - phaseStart
                        val eta = if (engine.type == SeparationEngineType.ON_DEVICE && elapsed > 15_000 && f - phaseFrom > 0.01f) {
                            // Plus the Opus encoding that follows (~1/15 of the song duration on the tablet).
                            (elapsed * (1 - f) / (f - phaseFrom)).toLong() + mix.durationMs / 15
                        } else null
                        val etaText = when {
                            eta != null -> formatEta(eta)
                            engine.type == SeparationEngineType.ON_DEVICE && label.startsWith("Separazione") -> "stima del tempo…"
                            else -> null
                        }
                        progress(overall, listOfNotNull(label, "${(overall * 100).toInt()}%", etaText).joinToString(" · "))
                    }
                }
                try {
                    engine.separate(SeparationRequest(upload, mix, layout, File(work, "sep").apply { mkdirs() })) { f, msg ->
                        sepProgress.value = f to msg
                    }
                } finally {
                    reporter.cancel()
                }
            }
            val guitars = result.stems
            check(guitars.isNotEmpty()) { "Nessuna traccia chitarra prodotta" }

            progress(0.86f, "Calcolo del resto della band…")
            val rest = stemOps.subtractToRest(mix, guitars.values.toList(), File(work, "rest.pcm"))

            progress(0.9f, "Compressione Opus…")
            val outputs = mutableMapOf(Stem.REST to rest)
            outputs.putAll(guitars)
            val encoded = outputs.map { (stem, pcm) ->
                val ogg = File(work, "${stem.fileName}.ogg")
                codec.encodeOpus(pcm, ogg, if (stem == Stem.REST) REST_BITRATE else GUITAR_BITRATE)
                stem to ogg
            }
            // Replace the stems atomically enough: remove guitar stems of the other layout, move the new ones.
            listOf(Stem.REST, Stem.GUITAR, Stem.LEAD, Stem.RHYTHM).forEach { files.stem(songId, it).delete() }
            encoded.forEach { (stem, ogg) -> ogg.copyTo(files.stem(songId, stem), overwrite = true) }
            pcmCache.invalidate(songId)
            source?.delete()

            // New stems version: the sync uploads them.
            songs.get(songId)?.let {
                songs.update(it.copy(status = SongStatus.READY, statusMessage = null, progress = 1f, stemLayout = layout, stemsVersion = System.currentTimeMillis()))
            }
            Result.success()
        } catch (e: CancellationException) {
            songs.setStatus(songId, SongStatus.ERROR, "Elaborazione interrotta", 0f)
            throw e
        } catch (e: Throwable) {
            songs.setStatus(songId, SongStatus.ERROR, e.message ?: e.javaClass.simpleName, 0f)
            Result.success()
        } finally {
            work.deleteRecursively()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("Sóna", 0f)

    private fun foregroundInfo(title: String, progress: Float, message: String = ""): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Elaborazione brani", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Elaborazione: $title")
            .setContentText(message)
            .setProgress(100, (progress * 100).toInt(), false)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
    }

    private fun formatEta(ms: Long): String {
        val sec = (ms / 1000).coerceAtLeast(1)
        return when {
            sec < 60 -> "meno di 1 min rimanente"
            sec < 90 -> "circa 1 min rimanente"
            else -> "circa ${(sec + 30) / 60} min rimanenti"
        }
    }

    companion object {
        const val KEY_SONG_ID = "songId"
        const val TAG = "process"
        const val QUEUE = "process-queue"
        private const val CHANNEL = "processing"
        private const val NOTIFICATION_ID = 1001
        const val REST_BITRATE = 64_000
        const val GUITAR_BITRATE = 48_000
    }
}
