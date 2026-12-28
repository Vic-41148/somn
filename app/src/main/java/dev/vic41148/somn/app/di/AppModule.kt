package dev.vic41148.somn.app.di

import dev.vic41148.somn.core.domain.usecase.CalculateSleepScoreUseCase
import dev.vic41148.somn.core.domain.usecase.ClassifySleepStageUseCase
import dev.vic41148.somn.core.domain.usecase.CorrelationUseCase
import dev.vic41148.somn.core.domain.usecase.ExportCsvUseCase
import dev.vic41148.somn.core.domain.usecase.ExportJsonUseCase
import dev.vic41148.somn.core.domain.usecase.FilterDuplicateSessionsUseCase
import dev.vic41148.somn.core.domain.usecase.ImportSleepAsAndroidUseCase
import dev.vic41148.somn.core.domain.usecase.ManualSessionUseCase
import dev.vic41148.somn.core.domain.usecase.SleepDebtUseCase
import dev.vic41148.somn.core.domain.usecase.ChronotypeAssessmentUseCase
import dev.vic41148.somn.core.domain.usecase.SocialJetLagUseCase
import dev.vic41148.somn.core.domain.usecase.SeasonalAnalysisUseCase
import dev.vic41148.somn.core.domain.usecase.SmartAlarmUseCase
import dev.vic41148.somn.core.domain.usecase.PostpartumFragmentationUseCase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideCalculateSleepScoreUseCase(): CalculateSleepScoreUseCase {
        return CalculateSleepScoreUseCase()
    }

    @Provides
    @Singleton
    fun provideClassifySleepStageUseCase(): ClassifySleepStageUseCase {
        return ClassifySleepStageUseCase()
    }

    @Provides
    @Singleton
    fun provideExportCsvUseCase(): ExportCsvUseCase {
        return ExportCsvUseCase()
    }

    @Provides
    @Singleton
    fun provideSleepDebtUseCase(): SleepDebtUseCase {
        return SleepDebtUseCase()
    }

    @Provides
    @Singleton
    fun provideCorrelationUseCase(): CorrelationUseCase {
        return CorrelationUseCase()
    }

    @Provides
    @Singleton
    fun provideChronotypeAssessmentUseCase(): ChronotypeAssessmentUseCase {
        return ChronotypeAssessmentUseCase()
    }

    @Provides
    @Singleton
    fun provideSocialJetLagUseCase(): SocialJetLagUseCase {
        return SocialJetLagUseCase()
    }

    @Provides
    @Singleton
    fun provideSeasonalAnalysisUseCase(): SeasonalAnalysisUseCase {
        return SeasonalAnalysisUseCase()
    }

    @Provides
    @Singleton
    fun provideSmartAlarmUseCase(): SmartAlarmUseCase {
        return SmartAlarmUseCase()
    }

    @Provides
    @Singleton
    fun providePostpartumFragmentationUseCase(): PostpartumFragmentationUseCase {
        return PostpartumFragmentationUseCase()
    }

    @Provides
    @Singleton
    fun provideExportJsonUseCase(): ExportJsonUseCase {
        return ExportJsonUseCase()
    }

    @Provides
    @Singleton
    fun provideImportSleepAsAndroidUseCase(): ImportSleepAsAndroidUseCase {
        return ImportSleepAsAndroidUseCase()
    }

    @Provides
    @Singleton
    fun provideFilterDuplicateSessionsUseCase(): FilterDuplicateSessionsUseCase {
        return FilterDuplicateSessionsUseCase()
    }

    @Provides
    @Singleton
    fun provideManualSessionUseCase(): ManualSessionUseCase {
        return ManualSessionUseCase()
    }

    /**
     * P1-4: lets BackupRepository refuse a restore while tracking is recording,
     * without core:data depending on the tracking feature module.
     */
    @Provides
    @Singleton
    fun provideTrackingActivePredicate(
    ): dev.vic41148.somn.core.data.backup.TrackingActivePredicate =
        dev.vic41148.somn.core.data.backup.TrackingActivePredicate {
            dev.vic41148.somn.feature.tracking.service.SleepTrackingService.trackingState.value !=
                dev.vic41148.somn.feature.tracking.service.TrackingState.IDLE
        }
}