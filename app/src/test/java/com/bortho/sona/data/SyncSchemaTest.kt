package com.bortho.sona.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * The v2 → v3 migration and the sync triggers on a real SQLite (JVM driver), starting from the exported Room schemas:
 * user data must survive, the migrated schema must be exactly what Room expects for v3, and the triggers must mark
 * changes and deletions as designed.
 */
class SyncSchemaTest {
    private lateinit var db: Connection
    private val now = 1_765_000_000_000L

    private fun schema(version: Int): JsonObject {
        val file = listOf("schemas", "app/schemas").map { File(it, "com.bortho.sona.data.SonaDatabase/$version.json") }.first { it.exists() }
        return Json.parseToJsonElement(file.readText()).jsonObject["database"]!!.jsonObject
    }

    /** Creates the tables and indices of an exported schema, as Room does on a fresh install. */
    private fun Connection.create(version: Int) {
        for (e in schema(version)["entities"]!!.jsonArray) {
            val o = e.jsonObject
            val table = o["tableName"]!!.jsonPrimitive.content
            exec(o["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            o["indices"]?.jsonArray?.forEach { exec(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
        }
    }

    private fun Connection.exec(sql: String) = createStatement().use { it.execute(sql) }
    private fun Connection.rows(sql: String): List<List<Any?>> = createStatement().use { st ->
        st.executeQuery(sql).use { rs ->
            val n = rs.metaData.columnCount
            buildList { while (rs.next()) add((1..n).map { rs.getObject(it) }) }
        }
    }
    private fun Connection.long(sql: String): Long = (rows(sql).single().single() as Number).toLong()

    private fun open(): Connection = DriverManager.getConnection("jdbc:sqlite::memory:").apply { exec("PRAGMA foreign_keys = ON") }

    @Before fun setUp() {
        db = open()
        db.create(2)
        // The user's data at v2: two bands, three songs (one still in error), sections.
        db.exec("INSERT INTO bands (id, name, guitarMode, otherGuitarist, defaultPauseSec, separationEngine, countInBeats, prerollBars, postrollBars, fadeMs, createdAt) VALUES (1, '7 Hearts', 'DUAL', 'Nik', 3, 'ON_DEVICE', 4, 2, 1, 1500, 1), (2, 'Altra', 'SINGLE', '', 20, 'MVSEP', 4, 2, 1, 1500, 2)")
        val songCols = "bandId, position, title, durationMs, status, progress, speed, pitchSemitones, transitionNote, hasClick, hasCounter, inEarOffsetMs, gainRest, gainGuitar, gainLead, gainRhythm, gainClick, gainCounter, metronomeOn, metronomeGain, createdAt"
        db.exec("INSERT INTO songs (id, $songCols) VALUES (10, 1, 0, 'Prova Live', 40000, 'READY', 1, 1, 0, '', 1, 0, 0, 1, 1, 1, 1, 1, 1, 0, 0.7, 1)")
        db.exec("INSERT INTO songs (id, $songCols) VALUES (11, 1, 1, 'intro', 288000, 'READY', 1, 1, 0, '', 0, 0, 0, 1, 1, 1, 1, 1, 1, 0, 0.7, 1)")
        db.exec("INSERT INTO songs (id, $songCols) VALUES (12, 2, 0, 'Rotto', 0, 'ERROR', 0, 1, 0, '', 0, 0, 0, 1, 1, 1, 1, 1, 1, 0, 0.7, 1)")
        db.exec("INSERT INTO sections (id, songId, startMs, name, role, difficult, mastery, srsDueAt, srsIntervalDays, srsReps) VALUES (100, 10, 0, 'Intro', 'MUTED', 0, 0, 0, 0, 0), (101, 10, 20000, 'Assolo', 'OTHER_SOLO', 1, 1, 5, 2.5, 3), (102, 11, 0, 'Brano', 'MUTED', 1, 0, 0, 0, 0)")
        SyncSchema.migrate2to3(now).forEach { db.exec(it) }
    }

    @After fun tearDown() = db.close()

    @Test fun migrationKeepsTheDataAndBackfillsCloudIds() {
        assertEquals(listOf(listOf(1, "7 Hearts"), listOf(2, "Altra")), db.rows("SELECT id, name FROM bands ORDER BY id"))
        assertEquals(listOf("Prova Live", "intro", "Rotto"), db.rows("SELECT title FROM songs ORDER BY id").map { it[0] })
        assertEquals(listOf(listOf(101, "Assolo", 1, 1, 5, 2.5, 3)), db.rows("SELECT id, name, difficult, mastery, srsDueAt, srsIntervalDays, srsReps FROM sections WHERE id = 101"))
        for (table in listOf("bands", "songs", "sections")) {
            val ids = db.rows("SELECT cloudId FROM $table").map { it[0] as String }
            assertTrue(ids.all { it.matches(Regex("[0-9a-f]{32}")) })
            assertEquals(ids.size, ids.toSet().size)
            // Every existing row is pending for the first push.
            assertEquals(0L, db.long("SELECT COUNT(*) FROM $table WHERE updatedAt != $now OR syncedAt != 0"))
        }
        // Existing stems are marked for upload; songs without stems aren't.
        assertEquals(listOf(listOf(10L, now), listOf(11L, now), listOf(12L, 0L)), db.rows("SELECT id, stemsVersion FROM songs ORDER BY id").map { r -> r.map { (it as Number).toLong() } })
        assertEquals(1L, db.long("SELECT applying = 0 FROM sync_flag WHERE id = 1"))
    }

    /** What Room validates when it opens the migrated database: same columns, defaults, keys and indices as v3. */
    @Test fun migratedSchemaMatchesRoomV3() {
        val fresh = open().apply { create(3) }
        fun describe(c: Connection): Map<String, List<Any>> = c.rows("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name").associate { (t) ->
            t as String to listOf(
                c.rows("PRAGMA table_info(`$t`)").map { it.drop(1) },
                c.rows("PRAGMA foreign_key_list(`$t`)").map { it.drop(2) },
                c.rows("PRAGMA index_list(`$t`)").map { listOf(it[1], it[2], c.rows("PRAGMA index_info(`${it[1]}`)").map { i -> i[2] }) }.sortedBy { it[0].toString() },
            )
        }
        assertEquals(describe(fresh), describe(db))
        fresh.close()
    }

    @Test fun triggersOnFreshInstallToo() {
        val fresh = open().apply { create(3) }
        SyncSchema.install().forEach { fresh.exec(it) }
        assertEquals(10L, fresh.long("SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'sync_%'"))
        // Idempotent (also run on every open).
        SyncSchema.install().forEach { fresh.exec(it) }
        assertEquals(10L, fresh.long("SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'sync_%'"))
        fresh.close()
    }

    private fun markAllSynced() {
        db.exec("UPDATE sync_flag SET applying = 1")
        for (t in listOf("bands", "songs", "sections")) db.exec("UPDATE $t SET syncedAt = updatedAt")
        db.exec("UPDATE sync_flag SET applying = 0")
    }

    private fun dirty(table: String, id: Int) = db.long("SELECT updatedAt > syncedAt FROM $table WHERE id = $id") == 1L

    @Test fun editsOfSyncedColumnsMarkRowsDirty() {
        markAllSynced()
        // Processing state is local: no sync.
        db.exec("UPDATE songs SET status = 'PROCESSING', progress = 0.5, statusMessage = 'x', stemsVersion = 99 WHERE id = 10")
        assertTrue(!dirty("songs", 10))
        // A Room @Update rewrites every column with the same values: nothing changed.
        db.exec("UPDATE songs SET title = title, position = position, gainRest = gainRest, cloudId = cloudId, updatedAt = updatedAt, syncedAt = syncedAt WHERE id = 10")
        assertTrue(!dirty("songs", 10))
        db.exec("UPDATE songs SET gainRest = 0.5 WHERE id = 10")
        assertTrue(dirty("songs", 10))
        db.exec("UPDATE sections SET mastery = 2 WHERE id = 101")
        assertTrue(dirty("sections", 101))
        db.exec("UPDATE bands SET name = 'Seven Hearts' WHERE id = 1")
        assertTrue(dirty("bands", 1))
        // Nullable columns too (IS NOT).
        db.exec("UPDATE songs SET customPauseSec = 10 WHERE id = 11")
        assertTrue(dirty("songs", 11))
        // An upload that records the cloud stems makes the song dirty (its document must be published).
        db.exec("UPDATE songs SET remoteStemsVersion = 5, remoteStemFiles = '{}' WHERE id = 12")
        assertTrue(dirty("songs", 12))
    }

    @Test fun staleWritesStillMarkDirty() {
        markAllSynced()
        val synced = db.long("SELECT syncedAt FROM songs WHERE id = 10")
        // A stale copy written back with old bookkeeping values and a real change.
        db.exec("UPDATE songs SET title = 'Nuovo', updatedAt = 5, syncedAt = ${synced + 1000} WHERE id = 10")
        assertTrue(dirty("songs", 10))
    }

    @Test fun syncWritesDontTrigger() {
        markAllSynced()
        db.exec("UPDATE sync_flag SET applying = 1")
        db.exec("UPDATE songs SET title = 'Dal cloud' WHERE id = 10")
        db.exec("DELETE FROM bands WHERE id = 2")
        db.exec("INSERT INTO sections (songId, startMs, name, role, difficult, mastery, srsDueAt, srsIntervalDays, srsReps, cloudId, updatedAt, syncedAt) VALUES (11, 5000, 'X', 'MUTED', 0, 0, 0, 0, 0, 'c1', 7, 7)")
        db.exec("UPDATE sync_flag SET applying = 0")
        assertTrue(!dirty("songs", 10))
        assertEquals(0L, db.long("SELECT COUNT(*) FROM tombstones"))
        assertEquals(0L, db.long("SELECT COUNT(*) FROM sections WHERE cloudId = 'c1' AND updatedAt > syncedAt"))
    }

    @Test fun localInsertsAreAlwaysDirty() {
        // Even a copy of a synced row (split section) with its bookkeeping values.
        db.exec("INSERT INTO sections (songId, startMs, name, role, difficult, mastery, srsDueAt, srsIntervalDays, srsReps, cloudId, updatedAt, syncedAt) VALUES (11, 5000, 'X', 'MUTED', 0, 0, 0, 0, 0, 'c2', 7, 99)")
        assertEquals(listOf(0L), db.rows("SELECT syncedAt FROM sections WHERE cloudId = 'c2'").map { (it[0] as Number).toLong() })
        assertTrue(db.long("SELECT updatedAt FROM sections WHERE cloudId = 'c2'") > 99)
    }

    @Test fun deletionsLeaveTombstonesIncludingCascades() {
        markAllSynced()
        // Never-synced rows need no tombstone.
        db.exec("INSERT INTO songs (bandId, position, title, durationMs, status, progress, speed, pitchSemitones, transitionNote, hasClick, hasCounter, inEarOffsetMs, gainRest, gainGuitar, gainLead, gainRhythm, gainClick, gainCounter, metronomeOn, metronomeGain, createdAt, cloudId) VALUES (1, 9, 'Nuovo', 0, 'NEW', 0, 1, 0, '', 0, 0, 0, 1, 1, 1, 1, 1, 1, 0, 0.7, 1, 'fresh')")
        db.exec("UPDATE songs SET remoteStemsVersion = 3 WHERE id = 10")
        val band = db.rows("SELECT cloudId FROM bands WHERE id = 1").single().single()

        db.exec("DELETE FROM bands WHERE id = 1")

        assertEquals(0L, db.long("SELECT COUNT(*) FROM songs WHERE bandId = 1"))
        assertEquals(0L, db.long("SELECT COUNT(*) FROM sections WHERE songId IN (10, 11)"))
        val tombs = db.rows("SELECT kind, parentCloudId, remoteFiles FROM tombstones ORDER BY kind, remoteFiles")
        assertEquals(
            listOf(listOf("band", null, 0), listOf("section", null, 0), listOf("section", null, 0), listOf("section", null, 0), listOf("song", band, 0), listOf("song", band, 1)),
            tombs,
        )
        assertEquals(0L, db.long("SELECT COUNT(*) FROM tombstones WHERE cloudId = 'fresh'"))
        assertEquals(0L, db.long("SELECT COUNT(*) FROM tombstones WHERE deletedAt < $now"))
    }

    @Test fun directSongDeletionKnowsItsBand() {
        markAllSynced()
        db.exec("DELETE FROM songs WHERE id = 11")
        val band = db.rows("SELECT cloudId FROM bands WHERE id = 1").single().single()
        assertEquals(listOf(listOf("section", null), listOf("song", band)), db.rows("SELECT kind, parentCloudId FROM tombstones ORDER BY kind"))
    }
}
