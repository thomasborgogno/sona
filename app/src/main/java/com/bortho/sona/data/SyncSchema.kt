package com.bortho.sona.data

/**
 * SQL side of the sync bookkeeping, kept free of Android types so it can be tested on a JVM SQLite.
 *
 * - Every band/song/section has a `cloudId`, an `updatedAt` and a `syncedAt`: a row is dirty when updatedAt > syncedAt.
 * - Triggers keep this up to date without touching the app's write paths:
 *   - a local UPDATE that changes a synced column bumps `updatedAt` (local-only columns such as a song's processing
 *     status or progress don't);
 *   - a local INSERT is always dirty (`syncedAt` = 0), even when the row was copied from another one;
 *   - a local DELETE of a row that reached the cloud writes a tombstone, FK cascades included (a band's songs get
 *     their tombstone, with the band's cloud id, before the cascade runs).
 * - The sync engine writes remote values inside a transaction with `sync_flag.applying` = 1: the triggers skip those.
 */
object SyncSchema {
    /** Synced columns: a change to one of these is a change to push. */
    val BAND_COLUMNS = listOf(
        "name", "guitarMode", "otherGuitarist", "defaultPauseSec", "separationEngine", "countInBeats", "prerollBars",
        "postrollBars", "fadeMs",
    )
    val SONG_COLUMNS = listOf(
        "bandId", "position", "title", "durationMs", "stemLayout", "bpm", "keyName", "beatsJson", "speed", "pitchSemitones",
        "transitionNote", "customPauseSec", "hasClick", "hasCounter", "inEarOffsetMs", "gainRest", "gainGuitar", "gainLead",
        "gainRhythm", "gainClick", "gainCounter", "metronomeOn", "metronomeGain", "remoteStemsVersion", "remoteStemFiles",
    )
    val SECTION_COLUMNS = listOf("songId", "startMs", "name", "role", "difficult", "mastery", "srsDueAt", "srsIntervalDays", "srsReps")

    /** Current time in ms, in SQL. */
    private const val NOW = "CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER)"
    /** True unless the sync engine is applying remote changes. */
    private const val LOCAL = "COALESCE((SELECT applying FROM sync_flag WHERE id = 1), 0) = 0"
    /** New cloud id in SQL (same format as [newCloudId]). */
    const val NEW_CLOUD_ID = "lower(hex(randomblob(16)))"

    const val CREATE_TOMBSTONES =
        "CREATE TABLE IF NOT EXISTS `tombstones` (`cloudId` TEXT NOT NULL, `kind` TEXT NOT NULL, `deletedAt` INTEGER NOT NULL, " +
            "`parentCloudId` TEXT, `remoteFiles` INTEGER NOT NULL, PRIMARY KEY(`cloudId`))"
    const val CREATE_SYNC_FLAG = "CREATE TABLE IF NOT EXISTS `sync_flag` (`id` INTEGER NOT NULL, `applying` INTEGER NOT NULL, PRIMARY KEY(`id`))"

    private val TRIGGERS = listOf(
        "sync_bands_insert", "sync_bands_update", "sync_bands_before_delete", "sync_bands_delete",
        "sync_songs_insert", "sync_songs_update", "sync_songs_delete",
        "sync_sections_insert", "sync_sections_update", "sync_sections_delete",
    )

    /**
     * v2 → v3: sync columns with backfilled cloud ids; existing rows are marked changed now, so the first sync
     * pushes them; existing stems are marked for upload. Then the tables and triggers of [install].
     */
    fun migrate2to3(nowMs: Long): List<String> = buildList {
        for (table in listOf("bands", "songs", "sections")) {
            add("ALTER TABLE `$table` ADD COLUMN `cloudId` TEXT NOT NULL DEFAULT ''")
            add("ALTER TABLE `$table` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0")
            add("ALTER TABLE `$table` ADD COLUMN `syncedAt` INTEGER NOT NULL DEFAULT 0")
        }
        add("ALTER TABLE `songs` ADD COLUMN `stemsVersion` INTEGER NOT NULL DEFAULT 0")
        add("ALTER TABLE `songs` ADD COLUMN `remoteStemsVersion` INTEGER NOT NULL DEFAULT 0")
        add("ALTER TABLE `songs` ADD COLUMN `remoteStemFiles` TEXT")
        add("UPDATE `bands` SET cloudId = $NEW_CLOUD_ID, updatedAt = $nowMs")
        add("UPDATE `songs` SET cloudId = $NEW_CLOUD_ID, updatedAt = $nowMs, stemsVersion = CASE WHEN status = 'READY' THEN $nowMs ELSE 0 END")
        add("UPDATE `sections` SET cloudId = $NEW_CLOUD_ID, updatedAt = $nowMs")
        add("CREATE UNIQUE INDEX IF NOT EXISTS `index_bands_cloudId` ON `bands` (`cloudId`)")
        add("CREATE UNIQUE INDEX IF NOT EXISTS `index_songs_cloudId` ON `songs` (`cloudId`)")
        add("CREATE UNIQUE INDEX IF NOT EXISTS `index_sections_cloudId` ON `sections` (`cloudId`)")
        add(CREATE_TOMBSTONES)
        add(CREATE_SYNC_FLAG)
        addAll(install())
    }

    /** Flag row and triggers; idempotent (run on create, in the migration and on every open). */
    fun install(): List<String> = buildList {
        add("INSERT OR IGNORE INTO sync_flag (id, applying) VALUES (1, 0)")
        // A crash can't leave the flag set (it's only set inside a transaction), but be safe.
        add("UPDATE sync_flag SET applying = 0 WHERE id = 1")
        TRIGGERS.forEach { add("DROP TRIGGER IF EXISTS $it") }
        addAll(tableTriggers("bands", BAND_COLUMNS, "band", deleteExtra = null))
        addAll(tableTriggers("songs", SONG_COLUMNS, "song", deleteExtra = "(SELECT cloudId FROM bands WHERE id = OLD.bandId), OLD.remoteStemsVersion > 0"))
        addAll(tableTriggers("sections", SECTION_COLUMNS, "section", deleteExtra = null))
        // Before the band row and its cascade disappear: tombstones of its songs, with the band's cloud id.
        add(
            """
            CREATE TRIGGER sync_bands_before_delete BEFORE DELETE ON bands WHEN $LOCAL
            BEGIN
              INSERT OR IGNORE INTO tombstones (cloudId, kind, deletedAt, parentCloudId, remoteFiles)
                SELECT cloudId, 'song', $NOW, OLD.cloudId, remoteStemsVersion > 0 FROM songs
                WHERE bandId = OLD.id AND (syncedAt > 0 OR remoteStemsVersion > 0);
            END
            """.trimIndent(),
        )
    }

    private fun tableTriggers(table: String, columns: List<String>, kind: String, deleteExtra: String?): List<String> {
        val changed = columns.joinToString(" OR ") { "NEW.`$it` IS NOT OLD.`$it`" }
        val synced = if (kind == "song") "(OLD.syncedAt > 0 OR OLD.remoteStemsVersion > 0)" else "OLD.syncedAt > 0"
        return listOf(
            """
            CREATE TRIGGER sync_${table}_insert AFTER INSERT ON $table WHEN $LOCAL
            BEGIN
              UPDATE $table SET updatedAt = MAX($NOW, NEW.updatedAt), syncedAt = 0 WHERE id = NEW.id;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER sync_${table}_update AFTER UPDATE ON $table WHEN $LOCAL AND ($changed)
            BEGIN
              UPDATE $table SET updatedAt = MAX($NOW, OLD.updatedAt + 1, NEW.syncedAt + 1) WHERE id = NEW.id;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER sync_${table}_delete AFTER DELETE ON $table WHEN $LOCAL AND $synced
            BEGIN
              INSERT OR IGNORE INTO tombstones (cloudId, kind, deletedAt, parentCloudId, remoteFiles)
                VALUES (OLD.cloudId, '$kind', $NOW, ${deleteExtra ?: "NULL, 0"});
            END
            """.trimIndent(),
        )
    }
}
