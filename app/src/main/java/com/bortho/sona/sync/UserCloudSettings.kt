package com.bortho.sona.sync

import android.util.Log
import com.bortho.sona.data.AppSettings
import com.bortho.sona.data.SettingsRepository
import com.bortho.sona.data.SpeedTrainerSettings
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Personal settings kept in the user's cloud profile (Firestore `users/{uid}`, readable only by that user), so every
 * device signed in to the account shares them: MVSEP token, count-in, tuner reference, speed trainer.
 * Device-specific settings (Wi-Fi-only uploads, the downloaded model, sync state) stay local.
 *
 * Two-way, while signed in:
 * - cloud → device: every snapshot overwrites the local values of the fields it holds (so clearing the token on one
 *   device clears it everywhere) and arrives live from other devices;
 * - device → cloud: local changes are pushed as a merge of the changed fields only; fields the cloud doesn't hold
 *   yet (first sign-in, or a setting added in a newer version) are filled from this device.
 * Nothing is pushed before the first server snapshot, so a fresh device never overwrites the cloud with defaults.
 * The token is never logged.
 */
@Singleton
class UserCloudSettings @Inject constructor(
    private val accounts: AccountRepository,
    private val settings: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val db by lazy { FirebaseFirestore.getInstance() }
    private val lock = Mutex()
    /** Field values the cloud is known to hold; null until the first server snapshot. */
    private var known: Map<String, Any>? = null

    fun start() {
        scope.launch {
            accounts.account.map { it?.uid }.distinctUntilChanged().collectLatest { uid ->
                lock.withLock { known = null }
                if (uid == null) return@collectLatest
                coroutineScope {
                    launch { userDoc(uid).collect { snap -> onSnapshot(uid, snap) } }
                    launch { settings.settings.map { toCloud(it) }.distinctUntilChanged().collect { local -> onLocal(uid, local) } }
                }
            }
        }
    }

    private suspend fun onSnapshot(uid: String, snap: DocumentSnapshot) = lock.withLock {
        if (snap.metadata.isFromCache) return@withLock
        val remote = PROFILE_FIELDS.mapNotNull { k -> snap.get(k)?.let { v -> normalize(v)?.let { k to it } } }.toMap()
        val local = settings.current()
        val merged = fromCloud(remote, local)
        if (merged != local) apply(local, merged)
        known = remote
        val missing = toCloud(merged).filterKeys { it !in remote }
        if (missing.isNotEmpty()) push(uid, missing)
    }

    private suspend fun onLocal(uid: String, local: Map<String, Any>) = lock.withLock {
        val cloud = known ?: return@withLock
        val changed = changedFields(local, cloud)
        if (changed.isNotEmpty()) push(uid, changed)
    }

    private suspend fun push(uid: String, fields: Map<String, Any>) {
        runCatching { doc(uid).set(fields, SetOptions.merge()).await() }
            .onSuccess { known = (known ?: emptyMap()) + fields }
            .onFailure { Log.w(TAG, "profile upload failed: ${it.javaClass.simpleName}") }
    }

    private suspend fun apply(old: AppSettings, new: AppSettings) {
        if (new.mvsepToken != old.mvsepToken) settings.setMvsepToken(new.mvsepToken)
        if (new.countInEnabled != old.countInEnabled) settings.setCountInEnabled(new.countInEnabled)
        if (new.tunerReferenceHz != old.tunerReferenceHz) settings.setTunerReference(new.tunerReferenceHz)
        if (new.speedTrainer != old.speedTrainer) settings.setSpeedTrainer(new.speedTrainer)
    }

    private fun doc(uid: String) = db.collection(COLLECTION).document(uid)

    private fun userDoc(uid: String) = callbackFlow {
        val reg = doc(uid).addSnapshotListener { snap, e ->
            if (e != null) Log.w(TAG, "profile listener failed: ${e.code}")
            if (snap != null) trySend(snap)
        }
        awaitClose { reg.remove() }
    }

    companion object {
        private const val TAG = "SonaSync"
        private const val COLLECTION = "users"
        const val MVSEP = "mvsepToken"
        const val COUNT_IN = "countIn"
        const val TUNER_REF = "tunerReferenceHz"
        const val ST_START = "speedTrainerStart"
        const val ST_STEP = "speedTrainerStep"
        const val ST_TARGET = "speedTrainerTarget"
        const val ST_REPS = "speedTrainerReps"
        val PROFILE_FIELDS = listOf(MVSEP, COUNT_IN, TUNER_REF, ST_START, ST_STEP, ST_TARGET, ST_REPS)

        /** The synced settings as Firestore values (Long for integers, Double for decimals). */
        fun toCloud(s: AppSettings): Map<String, Any> = mapOf(
            MVSEP to s.mvsepToken,
            COUNT_IN to s.countInEnabled,
            TUNER_REF to s.tunerReferenceHz.toDouble(),
            ST_START to s.speedTrainer.startPercent.toLong(),
            ST_STEP to s.speedTrainer.stepPercent.toLong(),
            ST_TARGET to s.speedTrainer.targetPercent.toLong(),
            ST_REPS to s.speedTrainer.repsPerStep.toLong(),
        )

        /** [local] with every field the cloud holds (and of the right type) taken from [remote]. */
        fun fromCloud(remote: Map<String, Any>, local: AppSettings): AppSettings {
            fun int(k: String, d: Int) = (remote[k] as? Long)?.toInt() ?: d
            val st = local.speedTrainer
            return local.copy(
                mvsepToken = remote[MVSEP] as? String ?: local.mvsepToken,
                countInEnabled = remote[COUNT_IN] as? Boolean ?: local.countInEnabled,
                tunerReferenceHz = (remote[TUNER_REF] as? Double)?.toFloat() ?: local.tunerReferenceHz,
                speedTrainer = SpeedTrainerSettings(int(ST_START, st.startPercent), int(ST_STEP, st.stepPercent), int(ST_TARGET, st.targetPercent), int(ST_REPS, st.repsPerStep)),
            )
        }

        /** Local fields whose value differs from (or is missing in) the cloud. */
        fun changedFields(local: Map<String, Any>, cloud: Map<String, Any>): Map<String, Any> =
            local.filter { (k, v) -> cloud[k] != v }

        /** Firestore numbers come back as Long or Double whatever was written: keep them comparable with [toCloud]. */
        fun normalize(v: Any): Any? = when (v) {
            is String, is Boolean, is Long, is Double -> v
            is Int -> v.toLong()
            is Float -> v.toDouble()
            else -> null
        }
    }
}
