package com.bortho.sona.sync

import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.GuitarMode
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SectionRole
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.SongStatus
import com.bortho.sona.data.TombstoneEntity
import com.bortho.sona.domain.StemLayout
import com.bortho.sona.separation.SeparationEngineType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Cloud data model (Firestore), band-centric so that a band can later be shared with the other guitarist:
 * - `bands/{bandCloudId}`, `songs/{songCloudId}` (field `bandId`), `sections/{sectionCloudId}` (`songId`, `bandId`):
 *   top-level collections; every document carries `ownerUid` and `members` (uids), so security rules and queries
 *   need no extra reads;
 * - `updatedAt`: client time of the change (last-write-wins); `serverUpdatedAt`: server time of the write, used only
 *   as the incremental pull watermark (immune to device clock skew);
 * - deletions are soft: `deleted = true` with the deletion time as `updatedAt`, so other devices see them;
 * - stems in Cloud Storage under `bands/{bandCloudId}/songs/{songCloudId}/{file}`; the song document lists them
 *   (`stemFiles`: file name → MD5) with their version (`stemsVersion`).
 * Personal practice data (roles, difficult, mastery, spaced repetition) lives on the section documents for now;
 * sharing a band will need to split it per user.
 */
enum class Kind(val key: String, val collection: String) {
    BAND("band", "bands"), SONG("song", "songs"), SECTION("section", "sections");

    companion object {
        fun of(key: String): Kind? = entries.firstOrNull { it.key == key }
    }
}

object Fields {
    const val UPDATED_AT = "updatedAt"
    const val SERVER_UPDATED_AT = "serverUpdatedAt"
    const val DELETED = "deleted"
    const val MEMBERS = "members"
    const val OWNER = "ownerUid"
    const val BAND_ID = "bandId"
    const val SONG_ID = "songId"
    const val CREATED_AT = "createdAt"
    const val STEMS_VERSION = "stemsVersion"
    const val STEM_FILES = "stemFiles"
}

/** A document as read from the cloud (without the server-managed fields). */
data class RemoteDoc(val id: String, val data: Map<String, Any?>) {
    val updatedAt: Long get() = data.long(Fields.UPDATED_AT) ?: 0
    val deleted: Boolean get() = data[Fields.DELETED] == true
    fun string(key: String): String? = data[key] as? String
}

/** A document to write (the remote store adds members, owner and server timestamp). */
data class RemoteWrite(val kind: Kind, val id: String, val data: Map<String, Any?>)

internal fun Map<String, Any?>.long(key: String): Long? = (this[key] as? Number)?.toLong()
private fun Map<String, Any?>.int(key: String): Int? = (this[key] as? Number)?.toInt()
private fun Map<String, Any?>.float(key: String): Float? = (this[key] as? Number)?.toFloat()
private fun Map<String, Any?>.double(key: String): Double? = (this[key] as? Number)?.toDouble()
private fun Map<String, Any?>.bool(key: String): Boolean? = this[key] as? Boolean
private fun Map<String, Any?>.str(key: String): String? = this[key] as? String
private inline fun <reified E : Enum<E>> Map<String, Any?>.enum(key: String): E? =
    str(key)?.let { v -> enumValues<E>().firstOrNull { it.name == v } }

/** Entity ↔ document mapping. Local-only fields (ids, processing state, local stems version) never leave the device. */
object CloudMapper {
    private val json = Json { ignoreUnknownKeys = true }

    fun band(b: BandEntity): Map<String, Any?> = mapOf(
        "name" to b.name,
        "guitarMode" to b.guitarMode.name,
        "otherGuitarist" to b.otherGuitarist,
        "defaultPauseSec" to b.defaultPauseSec,
        "separationEngine" to b.separationEngine.name,
        "countInBeats" to b.countInBeats,
        "prerollBars" to b.prerollBars,
        "postrollBars" to b.postrollBars,
        "fadeMs" to b.fadeMs,
        Fields.CREATED_AT to b.createdAt,
        Fields.UPDATED_AT to b.updatedAt,
        Fields.DELETED to false,
    )

    /** Remote band applied onto the local row (or a new one): the result is clean (syncedAt = updatedAt). */
    fun band(doc: RemoteDoc, existing: BandEntity?): BandEntity {
        val d = doc.data
        val base = existing ?: BandEntity(name = "", cloudId = doc.id)
        return base.copy(
            cloudId = doc.id,
            name = d.str("name") ?: base.name,
            guitarMode = d.enum<GuitarMode>("guitarMode") ?: base.guitarMode,
            otherGuitarist = d.str("otherGuitarist") ?: base.otherGuitarist,
            defaultPauseSec = d.int("defaultPauseSec") ?: base.defaultPauseSec,
            separationEngine = d.enum<SeparationEngineType>("separationEngine") ?: base.separationEngine,
            countInBeats = d.int("countInBeats") ?: base.countInBeats,
            prerollBars = d.int("prerollBars") ?: base.prerollBars,
            postrollBars = d.int("postrollBars") ?: base.postrollBars,
            fadeMs = d.int("fadeMs") ?: base.fadeMs,
            createdAt = d.long(Fields.CREATED_AT) ?: base.createdAt,
            updatedAt = doc.updatedAt,
            syncedAt = doc.updatedAt,
        )
    }

    fun song(s: SongEntity, bandCloudId: String): Map<String, Any?> = mapOf(
        Fields.BAND_ID to bandCloudId,
        "position" to s.position,
        "title" to s.title,
        "durationMs" to s.durationMs,
        "stemLayout" to s.stemLayout?.name,
        "bpm" to s.bpm,
        "keyName" to s.keyName,
        "beatsJson" to s.beatsJson,
        "speed" to s.speed.toDouble(),
        "pitchSemitones" to s.pitchSemitones.toDouble(),
        "transitionNote" to s.transitionNote,
        "customPauseSec" to s.customPauseSec,
        "hasClick" to s.hasClick,
        "hasCounter" to s.hasCounter,
        "inEarOffsetMs" to s.inEarOffsetMs,
        "gainRest" to s.gainRest.toDouble(),
        "gainGuitar" to s.gainGuitar.toDouble(),
        "gainLead" to s.gainLead.toDouble(),
        "gainRhythm" to s.gainRhythm.toDouble(),
        "gainClick" to s.gainClick.toDouble(),
        "gainCounter" to s.gainCounter.toDouble(),
        "metronomeOn" to s.metronomeOn,
        "metronomeGain" to s.metronomeGain.toDouble(),
        Fields.STEMS_VERSION to s.remoteStemsVersion,
        Fields.STEM_FILES to parseStemFiles(s.remoteStemFiles),
        Fields.CREATED_AT to s.createdAt,
        Fields.UPDATED_AT to s.updatedAt,
        Fields.DELETED to false,
    )

    /**
     * Remote song applied onto the local row (or a new one, which has no stems here yet: [SongStatus.REMOTE]).
     * Nullable fields are taken as they are in the document (null clears them).
     */
    fun song(doc: RemoteDoc, bandId: Long, existing: SongEntity?): SongEntity {
        val d = doc.data
        val base = existing ?: SongEntity(bandId = bandId, position = 0, title = "", cloudId = doc.id, status = SongStatus.REMOTE)
        return base.copy(
            cloudId = doc.id,
            bandId = bandId,
            position = d.int("position") ?: base.position,
            title = d.str("title") ?: base.title,
            durationMs = d.long("durationMs") ?: base.durationMs,
            stemLayout = d.enum<StemLayout>("stemLayout"),
            bpm = d.double("bpm"),
            keyName = d.str("keyName"),
            beatsJson = d.str("beatsJson"),
            speed = d.float("speed") ?: base.speed,
            pitchSemitones = d.float("pitchSemitones") ?: base.pitchSemitones,
            transitionNote = d.str("transitionNote") ?: base.transitionNote,
            customPauseSec = d.int("customPauseSec"),
            hasClick = d.bool("hasClick") ?: base.hasClick,
            hasCounter = d.bool("hasCounter") ?: base.hasCounter,
            inEarOffsetMs = d.long("inEarOffsetMs") ?: base.inEarOffsetMs,
            gainRest = d.float("gainRest") ?: base.gainRest,
            gainGuitar = d.float("gainGuitar") ?: base.gainGuitar,
            gainLead = d.float("gainLead") ?: base.gainLead,
            gainRhythm = d.float("gainRhythm") ?: base.gainRhythm,
            gainClick = d.float("gainClick") ?: base.gainClick,
            gainCounter = d.float("gainCounter") ?: base.gainCounter,
            metronomeOn = d.bool("metronomeOn") ?: base.metronomeOn,
            metronomeGain = d.float("metronomeGain") ?: base.metronomeGain,
            remoteStemsVersion = d.long(Fields.STEMS_VERSION) ?: 0,
            remoteStemFiles = stemFilesJson(d[Fields.STEM_FILES]),
            createdAt = d.long(Fields.CREATED_AT) ?: base.createdAt,
            updatedAt = doc.updatedAt,
            syncedAt = doc.updatedAt,
        )
    }

    fun section(x: SectionEntity, songCloudId: String, bandCloudId: String): Map<String, Any?> = mapOf(
        Fields.SONG_ID to songCloudId,
        Fields.BAND_ID to bandCloudId,
        "startMs" to x.startMs,
        "name" to x.name,
        "role" to x.role.name,
        "difficult" to x.difficult,
        "mastery" to x.mastery,
        "srsDueAt" to x.srsDueAt,
        "srsIntervalDays" to x.srsIntervalDays.toDouble(),
        "srsReps" to x.srsReps,
        Fields.UPDATED_AT to x.updatedAt,
        Fields.DELETED to false,
    )

    fun section(doc: RemoteDoc, songId: Long, existing: SectionEntity?): SectionEntity {
        val d = doc.data
        val base = existing ?: SectionEntity(songId = songId, startMs = 0, name = "", cloudId = doc.id)
        return base.copy(
            cloudId = doc.id,
            songId = songId,
            startMs = d.long("startMs") ?: base.startMs,
            name = d.str("name") ?: base.name,
            role = d.enum<SectionRole>("role") ?: base.role,
            difficult = d.bool("difficult") ?: base.difficult,
            mastery = d.int("mastery") ?: base.mastery,
            srsDueAt = d.long("srsDueAt") ?: base.srsDueAt,
            srsIntervalDays = d.float("srsIntervalDays") ?: base.srsIntervalDays,
            srsReps = d.int("srsReps") ?: base.srsReps,
            updatedAt = doc.updatedAt,
            syncedAt = doc.updatedAt,
        )
    }

    /** Soft delete: the document keeps only its links and the deletion. */
    fun tombstone(t: TombstoneEntity): Map<String, Any?> = buildMap {
        put(Fields.DELETED, true)
        put(Fields.UPDATED_AT, t.deletedAt)
        if (t.kind == Kind.SONG.key && t.parentCloudId != null) put(Fields.BAND_ID, t.parentCloudId)
    }

    /** Local JSON {name: md5} → map for the document. */
    fun parseStemFiles(jsonText: String?): Map<String, String> {
        if (jsonText.isNullOrBlank()) return emptyMap()
        val obj = runCatching { json.parseToJsonElement(jsonText) as? JsonObject }.getOrNull() ?: return emptyMap()
        return obj.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap()
    }

    fun stemFilesJson(files: Map<String, String>): String? =
        if (files.isEmpty()) null else JsonObject(files.toSortedMap().mapValues { JsonPrimitive(it.value) }).toString()

    private fun stemFilesJson(value: Any?): String? {
        val map = (value as? Map<*, *>)?.mapNotNull { (k, v) -> if (k is String && v is String) k to v else null }?.toMap() ?: return null
        return stemFilesJson(map)
    }
}
