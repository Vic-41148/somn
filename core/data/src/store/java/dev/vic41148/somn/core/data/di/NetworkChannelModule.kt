package dev.vic41148.somn.core.data.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.vic41148.somn.core.data.backup.NasClient
import dev.vic41148.somn.core.data.backup.NoOpNasClient
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkChannelModule {

    @Provides
    @Singleton
    fun provideNasClient(): NasClient = NoOpNasClient()
}
