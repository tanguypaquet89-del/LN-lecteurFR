package com.nahrahviing.lecteurnovel.di

import android.content.Context
import com.nahrahviing.lecteurnovel.data.local.AppDatabase
import com.nahrahviing.lecteurnovel.data.local.NovelDao
import com.nahrahviing.lecteurnovel.data.local.TranslationDao
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import com.nahrahviing.lecteurnovel.data.translation.LlamaAndroidEngine
import com.nahrahviing.lecteurnovel.data.translation.LocalLlmEngine
import com.nahrahviing.lecteurnovel.data.translation.LocalModelManager
import com.nahrahviing.lecteurnovel.data.translation.ModelOrchestrator
import com.nahrahviing.lecteurnovel.data.translation.OnnxSemanticScorer
import com.nahrahviing.lecteurnovel.data.translation.SemanticQualityScorer
import com.nahrahviing.lecteurnovel.data.translation.TranslationPipeline
import com.nahrahviing.lecteurnovel.data.translation.TranslationQueueManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return AppDatabase.getInstance(context)
    }

    @Provides
    fun provideNovelDao(database: AppDatabase): NovelDao {
        return database.novelDao()
    }

    @Provides
    fun provideTranslationDao(database: AppDatabase): TranslationDao {
        return database.translationDao()
    }

    @Provides
    @Singleton
    fun provideLocalModelManager(@ApplicationContext context: Context): LocalModelManager {
        return LocalModelManager(context)
    }

    @Provides
    @Singleton
    fun provideLocalLlmEngine(): LocalLlmEngine {
        return LlamaAndroidEngine()
    }

    @Provides
    @Singleton
    fun provideModelOrchestrator(
        @ApplicationContext context: Context,
        localModelManager: LocalModelManager,
        engine: LocalLlmEngine
    ): ModelOrchestrator {
        return ModelOrchestrator(context, localModelManager, engine)
    }

    @Provides
    @Singleton
    fun provideSemanticQualityScorer(
        localModelManager: LocalModelManager
    ): SemanticQualityScorer {
        return OnnxSemanticScorer(localModelManager)
    }

    @Provides
    @Singleton
    fun provideTranslationPipeline(
        orchestrator: ModelOrchestrator,
        novelRepository: NovelRepository,
        translationDao: TranslationDao,
        semanticScorer: SemanticQualityScorer
    ): TranslationPipeline {
        return TranslationPipeline(orchestrator, novelRepository, translationDao, semanticScorer)
    }

    @Provides
    @Singleton
    fun provideTranslationQueueManager(@ApplicationContext context: Context): TranslationQueueManager {
        return TranslationQueueManager(context)
    }

    @Provides
    @Singleton
    fun provideNovelRepository(
        @ApplicationContext context: Context,
        novelDao: NovelDao
    ): NovelRepository {
        return NovelRepository(context, novelDao)
    }
}
