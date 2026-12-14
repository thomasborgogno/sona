package com.bortho.sona.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface BandDao {
    @Query("SELECT * FROM bands ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<BandEntity>>

    @Query("SELECT * FROM bands WHERE id = :id")
    fun observe(id: Long): Flow<BandEntity?>

    @Query("SELECT * FROM bands WHERE id = :id")
    suspend fun get(id: Long): BandEntity?

    @Insert suspend fun insert(band: BandEntity): Long
    @Update suspend fun update(band: BandEntity)
    @Delete suspend fun delete(band: BandEntity)
}

@Dao
interface SongDao {
    @Query("SELECT * FROM songs WHERE bandId = :bandId ORDER BY position")
    fun observeByBand(bandId: Long): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs WHERE bandId = :bandId ORDER BY position")
    suspend fun getByBand(bandId: Long): List<SongEntity>

    @Query("SELECT * FROM songs WHERE id = :id")
    fun observe(id: Long): Flow<SongEntity?>

    @Query("SELECT * FROM songs WHERE id = :id")
    suspend fun get(id: Long): SongEntity?

    @Query("SELECT COALESCE(MAX(position), -1) FROM songs WHERE bandId = :bandId")
    suspend fun maxPosition(bandId: Long): Int

    @Query("SELECT * FROM songs")
    suspend fun getAll(): List<SongEntity>

    @Insert suspend fun insert(song: SongEntity): Long
    @Update suspend fun update(song: SongEntity)
    @Update suspend fun updateAll(songs: List<SongEntity>)
    @Delete suspend fun delete(song: SongEntity)

    @Query("UPDATE songs SET status = :status, statusMessage = :message, progress = :progress WHERE id = :id")
    suspend fun setStatus(id: Long, status: SongStatus, message: String?, progress: Float)
}

@Dao
interface SectionDao {
    @Query("SELECT * FROM sections WHERE songId = :songId ORDER BY startMs")
    fun observeBySong(songId: Long): Flow<List<SectionEntity>>

    @Query("SELECT * FROM sections WHERE songId = :songId ORDER BY startMs")
    suspend fun getBySong(songId: Long): List<SectionEntity>

    @Query("SELECT s.* FROM sections s JOIN songs g ON s.songId = g.id WHERE g.bandId = :bandId ORDER BY g.position, s.startMs")
    suspend fun getByBand(bandId: Long): List<SectionEntity>

    @Query("SELECT s.* FROM sections s JOIN songs g ON s.songId = g.id WHERE g.bandId = :bandId ORDER BY g.position, s.startMs")
    fun observeByBand(bandId: Long): Flow<List<SectionEntity>>

    @Query("SELECT * FROM sections WHERE id = :id")
    suspend fun get(id: Long): SectionEntity?

    @Insert suspend fun insert(section: SectionEntity): Long
    @Insert suspend fun insertAll(sections: List<SectionEntity>)
    @Update suspend fun update(section: SectionEntity)
    @Delete suspend fun delete(section: SectionEntity)

    @Query("DELETE FROM sections WHERE songId = :songId")
    suspend fun deleteBySong(songId: Long)

    @Transaction
    suspend fun replaceForSong(songId: Long, sections: List<SectionEntity>) {
        deleteBySong(songId)
        insertAll(sections)
    }
}
