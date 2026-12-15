package com.bortho.sona.di

import com.bortho.sona.data.SyncPrefs
import com.bortho.sona.sync.FirebaseStemStore
import com.bortho.sona.sync.FirestoreRemote
import com.bortho.sona.sync.PrefsWatermarks
import com.bortho.sona.sync.RemoteStore
import com.bortho.sona.sync.RoomLocalStore
import com.bortho.sona.sync.StemStore
import com.bortho.sona.sync.SyncEngine
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Firebase (account and cloud sync). */
@Module
@InstallIn(SingletonComponent::class)
object CloudModule {
    @Provides @Singleton
    fun auth(): FirebaseAuth = FirebaseAuth.getInstance()

    @Provides @Singleton
    fun remoteStore(): RemoteStore = FirestoreRemote(FirebaseFirestore.getInstance())

    @Provides @Singleton
    fun stemStore(): StemStore = FirebaseStemStore()

    @Provides @Singleton
    fun syncEngine(local: RoomLocalStore, remote: RemoteStore, prefs: SyncPrefs): SyncEngine = SyncEngine(local, remote, PrefsWatermarks(prefs))
}
