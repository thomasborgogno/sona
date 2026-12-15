package com.bortho.sona.sync

import androidx.room.withTransaction
import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.PcmCache
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SonaDatabase
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.SongFiles
import com.bortho.sona.data.SyncPrefs
import com.bortho.sona.data.TombstoneEntity
import javax.inject.Inject
import javax.inject.Singleton

/** [LocalStore] over Room. Files of songs deleted by the sync are removed once the transaction has committed. */
@Singleton
class RoomLocalStore @Inject constructor(
    private val db: SonaDatabase,
    private val files: SongFiles,
    private val pcmCache: PcmCache,
) : LocalStore {
    private val dao = db.syncDao()
    private val bands = db.bandDao()
    private val songs = db.songDao()
    private val sections = db.sectionDao()
    private val filesToDelete = mutableListOf<Long>()

    override suspend fun <T> applying(block: suspend () -> T): T {
        val result = db.withTransaction {
            dao.setApplying(1)
            try { block() } finally { dao.setApplying(0) }
        }
        val ids = synchronized(filesToDelete) { filesToDelete.toList().also { filesToDelete.clear() } }
        ids.forEach { pcmCache.invalidate(it); files.deleteSong(it) }
        return result
    }

    override suspend fun band(cloudId: String) = dao.band(cloudId)
    override suspend fun song(cloudId: String) = dao.song(cloudId)
    override suspend fun section(cloudId: String) = dao.section(cloudId)
    override suspend fun bandCloudId(localId: Long) = dao.bandCloudId(localId)
    override suspend fun songCloudId(localId: Long) = dao.songCloudId(localId)
    override suspend fun tombstone(cloudId: String) = dao.tombstone(cloudId)

    override suspend fun saveBand(band: BandEntity): Long = if (band.id == 0L) bands.insert(band) else band.id.also { bands.update(band) }
    override suspend fun saveSong(song: SongEntity): Long = if (song.id == 0L) songs.insert(song) else song.id.also { songs.update(song) }
    override suspend fun saveSection(section: SectionEntity): Long =
        if (section.id == 0L) sections.insert(section) else section.id.also { sections.update(section) }

    override suspend fun deleteBand(band: BandEntity) {
        val ids = songs.getByBand(band.id).map { it.id }
        synchronized(filesToDelete) { filesToDelete += ids }
        bands.delete(band)
    }

    override suspend fun deleteSong(song: SongEntity) {
        synchronized(filesToDelete) { filesToDelete += song.id }
        songs.delete(song)
    }

    override suspend fun deleteSection(section: SectionEntity) = sections.delete(section)
    override suspend fun dropTombstone(cloudId: String) = dao.dropTombstone(cloudId)

    override suspend fun dirtyBands() = dao.dirtyBands()
    override suspend fun dirtySongs() = dao.dirtySongs()
    override suspend fun dirtySections() = dao.dirtySections()
    override suspend fun tombstones(): List<TombstoneEntity> = dao.tombstones()

    override suspend fun markSynced(kind: Kind, localId: Long, updatedAt: Long) = when (kind) {
        Kind.BAND -> dao.markBandSynced(localId, updatedAt)
        Kind.SONG -> dao.markSongSynced(localId, updatedAt)
        Kind.SECTION -> dao.markSectionSynced(localId, updatedAt)
    }

    override suspend fun removeTombstone(cloudId: String, deletedAt: Long) = dao.removeTombstone(cloudId, deletedAt)

    /**
     * The local rows are about to be synced with a different account than before: they become new to that account's
     * cloud (new cloud ids, never synced, no stems uploaded) and the old account's pending deletions are dropped.
     */
    suspend fun rebind() = applying {
        val now = System.currentTimeMillis()
        dao.rebindBands(now)
        dao.rebindSongs(now)
        dao.rebindSections(now)
        dao.clearTombstones()
    }
}

/** Pull watermarks stored in DataStore. */
class PrefsWatermarks(private val prefs: SyncPrefs) : Watermarks {
    override suspend fun get(kind: Kind) = prefs.watermark(kind.key)
    override suspend fun set(kind: Kind, token: String?) { prefs.setWatermark(kind.key, token) }
}
