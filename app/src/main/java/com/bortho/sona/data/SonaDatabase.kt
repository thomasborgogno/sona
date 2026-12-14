package com.bortho.sona.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(entities = [BandEntity::class, SongEntity::class, SectionEntity::class], version = 1, exportSchema = true)
@TypeConverters(Converters::class)
abstract class SonaDatabase : RoomDatabase() {
    abstract fun bandDao(): BandDao
    abstract fun songDao(): SongDao
    abstract fun sectionDao(): SectionDao
}
