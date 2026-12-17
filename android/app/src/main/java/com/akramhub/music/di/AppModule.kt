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
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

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
    fun provideSessionDataStore(
        @ApplicationContext context: Context,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        produceFile = { context.preferencesDataStoreFile("akram_hub_session") },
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
    abstract fun bindSessionRepository(
        impl: EncryptedDataStoreSessionRepository,
    ): SessionRepository
}
