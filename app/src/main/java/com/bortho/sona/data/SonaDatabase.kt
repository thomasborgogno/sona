package com.bortho.sona.data

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [BandEntity::class, SongEntity::class, SectionEntity::class],
    version = 2,
    exportSchema = true,
    // v2: bands.postrollBars
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
@TypeConverters(Converters::class)
abstract class SonaDatabase : RoomDatabase() {
    abstract fun bandDao(): BandDao
    abstract fun songDao(): SongDao
    abstract fun sectionDao(): SectionDao
}
