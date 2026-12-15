package com.bortho.sona.sync

import com.bortho.sona.data.BandEntity
import com.bortho.sona.data.SectionEntity
import com.bortho.sona.data.SongEntity
import com.bortho.sona.data.TombstoneEntity

/** What to do with a pulled document. */
enum class Merge {
    /** Unknown locally: insert it. */
    INSERT,
    /** Overwrite the local row with the remote values. */
    UPDATE,
    /** Deleted remotely: delete the local row (and what cascades from it). */
    DELETE_LOCAL,
    /** Deleted locally, but changed remotely after that: bring it back (and forget the tombstone). */
    RESURRECT,
    /** The local change is newer: keep it, it will be pushed. */
    KEEP_LOCAL,
    /** Nothing to do (already applied, our own write coming back, deleted on both sides...). */
    SKIP,
}

/**
 * Last-write-wins per document. A local row that is not dirty takes any remote change (the pull only returns
 * documents written after the previous pull, so they are newer, whatever the other device's clock says); a dirty
 * row (or a local deletion) is compared by `updatedAt` with the remote one.
 */
object SyncLogic {
    fun decide(localUpdatedAt: Long?, localSyncedAt: Long?, tombstoneAt: Long?, remoteUpdatedAt: Long, remoteDeleted: Boolean): Merge {
        if (localUpdatedAt == null || localSyncedAt == null) {
            if (tombstoneAt != null) return if (!remoteDeleted && remoteUpdatedAt > tombstoneAt) Merge.RESURRECT else Merge.SKIP
            return if (remoteDeleted) Merge.SKIP else Merge.INSERT
        }
        val dirty = localUpdatedAt > localSyncedAt
        if (!dirty) {
            if (remoteDeleted) return Merge.DELETE_LOCAL
            return if (remoteUpdatedAt == localSyncedAt) Merge.SKIP else Merge.UPDATE
        }
        if (remoteUpdatedAt <= localUpdatedAt) return Merge.KEEP_LOCAL
        return if (remoteDeleted) Merge.DELETE_LOCAL else Merge.UPDATE
    }

    /** Splits writes into batches within the Firestore limits (500 writes, ~10 MiB per request). */
    fun <T> chunk(items: List<T>, size: (T) -> Int, maxCount: Int = 400, maxBytes: Int = 4_000_000): List<List<T>> {
        val out = mutableListOf<List<T>>()
        var cur = mutableListOf<T>()
        var bytes = 0
        for (item in items) {
            val s = size(item)
            if (cur.isNotEmpty() && (cur.size >= maxCount || bytes + s > maxBytes)) { out += cur; cur = mutableListOf(); bytes = 0 }
            cur += item
            bytes += s
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    /** Rough serialized size of a document, for [chunk]. */
    fun estimateSize(data: Map<String, Any?>): Int = data.entries.sumOf { (k, v) ->
        k.length + when (v) {
            is String -> v.length
            is Map<*, *> -> v.entries.sumOf { (a, b) -> a.toString().length + b.toString().length }
            else -> 8
        }
    } + 64
}

/** Opaque position inside a pull (e.g. the last document read). */
interface PageToken

/** [next] null = last page. [watermark] = position to resume from in the next sync (opaque). */
class PullPage(val docs: List<RemoteDoc>, val next: PageToken?, val watermark: String?)

/** The cloud document store (Firestore in the app, a fake in tests). */
interface RemoteStore {
    /** Documents of [kind] visible to [uid] written after [since] (all if null), in write order, one page at a time. */
    suspend fun pull(kind: Kind, uid: String, since: String?, page: PageToken?): PullPage

    /** Writes the documents atomically, adding members/owner for [uid] and the server timestamp. */
    suspend fun write(uid: String, writes: List<RemoteWrite>)
}

/** The local database as seen by the sync engine (Room in the app, a fake in tests). */
interface LocalStore {
    /** Runs [block] in a transaction during which local triggers are off (remote values are written as they are). */
    suspend fun <T> applying(block: suspend () -> T): T

    suspend fun band(cloudId: String): BandEntity?
    suspend fun song(cloudId: String): SongEntity?
    suspend fun section(cloudId: String): SectionEntity?
    suspend fun bandCloudId(localId: Long): String?
    suspend fun songCloudId(localId: Long): String?
    suspend fun tombstone(cloudId: String): TombstoneEntity?

    /** Inserts (id 0) or updates; returns the local id. */
    suspend fun saveBand(band: BandEntity): Long
    suspend fun saveSong(song: SongEntity): Long
    suspend fun saveSection(section: SectionEntity): Long

    /** Deletes the row; children cascade. Song files are removed by the implementation. */
    suspend fun deleteBand(band: BandEntity)
    suspend fun deleteSong(song: SongEntity)
    suspend fun deleteSection(section: SectionEntity)
    suspend fun dropTombstone(cloudId: String)

    suspend fun dirtyBands(): List<BandEntity>
    suspend fun dirtySongs(): List<SongEntity>
    suspend fun dirtySections(): List<SectionEntity>
    suspend fun tombstones(): List<TombstoneEntity>
    suspend fun markSynced(kind: Kind, localId: Long, updatedAt: Long)
    suspend fun removeTombstone(cloudId: String, deletedAt: Long)
}

/** Pull watermarks per collection. */
interface Watermarks {
    suspend fun get(kind: Kind): String?
    suspend fun set(kind: Kind, token: String?)
}

data class PullResult(val applied: Int, val skippedOrphans: Int)

/**
 * Offline-first sync of bands, songs and sections: pull (incremental, bands before songs before sections so that
 * foreign keys resolve through cloud ids), then push of dirty rows and tombstones. Stems are handled separately
 * (see StemSync).
 */
class SyncEngine(private val local: LocalStore, private val remote: RemoteStore, private val watermarks: Watermarks) {

    suspend fun pull(uid: String): PullResult {
        var applied = 0
        var orphans = 0
        for (kind in listOf(Kind.BAND, Kind.SONG, Kind.SECTION)) {
            val since = watermarks.get(kind)
            var wm = since
            var token: PageToken? = null
            do {
                val page = remote.pull(kind, uid, since, token)
                local.applying {
                    for (doc in page.docs) when (apply(kind, doc)) {
                        Merge.INSERT, Merge.UPDATE, Merge.DELETE_LOCAL, Merge.RESURRECT -> applied++
                        null -> orphans++
                        else -> Unit
                    }
                }
                page.watermark?.let { wm = it }
                token = page.next
            } while (token != null)
            // Saved once the whole collection is in: an interrupted pull starts again from the previous watermark.
            if (wm != since) watermarks.set(kind, wm)
        }
        return PullResult(applied, orphans)
    }

    /** Applies one document; null if it can't be placed (its parent isn't here). */
    internal suspend fun apply(kind: Kind, doc: RemoteDoc): Merge? = when (kind) {
        Kind.BAND -> {
            val existing = local.band(doc.id)
            val m = decide(existing?.updatedAt, existing?.syncedAt, doc)
            when (m) {
                Merge.INSERT, Merge.UPDATE, Merge.RESURRECT -> { local.saveBand(CloudMapper.band(doc, existing)); if (m == Merge.RESURRECT) local.dropTombstone(doc.id) }
                Merge.DELETE_LOCAL -> local.deleteBand(existing!!)
                else -> Unit
            }
            m
        }
        Kind.SONG -> {
            val existing = local.song(doc.id)
            val m = decide(existing?.updatedAt, existing?.syncedAt, doc)
            when (m) {
                Merge.INSERT, Merge.UPDATE, Merge.RESURRECT -> {
                    val bandId = doc.string(Fields.BAND_ID)?.let { local.band(it)?.id }
                    if (bandId == null) null
                    else {
                        local.saveSong(CloudMapper.song(doc, bandId, existing))
                        if (m == Merge.RESURRECT) local.dropTombstone(doc.id)
                        m
                    }
                }
                Merge.DELETE_LOCAL -> { local.deleteSong(existing!!); m }
                else -> m
            }
        }
        Kind.SECTION -> {
            val existing = local.section(doc.id)
            val m = decide(existing?.updatedAt, existing?.syncedAt, doc)
            when (m) {
                Merge.INSERT, Merge.UPDATE, Merge.RESURRECT -> {
                    val songId = doc.string(Fields.SONG_ID)?.let { local.song(it)?.id }
                    if (songId == null) null
                    else {
                        local.saveSection(CloudMapper.section(doc, songId, existing))
                        if (m == Merge.RESURRECT) local.dropTombstone(doc.id)
                        m
                    }
                }
                Merge.DELETE_LOCAL -> { local.deleteSection(existing!!); m }
                else -> m
            }
        }
    }

    private suspend fun decide(localUpdatedAt: Long?, localSyncedAt: Long?, doc: RemoteDoc): Merge {
        val tomb = if (localUpdatedAt == null) local.tombstone(doc.id) else null
        return SyncLogic.decide(localUpdatedAt, localSyncedAt, tomb?.deletedAt, doc.updatedAt, doc.deleted)
    }

    private class Pending(val write: RemoteWrite, val done: suspend () -> Unit)

    /** Pushes dirty rows and tombstones. Returns the number of documents written. */
    suspend fun push(uid: String): Int {
        val pending = mutableListOf<Pending>()
        for (b in local.dirtyBands()) {
            pending += Pending(RemoteWrite(Kind.BAND, b.cloudId, CloudMapper.band(b))) { local.markSynced(Kind.BAND, b.id, b.updatedAt) }
        }
        for (s in local.dirtySongs()) {
            val bandCloudId = local.bandCloudId(s.bandId) ?: continue
            pending += Pending(RemoteWrite(Kind.SONG, s.cloudId, CloudMapper.song(s, bandCloudId))) { local.markSynced(Kind.SONG, s.id, s.updatedAt) }
        }
        val songCloud = mutableMapOf<Long, Pair<String, String>?>()
        for (x in local.dirtySections()) {
            val ids = songCloud.getOrPut(x.songId) {
                val song = local.songCloudId(x.songId)
                val band = song?.let { local.song(it)?.bandId }?.let { local.bandCloudId(it) }
                if (song != null && band != null) song to band else null
            } ?: continue
            pending += Pending(RemoteWrite(Kind.SECTION, x.cloudId, CloudMapper.section(x, ids.first, ids.second))) { local.markSynced(Kind.SECTION, x.id, x.updatedAt) }
        }
        for (t in local.tombstones()) {
            val kind = Kind.of(t.kind) ?: continue
            // Song tombstones with stems in cloud storage stay until the files are deleted too (StemSync).
            pending += Pending(RemoteWrite(kind, t.cloudId, CloudMapper.tombstone(t))) {
                if (!(kind == Kind.SONG && t.remoteFiles != 0)) local.removeTombstone(t.cloudId, t.deletedAt)
            }
        }
        for (chunk in SyncLogic.chunk(pending, { SyncLogic.estimateSize(it.write.data) })) {
            remote.write(uid, chunk.map { it.write })
            local.applying { chunk.forEach { it.done() } }
        }
        return pending.size
    }
}
