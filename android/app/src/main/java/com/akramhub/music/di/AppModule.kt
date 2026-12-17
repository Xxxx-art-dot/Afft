package com.akramhub.music.di

import com.akramhub.music.BuildConfig
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    @Named("appVersion")
    fun provideAppVersion(): String = BuildConfig.VERSION_NAME
}
