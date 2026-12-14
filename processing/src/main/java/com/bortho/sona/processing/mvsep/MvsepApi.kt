package com.bortho.sona.processing.mvsep

import com.bortho.sona.domain.Stem
import com.bortho.sona.domain.StemLayout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * MVSEP API constants and response parsing (pure, unit-tested).
 *
 * Verified against https://mvsep.com/full_api and live `separation/get` responses (2026-12):
 * - create: multipart `api_token, audiofile, sep_type, add_opt1, add_opt2, output_format, is_demo`;
 *   response `{success, data:{hash, link}}` or `{success:false, data:{message}}`; HTTP 400/401 on bad params/token.
 * - output_format: 0 mp3 320, 1 wav 16, 2 flac 16, 3 m4a, 4 wav 32, 5 flac 24.
 * - get: `{success, status, data}`; status not_found/waiting/processing/distributing/merging/done/failed;
 *   waiting/distributing carry data.queue_count/current_order, distributing data.finished_chunks/all_chunks,
 *   failed data.message; done carries data.files = [{type, url, size, bytes, download}], where `download` ends
 *   with `_<stem-key>.<ext>` (e.g. `..._lrg_mt_0_lead-guitar.flac`).
 * - sep_type 31 "MVSep Guitar (guitar, other)", add_opt1 7 = BS Roformer SW (default/best).
 * - sep_type 101 "MVSep Lead/Rhythm Guitar", add_opt1 0 = two-stage (default/best); takes the full mixture and
 *   returns lead-guitar, rhythm-guitar, all-guitar, no-guitar (seen on public jobs run on full songs).
 */
object MvsepApi {
    const val OUTPUT_FLAC_16 = 2

    data class Model(val sepType: Int, val addOpt1: Int)

    fun modelFor(layout: StemLayout): Model = when (layout) {
        StemLayout.SINGLE_GUITAR -> Model(sepType = 31, addOpt1 = 7)
        StemLayout.LEAD_RHYTHM -> Model(sepType = 101, addOpt1 = 0)
    }

    /** Stem key (file-name suffix) for each stem we need. */
    fun requiredKeys(layout: StemLayout): Map<Stem, String> = when (layout) {
        StemLayout.SINGLE_GUITAR -> mapOf(Stem.GUITAR to "guitar")
        StemLayout.LEAD_RHYTHM -> mapOf(Stem.LEAD to "lead-guitar", Stem.RHYTHM to "rhythm-guitar")
    }

    sealed interface CreateResult {
        data class Created(val hash: String) : CreateResult
        data class Failed(val message: String?) : CreateResult
    }

    sealed interface Status {
        data class Waiting(val queueCount: Int?, val currentOrder: Int?) : Status
        data object Processing : Status
        data class Distributing(val finished: Int?, val all: Int?) : Status
        data object Merging : Status
        data class Done(val files: List<OutputFile>) : Status
        data class Failed(val message: String?) : Status
        data object NotFound : Status
        data class Unknown(val raw: String?) : Status
    }

    data class OutputFile(val type: String?, val url: String, val download: String?, val bytes: Long?) {
        /** Stem key from the file name (`..._lead-guitar.flac` -> `lead-guitar`), else from the type label. */
        val key: String
            get() {
                val name = (download ?: url.substringAfterLast('/').substringBefore('?'))
                val base = name.substringBeforeLast('.')
                val fromName = base.substringAfterLast('_').lowercase()
                if (fromName.isNotEmpty() && fromName != base.lowercase()) return fromName
                return type.orEmpty().trim().lowercase().replace(' ', '-')
            }
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseCreate(body: String): CreateResult {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return CreateResult.Failed(null)
        val data = root["data"] as? JsonObject
        val success = (root["success"] as? JsonPrimitive)?.booleanOrNull ?: false
        val hash = data?.str("hash")
        return if (success && !hash.isNullOrBlank()) CreateResult.Created(hash) else CreateResult.Failed(message(root))
    }

    fun parseStatus(body: String): Status {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return Status.Unknown(null)
        val data = root["data"] as? JsonObject
        return when (val status = root.str("status")) {
            "waiting" -> Status.Waiting(data?.int("queue_count"), data?.int("current_order"))
            "processing" -> Status.Processing
            "distributing" -> Status.Distributing(data?.int("finished_chunks"), data?.int("all_chunks"))
            "merging" -> Status.Merging
            "failed" -> Status.Failed(data?.str("message"))
            "not_found" -> Status.NotFound
            "done" -> Status.Done(parseFiles(data?.get("files")))
            else -> Status.Unknown(status)
        }
    }

    private fun parseFiles(e: JsonElement?): List<OutputFile> {
        val arr = when (e) {
            is JsonArray -> e.toList()
            is JsonObject -> e.values.toList() // defensive: keyed object instead of array
            else -> emptyList()
        }
        return arr.mapNotNull { f ->
            val o = f as? JsonObject ?: return@mapNotNull null
            val url = o.str("url") ?: return@mapNotNull null
            OutputFile(type = o.str("type"), url = url, download = o.str("download"), bytes = (o["bytes"] as? JsonPrimitive)?.longOrNull)
        }
    }

    /** Picks the files for [layout]; returns missing keys in the second value. */
    fun selectFiles(files: List<OutputFile>, layout: StemLayout): Pair<Map<Stem, OutputFile>, List<String>> {
        val found = mutableMapOf<Stem, OutputFile>()
        val missing = mutableListOf<String>()
        for ((stem, key) in requiredKeys(layout)) {
            val f = files.firstOrNull { it.key == key }
            if (f != null) found[stem] = f else missing += key
        }
        return found to missing
    }

    fun message(root: JsonObject): String? =
        (root["data"] as? JsonObject)?.str("message") ?: root.str("message") ?: root.str("error")

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
}
