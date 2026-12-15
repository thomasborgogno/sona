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

/** What is waiting for the cloud: drives the debounced sync trigger and the sync status. */
data class SyncBacklog(
    /** Dirty rows plus tombstones. */
    val dirty: Int,
    /** Latest local change (or stems change): a new value means something new to push. */
    val latest: Long,
    /** Songs whose local stems are newer than the ones in cloud storage. */
    val pendingUploads: Int,
)

@Dao
interface SyncDao {
    @Query("SELECT * FROM bands WHERE cloudId = :cloudId") suspend fun band(cloudId: String): BandEntity?
    @Query("SELECT * FROM songs WHERE cloudId = :cloudId") suspend fun song(cloudId: String): SongEntity?
    @Query("SELECT * FROM sections WHERE cloudId = :cloudId") suspend fun section(cloudId: String): SectionEntity?

    @Query("SELECT cloudId FROM bands WHERE id = :id") suspend fun bandCloudId(id: Long): String?
    @Query("SELECT cloudId FROM songs WHERE id = :id") suspend fun songCloudId(id: Long): String?

    @Query("SELECT * FROM bands WHERE updatedAt > syncedAt") suspend fun dirtyBands(): List<BandEntity>
    @Query("SELECT * FROM songs WHERE updatedAt > syncedAt") suspend fun dirtySongs(): List<SongEntity>
    @Query("SELECT * FROM sections WHERE updatedAt > syncedAt") suspend fun dirtySections(): List<SectionEntity>

    @Query("UPDATE bands SET syncedAt = :at WHERE id = :id") suspend fun markBandSynced(id: Long, at: Long)
    @Query("UPDATE songs SET syncedAt = :at WHERE id = :id") suspend fun markSongSynced(id: Long, at: Long)
    @Query("UPDATE sections SET syncedAt = :at WHERE id = :id") suspend fun markSectionSynced(id: Long, at: Long)

    @Query("SELECT * FROM tombstones ORDER BY deletedAt") suspend fun tombstones(): List<TombstoneEntity>
    @Query("SELECT * FROM tombstones WHERE cloudId = :cloudId") suspend fun tombstone(cloudId: String): TombstoneEntity?
    /** Removes a tombstone once pushed, unless it was rewritten meanwhile. */
    @Query("DELETE FROM tombstones WHERE cloudId = :cloudId AND deletedAt = :deletedAt") suspend fun removeTombstone(cloudId: String, deletedAt: Long)
    @Query("DELETE FROM tombstones WHERE cloudId = :cloudId") suspend fun dropTombstone(cloudId: String)

    @Query("UPDATE sync_flag SET applying = :applying WHERE id = 1") suspend fun setApplying(applying: Int)

    /** Songs with local stems newer than the cloud ones. */
    @Query("SELECT * FROM songs WHERE status = 'READY' AND stemsVersion > remoteStemsVersion ORDER BY bandId, position")
    suspend fun songsToUpload(): List<SongEntity>

    /** Songs whose cloud stems are newer than the local ones (or missing locally). */
    @Query("SELECT * FROM songs WHERE bandId = :bandId AND remoteStemsVersion > stemsVersion AND status IN ('READY', 'REMOTE', 'ERROR') ORDER BY position")
    suspend fun songsToDownload(bandId: Long): List<SongEntity>

    @Query("UPDATE songs SET remoteStemsVersion = :version, remoteStemFiles = :files WHERE id = :id")
    suspend fun setRemoteStems(id: Long, version: Long, files: String?)

    @Query("UPDATE songs SET status = :status, statusMessage = :message, progress = :progress, stemsVersion = :stemsVersion WHERE id = :id")
    suspend fun setDownloaded(id: Long, status: SongStatus, message: String?, progress: Float, stemsVersion: Long)

    @Query(
        """
        SELECT
          (SELECT COUNT(*) FROM bands WHERE updatedAt > syncedAt) + (SELECT COUNT(*) FROM songs WHERE updatedAt > syncedAt)
            + (SELECT COUNT(*) FROM sections WHERE updatedAt > syncedAt) + (SELECT COUNT(*) FROM tombstones) AS dirty,
          MAX(COALESCE((SELECT MAX(updatedAt) FROM bands), 0), COALESCE((SELECT MAX(updatedAt) FROM songs), 0),
            COALESCE((SELECT MAX(updatedAt) FROM sections), 0), COALESCE((SELECT MAX(deletedAt) FROM tombstones), 0),
            COALESCE((SELECT MAX(stemsVersion) FROM songs), 0)) AS latest,
          (SELECT COUNT(*) FROM songs WHERE status = 'READY' AND stemsVersion > remoteStemsVersion) AS pendingUploads
        """,
    )
    fun observeBacklog(): Flow<SyncBacklog>

    // ---- account change: the rows become new to the other account's cloud ----
    @Query("UPDATE bands SET cloudId = lower(hex(randomblob(16))), syncedAt = 0, updatedAt = MAX(updatedAt, :now)")
    suspend fun rebindBands(now: Long)
    @Query("UPDATE songs SET cloudId = lower(hex(randomblob(16))), syncedAt = 0, updatedAt = MAX(updatedAt, :now), remoteStemsVersion = 0, remoteStemFiles = NULL")
    suspend fun rebindSongs(now: Long)
    @Query("UPDATE sections SET cloudId = lower(hex(randomblob(16))), syncedAt = 0, updatedAt = MAX(updatedAt, :now)")
    suspend fun rebindSections(now: Long)
    @Query("DELETE FROM tombstones") suspend fun clearTombstones()
}
