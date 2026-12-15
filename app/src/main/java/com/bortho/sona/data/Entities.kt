package com.bortho.sona.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.bortho.sona.domain.StemLayout
import com.bortho.sona.separation.SeparationEngineType
import java.util.UUID

enum class GuitarMode { SINGLE, DUAL }

/**
 * Local processing state of a song (never synced). [REMOTE]: the song came from the cloud and its stems are not on
 * this device yet; [DOWNLOADING]: its stems are being downloaded.
 */
enum class SongStatus { NEW, QUEUED, PROCESSING, READY, ERROR, REMOTE, DOWNLOADING }

/** New globally unique id for the cloud (32 lowercase hex chars, like the v2→v3 migration backfill). */
fun newCloudId(): String = UUID.randomUUID().toString().replace("-", "")

/** What the guitar stems do during a section. Default: everything muted (the user plays). */
enum class SectionRole { MUTED, OTHER_SOLO, MY_SOLO, BOTH }

@Entity(tableName = "bands", indices = [Index(value = ["cloudId"], unique = true)])
data class BandEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val guitarMode: GuitarMode = GuitarMode.SINGLE,
    /** Name of the other guitarist (two-guitar bands), used in role labels. */
    val otherGuitarist: String = "",
    /** Default pause between songs in show mode, seconds. */
    val defaultPauseSec: Int = 20,
    val separationEngine: SeparationEngineType = SeparationEngineType.ON_DEVICE,
    /** Count-in beats before playback starts (0 = none). */
    val countInBeats: Int = 4,
    /** Bars played before a difficult section in focus mode. */
    val prerollBars: Int = 2,
    /** Bars played after a difficult section in focus mode, to rehearse the entry into what follows. */
    @ColumnInfo(defaultValue = "1")
    val postrollBars: Int = 1,
    /** Fade in/out between focus segments, ms. */
    val fadeMs: Int = 1500,
    val createdAt: Long = System.currentTimeMillis(),
    // ---- sync (see SyncSchema): a row is dirty when updatedAt > syncedAt ----
    /** Id of the row in the cloud (globally unique, unlike [id]). */
    @ColumnInfo(defaultValue = "")
    val cloudId: String = newCloudId(),
    /** Last local or applied remote change (ms); bumped by a trigger on local edits of synced fields. */
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = System.currentTimeMillis(),
    /** [updatedAt] of the version last pushed to or pulled from the cloud; 0 = never synced. */
    @ColumnInfo(defaultValue = "0")
    val syncedAt: Long = 0,
)

@Entity(
    tableName = "songs",
    foreignKeys = [ForeignKey(entity = BandEntity::class, parentColumns = ["id"], childColumns = ["bandId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("bandId"), Index(value = ["cloudId"], unique = true)],
)
data class SongEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bandId: Long,
    /** Order in the setlist. */
    val position: Int,
    val title: String,
    val durationMs: Long = 0,
    val status: SongStatus = SongStatus.NEW,
    val statusMessage: String? = null,
    val progress: Float = 0f,
    /** Guitar stems present after separation; null until separated. */
    val stemLayout: StemLayout? = null,
    val bpm: Double? = null,
    val keyName: String? = null,
    /** JSON list of [com.bortho.sona.analysis.Beat]. */
    val beatsJson: String? = null,
    val speed: Float = 1f,
    val pitchSemitones: Float = 0f,
    val transitionNote: String = "",
    /** Pause after this song in show mode; null = band default. */
    val customPauseSec: Int? = null,
    val hasClick: Boolean = false,
    val hasCounter: Boolean = false,
    /** Song time at which click/counter time 0 plays (both tracks move together). */
    val inEarOffsetMs: Long = 0,
    val gainRest: Float = 1f,
    val gainGuitar: Float = 1f,
    val gainLead: Float = 1f,
    val gainRhythm: Float = 1f,
    val gainClick: Float = 1f,
    val gainCounter: Float = 1f,
    val metronomeOn: Boolean = false,
    val metronomeGain: Float = 0.7f,
    val createdAt: Long = System.currentTimeMillis(),
    // ---- sync (see SyncSchema): a row is dirty when updatedAt > syncedAt ----
    /** Id of the row in the cloud (globally unique, unlike [id]). */
    @ColumnInfo(defaultValue = "")
    val cloudId: String = newCloudId(),
    /** Last local or applied remote change (ms); bumped by a trigger on local edits of synced fields. */
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = System.currentTimeMillis(),
    /** [updatedAt] of the version last pushed to or pulled from the cloud; 0 = never synced. */
    @ColumnInfo(defaultValue = "0")
    val syncedAt: Long = 0,
    /**
     * Local only: version (timestamp) of the stems on this device, bumped whenever they change (separation, in-ear
     * import/removal) or set to [remoteStemsVersion] after a download. 0 = no local stems.
     */
    @ColumnInfo(defaultValue = "0")
    val stemsVersion: Long = 0,
    /** Synced: version of the stems uploaded to cloud storage (0 = none). Upload when [stemsVersion] is newer. */
    @ColumnInfo(defaultValue = "0")
    val remoteStemsVersion: Long = 0,
    /** Synced: JSON object {file name: MD5 hex} of the files in cloud storage. */
    val remoteStemFiles: String? = null,
)

/** Sections are contiguous: a section ends where the next one starts (the last one at the song end). */
@Entity(
    tableName = "sections",
    foreignKeys = [ForeignKey(entity = SongEntity::class, parentColumns = ["id"], childColumns = ["songId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("songId"), Index(value = ["cloudId"], unique = true)],
)
data class SectionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val songId: Long,
    val startMs: Long,
    val name: String,
    val role: SectionRole = SectionRole.MUTED,
    val difficult: Boolean = false,
    /** 0 = da studiare, 1 = quasi, 2 = sicura. */
    val mastery: Int = 0,
    /** Spaced repetition state (smart review). */
    val srsDueAt: Long = 0,
    val srsIntervalDays: Float = 0f,
    val srsReps: Int = 0,
    // ---- sync (see SyncSchema): a row is dirty when updatedAt > syncedAt ----
    /** Id of the row in the cloud (globally unique, unlike [id]). */
    @ColumnInfo(defaultValue = "")
    val cloudId: String = newCloudId(),
    /** Last local or applied remote change (ms); bumped by a trigger on local edits of synced fields. */
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = System.currentTimeMillis(),
    /** [updatedAt] of the version last pushed to or pulled from the cloud; 0 = never synced. */
    @ColumnInfo(defaultValue = "0")
    val syncedAt: Long = 0,
)

/** A synced row deleted locally, still to be deleted in the cloud. Written by the delete triggers (SyncSchema). */
@Entity(tableName = "tombstones")
data class TombstoneEntity(
    @PrimaryKey val cloudId: String,
    /** "band", "song" or "section" ([com.bortho.sona.sync.Kind.key]). */
    val kind: String,
    val deletedAt: Long,
    /** Band cloud id of a deleted song (its stems live under the band in cloud storage). */
    val parentCloudId: String? = null,
    /** 1 if the song had stems in cloud storage that must be deleted too. */
    val remoteFiles: Int = 0,
)

/**
 * Single row (id 1). While the sync engine applies remote changes it sets [applying] = 1 inside its transaction,
 * so the triggers neither mark rows dirty nor write tombstones.
 */
@Entity(tableName = "sync_flag")
data class SyncFlagEntity(@PrimaryKey val id: Int = 1, val applying: Int = 0)
