package com.bortho.sona.sync

import android.net.Uri
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageException
import com.google.firebase.storage.storageMetadata
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.io.File

/** Firestore implementation of [RemoteStore]. Reads always go to the server (Room is the local source of truth). */
class FirestoreRemote(private val db: FirebaseFirestore) : RemoteStore {
    private class Token(val last: DocumentSnapshot) : PageToken

    override suspend fun pull(kind: Kind, uid: String, since: String?, page: PageToken?): PullPage {
        var q: Query = db.collection(kind.collection).whereArrayContains(Fields.MEMBERS, uid)
        decode(since)?.let { q = q.whereGreaterThan(Fields.SERVER_UPDATED_AT, it) }
        q = q.orderBy(Fields.SERVER_UPDATED_AT).limit(PAGE_SIZE.toLong())
        (page as? Token)?.let { q = q.startAfter(it.last) }
        val snap = withTimeout(TIMEOUT_MS) { q.get(Source.SERVER).await() }
        val docs = snap.documents.map { d ->
            RemoteDoc(d.id, (d.data ?: emptyMap()) - Fields.SERVER_UPDATED_AT - Fields.MEMBERS - Fields.OWNER)
        }
        val last = snap.documents.lastOrNull()
        return PullPage(
            docs = docs,
            next = if (last != null && snap.size() >= PAGE_SIZE) Token(last) else null,
            watermark = last?.getTimestamp(Fields.SERVER_UPDATED_AT)?.let(::encode),
        )
    }

    override suspend fun write(uid: String, writes: List<RemoteWrite>) {
        if (writes.isEmpty()) return
        val batch = db.batch()
        for (w in writes) {
            // Single user for now: the writer is the owner and the only member (sharing will carry the band's members).
            val data = w.data + mapOf(
                Fields.MEMBERS to listOf(uid),
                Fields.OWNER to uid,
                Fields.SERVER_UPDATED_AT to FieldValue.serverTimestamp(),
            )
            batch.set(db.collection(w.kind.collection).document(w.id), data)
        }
        // Offline, a commit never completes (Firestore queues it): give up and retry in the next sync (idempotent).
        withTimeout(TIMEOUT_MS) { batch.commit().await() }
    }

    companion object {
        private const val PAGE_SIZE = 300
        private const val TIMEOUT_MS = 90_000L

        fun encode(t: Timestamp): String = "${t.seconds}:${t.nanoseconds}"
        fun decode(token: String?): Timestamp? {
            val parts = token?.split(':') ?: return null
            val s = parts.getOrNull(0)?.toLongOrNull() ?: return null
            val n = parts.getOrNull(1)?.toIntOrNull() ?: 0
            return Timestamp(s, n)
        }
    }
}

/** Cloud storage for the audio is not set up (no bucket / no billing yet) or refuses access: stems wait. */
class StorageUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Where the stems live in the cloud. */
interface StemStore {
    suspend fun upload(path: String, file: File, contentType: String)
    suspend fun download(path: String, dest: File, onProgress: (Float) -> Unit)
    suspend fun delete(path: String)
    /** Paths of the files directly under [prefix]. */
    suspend fun list(prefix: String): List<String>
}

/** Cloud Storage for Firebase implementation of [StemStore]. */
class FirebaseStemStore : StemStore {
    private val storage: FirebaseStorage by lazy {
        FirebaseStorage.getInstance().apply {
            // Defaults retry for 10 minutes: fail sooner, the next sync retries anyway.
            maxUploadRetryTimeMillis = 60_000
            maxDownloadRetryTimeMillis = 60_000
            maxOperationRetryTimeMillis = 30_000
        }
    }

    private fun ref(path: String) = try {
        storage.reference.child(path)
    } catch (e: IllegalStateException) {
        // No storage bucket in google-services.json.
        throw StorageUnavailableException("Archivio audio cloud non configurato", e)
    }

    // An upload can't miss its object: a 404 there means the bucket doesn't exist.
    override suspend fun upload(path: String, file: File, contentType: String) = mapErrors(notFoundIsUnavailable = true) {
        ref(path).putFile(Uri.fromFile(file), storageMetadata { this.contentType = contentType }).await()
        Unit
    }

    override suspend fun download(path: String, dest: File, onProgress: (Float) -> Unit) = mapErrors {
        ref(path).getFile(dest)
            .addOnProgressListener { s -> if (s.totalByteCount > 0) onProgress(s.bytesTransferred.toFloat() / s.totalByteCount) }
            .await()
        Unit
    }

    override suspend fun delete(path: String) = mapErrors {
        try {
            ref(path).delete().await()
        } catch (e: StorageException) {
            if (e.errorCode != StorageException.ERROR_OBJECT_NOT_FOUND) throw e
        }
        Unit
    }

    override suspend fun list(prefix: String): List<String> = mapErrors(notFoundIsUnavailable = true) {
        ref(prefix).listAll().await().items.map { it.path.removePrefix("/") }
    }

    private suspend fun <T> mapErrors(notFoundIsUnavailable: Boolean = false, block: suspend () -> T): T = try {
        block()
    } catch (e: StorageException) {
        // No bucket (404), rules not deployed or not a member (401/403), service account not set up (412).
        val unavailable = e.errorCode in setOf(
            StorageException.ERROR_BUCKET_NOT_FOUND, StorageException.ERROR_PROJECT_NOT_FOUND,
            StorageException.ERROR_NOT_AUTHORIZED, StorageException.ERROR_NOT_AUTHENTICATED,
        ) || e.httpResultCode in setOf(401, 403, 412) || (notFoundIsUnavailable && e.errorCode == StorageException.ERROR_OBJECT_NOT_FOUND)
        if (unavailable) throw StorageUnavailableException("Archivio audio cloud non disponibile", e) else throw e
    }
}
