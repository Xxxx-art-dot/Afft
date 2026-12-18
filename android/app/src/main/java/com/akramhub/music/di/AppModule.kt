package com.akramhub.music.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.akramhub.music.BuildConfig
import com.akramhub.music.auth.AndroidKeystoreCryptoCipher
import com.akramhub.music.auth.AuthGateway
import com.akramhub.music.auth.CryptoCipher
import com.akramhub.music.auth.EncryptedDataStoreSessionRepository
import com.akramhub.music.auth.RetrofitAuthGateway
import com.akramhub.music.auth.SessionRepository
import com.akramhub.music.lyrics.DefaultLyricsRepository
import com.akramhub.music.lyrics.LyricsClient
import com.akramhub.music.lyrics.LyricsRepository
import com.akramhub.music.lyrics.RetrofitLyricsClient
import com.akramhub.music.playback.Media3PlaybackController
import com.akramhub.music.playback.PlaybackController
import com.akramhub.music.subsonic.DefaultSubsonicRepository
import com.akramhub.music.subsonic.RetrofitSubsonicClient
import com.akramhub.music.subsonic.SubsonicClient
import com.akramhub.music.subsonic.SubsonicRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    @Named("appVersion")
    fun provideAppVersion(): String = BuildConfig.VERSION_NAME

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun provideSessionDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile("akram_hub_session") }
        )
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AuthBindingsModule {
    @Binds
    @Singleton
    abstract fun bindCryptoCipher(impl: AndroidKeystoreCryptoCipher): CryptoCipher

    @Binds
    @Singleton
    abstract fun bindAuthGateway(impl: RetrofitAuthGateway): AuthGateway

    @Binds
    @Singleton
    abstract fun bindSessionRepository(impl: EncryptedDataStoreSessionRepository): SessionRepository
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SubsonicBindingsModule {
    @Binds
    @Singleton
    abstract fun bindSubsonicClient(impl: RetrofitSubsonicClient): SubsonicClient

    @Binds
    @Singleton
    abstract fun bindSubsonicRepository(impl: DefaultSubsonicRepository): SubsonicRepository
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LyricsBindingsModule {
    @Binds
    @Singleton
    abstract fun bindLyricsClient(impl: RetrofitLyricsClient): LyricsClient

    @Binds
    @Singleton
    abstract fun bindLyricsRepository(impl: DefaultLyricsRepository): LyricsRepository
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PlaybackBindingsModule {
    @Binds
    @Singleton
    abstract fun bindPlaybackController(impl: Media3PlaybackController): PlaybackController
}
