package dev.vic41148.somn.core.data.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.vic41148.somn.core.data.backup.NasClient
import dev.vic41148.somn.core.data.backup.NasClientImpl
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkChannelModule {

    @Provides
    @Singleton
    fun provideNasClient(
        preferencesRepository: SomnPreferencesRepository
    ): NasClient = NasClientImpl(preferencesRepository)
}
