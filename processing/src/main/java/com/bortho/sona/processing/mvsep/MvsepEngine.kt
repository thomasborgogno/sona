package com.bortho.sona.processing.mvsep

import android.net.Uri
import android.util.Log
import com.bortho.sona.audio.PcmFile
import com.bortho.sona.audio.codec.AudioCodec
import com.bortho.sona.domain.Stem
import com.bortho.sona.domain.StemLayout
import com.bortho.sona.processing.codec.FlacEncoder
import com.bortho.sona.processing.net.ProgressRequestBody
import com.bortho.sona.processing.net.await
import com.bortho.sona.processing.net.streamTo
import com.bortho.sona.processing.pcm.StemMath
import com.bortho.sona.separation.SeparationEngine
import com.bortho.sona.separation.SeparationEngineType
import com.bortho.sona.separation.SeparationException
import com.bortho.sona.separation.SeparationProgress
import com.bortho.sona.separation.SeparationRequest
import com.bortho.sona.separation.SeparationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.exp
import kotlin.math.min

/**
 * Separation through the MVSEP web API (https://mvsep.com/full_api).
 *
 * - Uploads the mix as 16-bit FLAC made from request.mix (lossless, compact, and sample-aligned with mix by
 *   construction; avoids any decoder-delay mismatch with the original file).
 * - SINGLE_GUITAR: sep_type 31 (BS Roformer SW). LEAD_RHYTHM: sep_type 101 (two-stage) directly on the mix.
 * - Requests FLAC output, downloads only the needed stems, decodes them to stereo 48 kHz, checks for a constant
 *   offset against the mix (cross-correlation; corrected if consistent) and pads/trims to mix.frames.
 *
 * The API token is only sent in the multipart body of `create`; it is never logged nor put in messages.
 */
class MvsepEngine(
    okHttp: OkHttpClient,
    private val codec: AudioCodec,
    private val tokenProvider: suspend () -> String?,
    private val baseUrl: String = "https://mvsep.com",
) : SeparationEngine {
    override val type = SeparationEngineType.MVSEP

    private val http = okHttp.newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.MINUTES)
        .readTimeout(2, TimeUnit.MINUTES)
        .build()

    override fun supports(layout: StemLayout): Boolean = true

    override suspend fun separate(request: SeparationRequest, progress: SeparationProgress): SeparationResult =
        withContext(Dispatchers.IO) {
            val token = tokenProvider()?.trim()
            if (token.isNullOrEmpty()) throw SeparationException("Token API di MVSEP mancante: inseriscilo nelle impostazioni.")
            val work = request.workDir.apply { mkdirs() }
            val created = mutableListOf<File>()
            try {
                // 1. Lossless upload file.
                progress.report(0f, "Preparazione dell'audio per MVSEP…")
                val upload = File(work, "mvsep_upload.flac").also { created += it }
                FlacEncoder.encode(request.mix, upload) { p -> progress.report(0.05f * p, "Preparazione dell'audio per MVSEP…") }

                // 2. Create the job.
                val model = MvsepApi.modelFor(request.layout)
                val hash = createJob(token, upload, model, progress)
                upload.delete()

                // 3. Wait for it.
                val files = awaitDone(hash, progress)

                // 4. Download, decode, align.
                val (selected, missing) = MvsepApi.selectFiles(files, request.layout)
                if (missing.isNotEmpty()) {
                    Log.w(TAG, "Missing stems $missing in ${files.map { it.key }}")
                    throw SeparationException("MVSEP non ha restituito gli stem attesi (${missing.joinToString()}).")
                }
                val result = mutableMapOf<Stem, PcmFile>()
                val n = selected.size
                for ((i, entry) in selected.entries.withIndex()) {
                    val (stem, file) = entry
                    val base = 0.8f + 0.2f * i / n
                    val ext = file.download?.substringAfterLast('.', "flac") ?: "flac"
                    val dl = File(work, "mvsep_${stem.fileName}.$ext").also { created += it }
                    download(file.url, dl) { p -> progress.report(base + 0.1f / n * p, "Download dello stem ${label(stem)}…") }
                    progress.report(base + 0.1f / n, "Decodifica dello stem ${label(stem)}…")
                    val decoded = File(work, "mvsep_${stem.fileName}_dec.pcm").also { created += it }
                    var pcm = codec.decodeToPcm(Uri.fromFile(dl), decoded, forceStereo = true)
                    dl.delete()
                    val offset = Alignment.estimateOffset(request.mix, pcm)
                    if (offset != 0) {
                        Log.i(TAG, "Correcting MVSEP ${stem.fileName} offset of $offset frames")
                        val shifted = File(work, "mvsep_${stem.fileName}_shift.pcm").also { created += it }
                        pcm = StemMath.shift(pcm, offset.toLong(), shifted)
                        decoded.delete()
                    }
                    val out = File(work, "${stem.fileName}_mvsep.pcm")
                    StemMath.fitToFrames(pcm, request.mix.frames, out)
                    result[stem] = PcmFile(out, 2)
                }
                progress.report(1f, "Separazione completata")
                SeparationResult(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SeparationException) {
                throw e
            } catch (e: IOException) {
                throw SeparationException("Errore di rete con MVSEP: controlla la connessione e riprova.", e)
            } finally {
                created.forEach { it.delete() }
            }
        }

    private suspend fun createJob(token: String, upload: File, model: MvsepApi.Model, progress: SeparationProgress): String {
        var attempt = 0
        val startedAt = System.currentTimeMillis()
        while (true) {
            attempt++
            val fileBody = ProgressRequestBody(upload.asRequestBody("audio/flac".toMediaType())) { written, total ->
                if (total > 0) {
                    val p = written.toFloat() / total
                    progress.report(0.05f + 0.2f * p, "Caricamento su MVSEP (${(p * 100).toInt()}%)…")
                }
            }
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("api_token", token)
                .addFormDataPart("sep_type", model.sepType.toString())
                .addFormDataPart("add_opt1", model.addOpt1.toString())
                .addFormDataPart("output_format", MvsepApi.OUTPUT_FLAC_16.toString())
                .addFormDataPart("is_demo", "0")
                .addFormDataPart("audiofile", "sona_mix.flac", fileBody)
                .build()
            val req = Request.Builder().url("$baseUrl/api/separation/create").post(body).build()
            val (code, text) = http.newCall(req).await().use { it.code to it.body.string() }
            val parsed = MvsepApi.parseCreate(text)
            if (parsed is MvsepApi.CreateResult.Created) return parsed.hash
            val msg = (parsed as MvsepApi.CreateResult.Failed).message?.replace(token, "***")
            Log.w(TAG, "create failed: HTTP $code, message=$msg")
            val lower = msg.orEmpty().lowercase()
            when {
                code == 401 || "token" in lower && ("invalid" in lower || "unknown" in lower || "wrong" in lower) ->
                    throw SeparationException("Token API di MVSEP non valido: controllalo nelle impostazioni.")
                "credit" in lower || "balance" in lower || "quota" in lower || "limit" in lower && "concurr" !in lower ->
                    throw SeparationException("Limite o crediti MVSEP esauriti${msg?.let { ": $it" } ?: "."}")
                (code == 429 || code >= 500 || isBusyMessage(lower)) && System.currentTimeMillis() - startedAt < BUSY_RETRY_MS -> {
                    progress.report(0.25f, "MVSEP è occupato (un'altra separazione in corso?): nuovo tentativo a breve…")
                    delay(min(60_000L, 10_000L * attempt))
                }
                else -> throw SeparationException(
                    "MVSEP ha rifiutato la richiesta" + (msg?.let { ": $it" } ?: " (HTTP $code)."),
                )
            }
        }
    }

    private fun isBusyMessage(m: String) =
        listOf("already", "in progress", "another", "concurrent", "wait", "queue", "too many").any { it in m }

    private suspend fun awaitDone(hash: String, progress: SeparationProgress): List<MvsepApi.OutputFile> {
        val url = "$baseUrl/api/separation/get".toHttpUrl().newBuilder().addQueryParameter("hash", hash).build()
        val start = System.currentTimeMillis()
        var processingSince = 0L
        var interval = 5_000L
        var networkFailures = 0
        while (true) {
            if (System.currentTimeMillis() - start > MAX_WAIT_MS) {
                throw SeparationException("MVSEP non ha completato la separazione entro ${MAX_WAIT_MS / 3_600_000} ore.")
            }
            val status = try {
                val text = http.newCall(Request.Builder().url(url).build()).await().use { resp ->
                    if (resp.code >= 500 || resp.code == 429) throw IOException("HTTP ${resp.code}")
                    resp.body.string()
                }
                networkFailures = 0
                MvsepApi.parseStatus(text)
            } catch (e: IOException) {
                if (++networkFailures > 10) throw e
                Log.w(TAG, "poll failed ($networkFailures): ${e.message}")
                null
            }
            when (status) {
                is MvsepApi.Status.Done -> return status.files
                is MvsepApi.Status.Failed ->
                    throw SeparationException("La separazione su MVSEP non è riuscita${status.message?.let { ": $it" } ?: "."}")
                MvsepApi.Status.NotFound -> throw SeparationException("MVSEP non trova più il lavoro (scaduto o rimosso).")
                is MvsepApi.Status.Waiting -> {
                    val pos = if (status.currentOrder != null && status.queueCount != null) " (posizione ${status.currentOrder} di ${status.queueCount})" else ""
                    progress.report(0.25f, "In coda su MVSEP$pos…")
                }
                MvsepApi.Status.Processing, MvsepApi.Status.Merging, is MvsepApi.Status.Distributing -> {
                    if (processingSince == 0L) processingSince = System.currentTimeMillis()
                    val t = (System.currentTimeMillis() - processingSince) / 1000.0
                    val p = 0.3f + 0.45f * (1 - exp(-t / 240.0)).toFloat()
                    val msg = when (status) {
                        is MvsepApi.Status.Distributing ->
                            if (status.all != null && status.finished != null) "Elaborazione su MVSEP (${status.finished} di ${status.all} parti)…"
                            else "Elaborazione su MVSEP…"
                        MvsepApi.Status.Merging -> "MVSEP sta unendo le parti…"
                        else -> "Separazione su MVSEP in corso…"
                    }
                    progress.report(p, msg)
                }
                is MvsepApi.Status.Unknown, null -> Unit
            }
            delay(interval)
            interval = min(MAX_POLL_MS, (interval * 1.5).toLong())
        }
    }

    private suspend fun download(url: String, out: File, onProgress: (Float) -> Unit) {
        var attempt = 0
        while (true) {
            attempt++
            try {
                http.newCall(Request.Builder().url(url).build()).await().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    resp.body.streamTo(out) { read, total -> if (total > 0) onProgress(read.toFloat() / total) }
                }
                return
            } catch (e: IOException) {
                if (attempt >= 3) throw e
                delay(5_000L * attempt)
            }
        }
    }

    private fun label(stem: Stem) = when (stem) {
        Stem.GUITAR -> "chitarra"
        Stem.LEAD -> "chitarra solista"
        Stem.RHYTHM -> "chitarra ritmica"
        else -> stem.fileName
    }

    companion object {
        private const val TAG = "MvsepEngine"
        private const val MAX_WAIT_MS = 3L * 3_600_000L
        private const val MAX_POLL_MS = 30_000L
        private const val BUSY_RETRY_MS = 30L * 60_000L
    }
}
