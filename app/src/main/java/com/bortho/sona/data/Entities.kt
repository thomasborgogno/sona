package com.bortho.sona.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.bortho.sona.domain.StemLayout
import com.bortho.sona.separation.SeparationEngineType

enum class GuitarMode { SINGLE, DUAL }

enum class SongStatus { NEW, QUEUED, PROCESSING, READY, ERROR }

/** What the guitar stems do during a section. Default: everything muted (the user plays). */
enum class SectionRole { MUTED, OTHER_SOLO, MY_SOLO, BOTH }

@Entity(tableName = "bands")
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
)

@Entity(
    tableName = "songs",
    foreignKeys = [ForeignKey(entity = BandEntity::class, parentColumns = ["id"], childColumns = ["bandId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("bandId")],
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
)

/** Sections are contiguous: a section ends where the next one starts (the last one at the song end). */
@Entity(
    tableName = "sections",
    foreignKeys = [ForeignKey(entity = SongEntity::class, parentColumns = ["id"], childColumns = ["songId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("songId")],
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
)
