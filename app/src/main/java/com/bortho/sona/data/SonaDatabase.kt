package com.bortho.sona.data

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [BandEntity::class, SongEntity::class, SectionEntity::class, TombstoneEntity::class, SyncFlagEntity::class],
    version = 3,
    exportSchema = true,
    // v2: bands.postrollBars
    // v3: cloud sync (cloud ids, updatedAt/syncedAt, song stem versions, tombstones, sync flag; see SyncSchema)
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
@TypeConverters(Converters::class)
abstract class SonaDatabase : RoomDatabase() {
    abstract fun bandDao(): BandDao
    abstract fun songDao(): SongDao
    abstract fun sectionDao(): SectionDao
    abstract fun syncDao(): SyncDao

    companion object {
        /** Keeps every existing row (and marks it for the first push). */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                SyncSchema.migrate2to3(System.currentTimeMillis()).forEach(db::execSQL)
            }
        }

        /** Sync triggers on fresh installs, and re-installed on every open (idempotent, cheap). */
        val CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                SyncSchema.install().forEach(db::execSQL)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                SyncSchema.install().forEach(db::execSQL)
            }
        }
    }
}
