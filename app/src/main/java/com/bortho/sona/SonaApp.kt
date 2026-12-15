package com.bortho.sona

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.bortho.sona.sync.SyncManager
import com.bortho.sona.sync.UserCloudSettings
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class SonaApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var syncManager: SyncManager
    @Inject lateinit var userCloudSettings: UserCloudSettings

    override fun onCreate() {
        super.onCreate()
        // Cloud sync while signed in (no-op otherwise).
        syncManager.start()
        // Personal settings (MVSEP token) from the cloud profile.
        userCloudSettings.start()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()
}
