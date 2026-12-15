package com.bortho.sona.sync

import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.GuitarMode
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SectionRole
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.SongStatus
import com.bortho.sona.data.SyncSchema
import com.bortho.sona.data.TombstoneEntity
import com.bortho.sona.domain.StemLayout
import com.bortho.sona.separation.SeparationEngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncLogicTest {
    private fun decide(local: Pair<Long, Long>?, tomb: Long?, remote: Long, deleted: Boolean = false) =
        SyncLogic.decide(local?.first, local?.second, tomb, remote, deleted)

    @Test fun unknownLocally() {
        assertEquals(Merge.INSERT, decide(null, null, 100))
        assertEquals(Merge.SKIP, decide(null, null, 100, deleted = true))
    }

    @Test fun localDeletionAgainstRemote() {
        // Changed remotely after the local deletion: comes back.
        assertEquals(Merge.RESURRECT, decide(null, tomb = 100, remote = 200))
        // Older remote change: the deletion wins (and is pushed).
        assertEquals(Merge.SKIP, decide(null, tomb = 300, remote = 200))
        assertEquals(Merge.SKIP, decide(null, tomb = 100, remote = 200, deleted = true))
    }

    @Test fun cleanRowTakesAnyNewRemoteVersion() {
        assertEquals(Merge.UPDATE, decide(500L to 500L, null, 600))
        // The other device's clock is behind: still newer on the server, so it wins.
        assertEquals(Merge.UPDATE, decide(500L to 500L, null, 400))
        assertEquals(Merge.DELETE_LOCAL, decide(500L to 500L, null, 400, deleted = true))
        // Our own write coming back.
        assertEquals(Merge.SKIP, decide(500L to 500L, null, 500))
    }

    @Test fun conflictIsLastWriteWins() {
        assertEquals(Merge.KEEP_LOCAL, decide(700L to 500L, null, 600))
        assertEquals(Merge.KEEP_LOCAL, decide(700L to 500L, null, 700))
        assertEquals(Merge.UPDATE, decide(700L to 500L, null, 800))
        assertEquals(Merge.DELETE_LOCAL, decide(700L to 500L, null, 800, deleted = true))
        assertEquals(Merge.KEEP_LOCAL, decide(700L to 500L, null, 600, deleted = true))
    }

    @Test fun chunksRespectCountAndSize() {
        val chunks = SyncLogic.chunk((1..10).toList(), { 100 }, maxCount = 4, maxBytes = 1000)
        assertEquals(listOf(4, 4, 2), chunks.map { it.size })
        val bySize = SyncLogic.chunk((1..5).toList(), { 400 }, maxCount = 100, maxBytes = 1000)
        assertEquals(listOf(2, 2, 1), bySize.map { it.size })
        // A single oversized item still goes alone.
        assertEquals(listOf(1, 1), SyncLogic.chunk(listOf(1, 2), { 5000 }, maxBytes = 1000).map { it.size })
    }
}

class CloudMapperTest {
    private val band = BandEntity(
        id = 3, name = "7 Hearts", guitarMode = GuitarMode.DUAL, otherGuitarist = "Nik", defaultPauseSec = 3,
        separationEngine = SeparationEngineType.MVSEP, countInBeats = 2, prerollBars = 1, postrollBars = 2, fadeMs = 900,
        createdAt = 10, cloudId = "b1", updatedAt = 1234, syncedAt = 0,
    )
    private val song = SongEntity(
        id = 7, bandId = 3, position = 2, title = "Intro", durationMs = 288_000, status = SongStatus.READY, progress = 1f,
        stemLayout = StemLayout.LEAD_RHYTHM, bpm = 139.2, keyName = "Mib maggiore", beatsJson = "[]", speed = 0.85f,
        pitchSemitones = -1.5f, transitionNote = "Cambio accordatura", customPauseSec = 30, hasClick = true, hasCounter = false,
        inEarOffsetMs = -120, gainRest = 0.8f, gainGuitar = 1.1f, gainLead = 0.3f, gainRhythm = 0.7f, gainClick = 0.5f,
        gainCounter = 0.9f, metronomeOn = true, metronomeGain = 0.6f, createdAt = 20, cloudId = "s1", updatedAt = 2000,
        stemsVersion = 77, remoteStemsVersion = 55, remoteStemFiles = """{"peaks.bin":"bb","rest.ogg":"aa"}""",
    )
    private val section = SectionEntity(
        id = 9, songId = 7, startMs = 12_345, name = "Assolo", role = SectionRole.OTHER_SOLO, difficult = true, mastery = 1,
        srsDueAt = 99, srsIntervalDays = 2.5f, srsReps = 3, cloudId = "x1", updatedAt = 3000,
    )

    @Test fun bandRoundTrip() {
        val back = CloudMapper.band(RemoteDoc("b1", CloudMapper.band(band)), existing = band.copy(name = "old"))
        assertEquals(band.copy(syncedAt = band.updatedAt), back)
    }

    @Test fun songRoundTripKeepsLocalState() {
        val doc = RemoteDoc("s1", CloudMapper.song(song, "b1"))
        assertEquals("b1", doc.data[Fields.BAND_ID])
        assertEquals(mapOf("peaks.bin" to "bb", "rest.ogg" to "aa"), doc.data[Fields.STEM_FILES])
        val back = CloudMapper.song(doc, bandId = 3, existing = song.copy(title = "x", bpm = null))
        assertEquals(song.copy(syncedAt = song.updatedAt), back)
    }

    @Test fun newSongFromCloudHasNoLocalStems() {
        val doc = RemoteDoc("s1", CloudMapper.song(song, "b1"))
        val fresh = CloudMapper.song(doc, bandId = 42, existing = null)
        assertEquals(SongStatus.REMOTE, fresh.status)
        assertEquals(0L, fresh.stemsVersion)
        assertEquals(55L, fresh.remoteStemsVersion)
        assertEquals(42L, fresh.bandId)
        assertEquals(0L, fresh.id)
        assertEquals(fresh.updatedAt, fresh.syncedAt)
    }

    @Test fun nullableFieldsAreClearedByTheDocument() {
        val doc = RemoteDoc("s1", CloudMapper.song(song.copy(bpm = null, customPauseSec = null, stemLayout = null), "b1"))
        val back = CloudMapper.song(doc, 3, song)
        assertNull(back.bpm); assertNull(back.customPauseSec); assertNull(back.stemLayout)
    }

    @Test fun sectionRoundTrip() {
        val doc = RemoteDoc("x1", CloudMapper.section(section, "s1", "b1"))
        assertEquals("s1", doc.data[Fields.SONG_ID])
        assertEquals(section.copy(syncedAt = section.updatedAt), CloudMapper.section(doc, 7, section.copy(name = "x")))
    }

    @Test fun numbersComeBackAsLongsAndDoubles() {
        // Firestore returns integers as Long and decimals as Double.
        val data = CloudMapper.section(section, "s1", "b1").mapValues { (_, v) -> if (v is Int) v.toLong() else v }
        assertEquals(section.copy(syncedAt = 3000), CloudMapper.section(RemoteDoc("x1", data), 7, null).copy(id = 9))
    }

    @Test fun tombstoneDocuments() {
        val t = CloudMapper.tombstone(TombstoneEntity("s1", "song", 500, parentCloudId = "b1", remoteFiles = 1))
        assertEquals(mapOf(Fields.DELETED to true, Fields.UPDATED_AT to 500L, Fields.BAND_ID to "b1"), t)
        assertTrue(RemoteDoc("s1", t).deleted)
    }

    @Test fun stemFilesJson() {
        assertEquals(emptyMap<String, String>(), CloudMapper.parseStemFiles(null))
        assertEquals(emptyMap<String, String>(), CloudMapper.parseStemFiles("not json"))
        assertNull(CloudMapper.stemFilesJson(emptyMap()))
        val json = CloudMapper.stemFilesJson(mapOf("b.ogg" to "2", "a.ogg" to "1"))
        assertEquals("""{"a.ogg":"1","b.ogg":"2"}""", json)
        assertEquals(mapOf("a.ogg" to "1", "b.ogg" to "2"), CloudMapper.parseStemFiles(json))
    }

    /** The trigger's synced columns and the cloud documents must not drift apart. */
    @Test fun syncedColumnsMatchDocuments() {
        val alias = mapOf("bandId" to Fields.BAND_ID, "songId" to Fields.SONG_ID, "remoteStemsVersion" to Fields.STEMS_VERSION, "remoteStemFiles" to Fields.STEM_FILES)
        val meta = setOf(Fields.UPDATED_AT, Fields.DELETED, Fields.CREATED_AT)
        fun check(columns: List<String>, doc: Map<String, Any?>, extraDocKeys: Set<String> = emptySet()) {
            assertEquals(columns.map { alias[it] ?: it }.toSet(), doc.keys - meta - extraDocKeys)
        }
        check(SyncSchema.BAND_COLUMNS, CloudMapper.band(band))
        check(SyncSchema.SONG_COLUMNS, CloudMapper.song(song, "b1"))
        // Sections also carry their band, for queries and rules.
        check(SyncSchema.SECTION_COLUMNS, CloudMapper.section(section, "s1", "b1"), extraDocKeys = setOf(Fields.BAND_ID))
    }
}
