package com.bortho.sona.sync

import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.SongStatus
import com.bortho.sona.data.TombstoneEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** In-memory local database with the cascade of the real foreign keys (no triggers: tests set dirtiness explicitly). */
private class FakeLocal : LocalStore {
    val bands = linkedMapOf<Long, BandEntity>()
    val songs = linkedMapOf<Long, SongEntity>()
    val sections = linkedMapOf<Long, SectionEntity>()
    val tombs = linkedMapOf<String, TombstoneEntity>()
    private var nextId = 1L
    var transactions = 0

    override suspend fun <T> applying(block: suspend () -> T): T { transactions++; return block() }
    override suspend fun band(cloudId: String) = bands.values.firstOrNull { it.cloudId == cloudId }
    override suspend fun song(cloudId: String) = songs.values.firstOrNull { it.cloudId == cloudId }
    override suspend fun section(cloudId: String) = sections.values.firstOrNull { it.cloudId == cloudId }
    override suspend fun bandCloudId(localId: Long) = bands[localId]?.cloudId
    override suspend fun songCloudId(localId: Long) = songs[localId]?.cloudId
    override suspend fun tombstone(cloudId: String) = tombs[cloudId]

    override suspend fun saveBand(band: BandEntity): Long { val b = if (band.id == 0L) band.copy(id = nextId++) else band; bands[b.id] = b; return b.id }
    override suspend fun saveSong(song: SongEntity): Long { val s = if (song.id == 0L) song.copy(id = nextId++) else song; songs[s.id] = s; return s.id }
    override suspend fun saveSection(section: SectionEntity): Long { val x = if (section.id == 0L) section.copy(id = nextId++) else section; sections[x.id] = x; return x.id }

    override suspend fun deleteBand(band: BandEntity) { songs.values.filter { it.bandId == band.id }.forEach { deleteSong(it) }; bands.remove(band.id) }
    override suspend fun deleteSong(song: SongEntity) { sections.values.removeAll { it.songId == song.id }; songs.remove(song.id) }
    override suspend fun deleteSection(section: SectionEntity) { sections.remove(section.id) }
    override suspend fun dropTombstone(cloudId: String) { tombs.remove(cloudId) }

    override suspend fun dirtyBands() = bands.values.filter { it.updatedAt > it.syncedAt }
    override suspend fun dirtySongs() = songs.values.filter { it.updatedAt > it.syncedAt }
    override suspend fun dirtySections() = sections.values.filter { it.updatedAt > it.syncedAt }
    override suspend fun tombstones() = tombs.values.toList()
    override suspend fun markSynced(kind: Kind, localId: Long, updatedAt: Long) {
        when (kind) {
            Kind.BAND -> bands[localId]?.let { bands[localId] = it.copy(syncedAt = updatedAt) }
            Kind.SONG -> songs[localId]?.let { songs[localId] = it.copy(syncedAt = updatedAt) }
            Kind.SECTION -> sections[localId]?.let { sections[localId] = it.copy(syncedAt = updatedAt) }
        }
    }
    override suspend fun removeTombstone(cloudId: String, deletedAt: Long) { if (tombs[cloudId]?.deletedAt == deletedAt) tombs.remove(cloudId) }
}

/** Firestore stand-in: a server sequence number per write, paged pulls. */
private class FakeRemote(private val pageSize: Int = 2) : RemoteStore {
    data class Stored(val data: Map<String, Any?>, val seq: Long)
    val docs = Kind.entries.associateWith { linkedMapOf<String, Stored>() }
    private var seq = 0L
    val writes = mutableListOf<List<RemoteWrite>>()
    var pulls = 0

    private class Token(val afterSeq: Long) : PageToken

    fun put(kind: Kind, id: String, data: Map<String, Any?>) { docs.getValue(kind)[id] = Stored(data, ++seq) }
    fun data(kind: Kind, id: String) = docs.getValue(kind)[id]?.data

    override suspend fun pull(kind: Kind, uid: String, since: String?, page: PageToken?): PullPage {
        pulls++
        val from = maxOf(since?.toLong() ?: 0, (page as? Token)?.afterSeq ?: 0)
        val all = docs.getValue(kind).entries.filter { it.value.seq > from }.sortedBy { it.value.seq }
        val chunk = all.take(pageSize)
        val last = chunk.lastOrNull()?.value?.seq
        return PullPage(chunk.map { RemoteDoc(it.key, it.value.data) }, if (all.size > pageSize) Token(last!!) else null, last?.toString())
    }

    override suspend fun write(uid: String, writes: List<RemoteWrite>) {
        this.writes += writes
        writes.forEach { put(it.kind, it.id, it.data) }
    }
}

private class FakeWatermarks : Watermarks {
    val map = mutableMapOf<Kind, String?>()
    override suspend fun get(kind: Kind) = map[kind]
    override suspend fun set(kind: Kind, token: String?) { map[kind] = token }
}

class SyncEngineTest {
    private val local = FakeLocal()
    private val remote = FakeRemote()
    private val wm = FakeWatermarks()
    private val engine = SyncEngine(local, remote, wm)
    private val uid = "u1"

    private suspend fun localBand(cloudId: String, name: String, updatedAt: Long = 100, syncedAt: Long = 0) =
        local.saveBand(BandEntity(name = name, cloudId = cloudId, updatedAt = updatedAt, syncedAt = syncedAt))

    private suspend fun localSong(bandId: Long, cloudId: String, title: String, updatedAt: Long = 100, syncedAt: Long = 0) =
        local.saveSong(SongEntity(bandId = bandId, position = 0, title = title, cloudId = cloudId, status = SongStatus.READY, updatedAt = updatedAt, syncedAt = syncedAt))

    private fun remoteBand(id: String, name: String, updatedAt: Long, deleted: Boolean = false) =
        remote.put(Kind.BAND, id, CloudMapper.band(BandEntity(name = name, cloudId = id, updatedAt = updatedAt)) + (Fields.DELETED to deleted))

    private fun remoteSong(id: String, band: String, title: String, updatedAt: Long, deleted: Boolean = false) =
        remote.put(Kind.SONG, id, CloudMapper.song(SongEntity(bandId = 0, position = 1, title = title, cloudId = id, updatedAt = updatedAt), band) + (Fields.DELETED to deleted))

    private fun remoteSection(id: String, song: String, band: String, name: String, updatedAt: Long) =
        remote.put(Kind.SECTION, id, CloudMapper.section(SectionEntity(songId = 0, startMs = 1000, name = name, cloudId = id, updatedAt = updatedAt), song, band))

    @Test fun firstSyncPushesLocalDataWithCloudLinks() = runTest {
        val b = localBand("b1", "Band")
        val s = localSong(b, "s1", "Song")
        local.saveSection(SectionEntity(songId = s, startMs = 0, name = "Intro", cloudId = "x1", updatedAt = 100))

        engine.pull(uid)
        assertEquals(3, engine.push(uid))

        assertEquals("Band", remote.data(Kind.BAND, "b1")!!["name"])
        assertEquals("b1", remote.data(Kind.SONG, "s1")!![Fields.BAND_ID])
        assertEquals("s1", remote.data(Kind.SECTION, "x1")!![Fields.SONG_ID])
        assertEquals("b1", remote.data(Kind.SECTION, "x1")!![Fields.BAND_ID])
        assertTrue(local.dirtyBands().isEmpty() && local.dirtySongs().isEmpty() && local.dirtySections().isEmpty())
        // Nothing left: a second push writes nothing, and our own writes coming back change nothing.
        assertEquals(0, engine.push(uid))
        assertEquals(0, engine.pull(uid).applied)
    }

    @Test fun pullResolvesForeignKeysThroughCloudIdsAcrossPages() = runTest {
        remoteBand("b1", "Band", 10)
        remoteSong("s1", "b1", "Uno", 10)
        remoteSong("s2", "b1", "Due", 10)
        remoteSong("s3", "b1", "Tre", 10)
        remoteSong("orphan", "nope", "Orfano", 10)
        remoteSection("x1", "s3", "b1", "Assolo", 10)

        val result = engine.pull(uid)

        assertEquals(5, result.applied)
        assertEquals(1, result.skippedOrphans)
        val band = local.band("b1")!!
        val s3 = local.song("s3")!!
        assertEquals(band.id, s3.bandId)
        assertEquals(SongStatus.REMOTE, s3.status)
        assertEquals(s3.id, local.section("x1")!!.songId)
        assertNull(local.song("orphan"))
        // Pulled rows are clean, and watermarks saved per collection.
        assertTrue(local.dirtySongs().isEmpty())
        assertNotNull(wm.map[Kind.SONG])
        // Incremental: nothing new, nothing applied.
        assertEquals(0, engine.pull(uid).applied)
    }

    @Test fun conflictsAreLastWriteWins() = runTest {
        val b = localBand("b1", "Band", updatedAt = 50, syncedAt = 50)
        localSong(b, "s1", "Locale", updatedAt = 300, syncedAt = 50)
        localSong(b, "s2", "Locale", updatedAt = 300, syncedAt = 50)
        remoteSong("s1", "b1", "Remoto vecchio", 200)
        remoteSong("s2", "b1", "Remoto nuovo", 400)

        engine.pull(uid)
        assertEquals("Locale", local.song("s1")!!.title)
        assertEquals("Remoto nuovo", local.song("s2")!!.title)
        assertFalse(local.song("s2")!!.let { it.updatedAt > it.syncedAt })

        engine.push(uid)
        assertEquals("Locale", remote.data(Kind.SONG, "s1")!!["title"])
        assertEquals("Remoto nuovo", remote.data(Kind.SONG, "s2")!!["title"])
    }

    @Test fun cleanRowFollowsServerOrderEvenWithSkewedClock() = runTest {
        val b = localBand("b1", "Band", 50, 50)
        localSong(b, "s1", "Mio", updatedAt = 500, syncedAt = 500)
        remoteSong("s1", "b1", "Dall'altro telefono", 400)
        engine.pull(uid)
        assertEquals("Dall'altro telefono", local.song("s1")!!.title)
    }

    @Test fun tombstonesBecomeSoftDeletes() = runTest {
        remoteBand("b1", "Band", 10)
        remoteSong("s1", "b1", "Song", 10)
        remoteSong("s2", "b1", "Song", 10)
        engine.pull(uid)
        local.tombs["s1"] = TombstoneEntity("s1", Kind.SONG.key, 900, parentCloudId = "b1")
        local.tombs["s2"] = TombstoneEntity("s2", Kind.SONG.key, 900, parentCloudId = "b1", remoteFiles = 1)
        local.songs.values.removeAll { it.cloudId == "s1" || it.cloudId == "s2" }

        engine.push(uid)

        val doc = remote.data(Kind.SONG, "s1")!!
        assertEquals(true, doc[Fields.DELETED])
        assertEquals(900L, doc[Fields.UPDATED_AT])
        assertEquals("b1", doc[Fields.BAND_ID])
        assertNull(local.tombs["s1"])
        // Stems still in cloud storage: the tombstone waits for the files to be deleted.
        assertNotNull(local.tombs["s2"])
        // Our own deletion coming back is ignored.
        engine.pull(uid)
        assertNull(local.song("s1"))
    }

    @Test fun remoteDeletionCascadesLocally() = runTest {
        remoteBand("b1", "Band", 10)
        remoteSong("s1", "b1", "Song", 10)
        remoteSection("x1", "s1", "b1", "Intro", 10)
        engine.pull(uid)
        assertNotNull(local.section("x1"))

        remoteBand("b1", "Band", 20, deleted = true)
        engine.pull(uid)

        assertNull(local.band("b1"))
        assertNull(local.song("s1"))
        assertNull(local.section("x1"))
        assertTrue(local.tombs.isEmpty())
    }

    @Test fun localEditNewerThanRemoteDeletionSurvives() = runTest {
        val b = localBand("b1", "Band", 50, 50)
        localSong(b, "s1", "Modificato", updatedAt = 900, syncedAt = 50)
        remoteSong("s1", "b1", "Song", 800, deleted = true)
        engine.pull(uid)
        assertNotNull(local.song("s1"))
        engine.push(uid)
        assertEquals(false, remote.data(Kind.SONG, "s1")!![Fields.DELETED])
    }

    @Test fun deletedLocallyButChangedRemotelyLaterComesBack() = runTest {
        localBand("b1", "Band", 50, 50)
        local.tombs["s1"] = TombstoneEntity("s1", Kind.SONG.key, 100, parentCloudId = "b1")
        local.tombs["s2"] = TombstoneEntity("s2", Kind.SONG.key, 900, parentCloudId = "b1")
        remoteSong("s1", "b1", "Ripreso", 200)
        remoteSong("s2", "b1", "Vecchio", 200)

        engine.pull(uid)

        assertEquals("Ripreso", local.song("s1")!!.title)
        assertNull(local.tombs["s1"])
        assertNull(local.song("s2"))
        assertNotNull(local.tombs["s2"])
    }

    @Test fun watermarkOnlyMovesForward() = runTest {
        remoteBand("b1", "Band", 10)
        engine.pull(uid)
        val first = wm.map[Kind.BAND]
        engine.pull(uid)
        assertEquals(first, wm.map[Kind.BAND])
        remoteBand("b1", "Rinominata", 20)
        engine.pull(uid)
        assertEquals("Rinominata", local.band("b1")!!.name)
        assertTrue(wm.map[Kind.BAND]!!.toLong() > first!!.toLong())
    }
}
