package com.bortho.sona.di

import android.content.Context
import androidx.room.Room
import com.bortho.sona.analysis.AudioAnalyzer
import com.bortho.sona.analysis.ClickAligner
import com.bortho.sona.analysis.DefaultAudioAnalyzer
import com.bortho.sona.analysis.DefaultClickAligner
import com.bortho.sona.audio.codec.AudioCodec
import com.bortho.sona.audio.engine.AudioEngine
import com.bortho.sona.audioengine.NativeAudioEngine
import com.bortho.sona.data.SettingsRepository
import com.bortho.sona.data.SonaDatabase
import com.bortho.sona.processing.codec.AndroidAudioCodec
import com.bortho.sona.processing.demucs.DemucsModelManager
import com.bortho.sona.processing.mvsep.MvsepEngine
import com.bortho.sona.processing.demucs.OnDeviceDemucsEngine
import com.bortho.sona.processing.pcm.StemMath
import com.bortho.sona.separation.SeparationEngineType
import com.bortho.sona.tuner.MicTuner
import com.bortho.sona.tuner.Tuner
import com.bortho.sona.work.OnDeviceModel
import com.bortho.sona.work.SeparationEngines
import com.bortho.sona.work.StemOps
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton
    fun database(@ApplicationContext context: Context): SonaDatabase =
        Room.databaseBuilder(context, SonaDatabase::class.java, "sona.db")
            .addMigrations(SonaDatabase.MIGRATION_2_3)
            .addCallback(SonaDatabase.CALLBACK)
            .build()

    @Provides @Singleton
    fun okHttp(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(5, TimeUnit.MINUTES)
        .build()

    @Provides @Singleton
    fun audioEngine(): AudioEngine = NativeAudioEngine()

    @Provides @Singleton
    fun codec(@ApplicationContext context: Context): AudioCodec = AndroidAudioCodec(context)

    @Provides @Singleton
    fun analyzer(): AudioAnalyzer = DefaultAudioAnalyzer()

    @Provides @Singleton
    fun clickAligner(): ClickAligner = DefaultClickAligner()

    @Provides @Singleton
    fun tuner(@ApplicationContext context: Context): Tuner = MicTuner(context)

    @Provides @Singleton
    fun demucsModel(@ApplicationContext context: Context, http: OkHttpClient): DemucsModelManager = DemucsModelManager(context, http)

    @Provides @Singleton
    fun onDeviceModel(manager: DemucsModelManager): OnDeviceModel = object : OnDeviceModel {
        override fun isReady() = manager.isModelReady()
        override suspend fun download(onProgress: (Float) -> Unit) { manager.ensureModel(onProgress) }
    }

    @Provides @Singleton
    fun engines(
        @ApplicationContext context: Context,
        manager: DemucsModelManager,
        http: OkHttpClient,
        codec: AudioCodec,
        settings: SettingsRepository,
    ): SeparationEngines = SeparationEngines(
        mapOf(
            SeparationEngineType.ON_DEVICE to OnDeviceDemucsEngine(context, manager),
            SeparationEngineType.MVSEP to MvsepEngine(http, codec, tokenProvider = { settings.current().mvsepToken.takeIf { it.isNotBlank() } }),
        ),
    )

    @Provides
    fun stemOps(): StemOps = StemOps { mix, guitars, out -> StemMath.subtractToRest(mix, guitars, out) }
}
