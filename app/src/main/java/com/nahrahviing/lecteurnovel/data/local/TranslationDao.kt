package com.nahrahviing.lecteurnovel.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TranslationDao {

    // Glossaire / Bible du roman
    @Query("SELECT * FROM novel_glossary WHERE novelUrl = :novelUrl ORDER BY isLockedByUser DESC, entryType ASC, sourceTerm ASC")
    fun getGlossaryForNovelFlow(novelUrl: String): Flow<List<NovelGlossaryEntryEntity>>

    @Query("SELECT * FROM novel_glossary WHERE novelUrl = :novelUrl ORDER BY isLockedByUser DESC, sourceTerm ASC")
    suspend fun getGlossaryForNovelSync(novelUrl: String): List<NovelGlossaryEntryEntity>

    @Query("SELECT * FROM novel_glossary ORDER BY novelUrl ASC, isLockedByUser DESC, sourceTerm ASC")
    suspend fun getAllGlossaryEntries(): List<NovelGlossaryEntryEntity>

    @Query("SELECT * FROM novel_glossary WHERE novelUrl = :novelUrl AND LOWER(sourceTerm) = LOWER(:sourceTerm) LIMIT 1")
    suspend fun findGlossaryEntryIgnoreCase(novelUrl: String, sourceTerm: String): NovelGlossaryEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGlossaryEntry(entry: NovelGlossaryEntryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGlossaryEntries(entries: List<NovelGlossaryEntryEntity>)

    @Query("DELETE FROM novel_glossary WHERE id = :id")
    suspend fun deleteGlossaryEntry(id: Long)

    @Query("DELETE FROM novel_glossary WHERE novelUrl = :novelUrl")
    suspend fun deleteGlossaryForNovel(novelUrl: String)

    // Jobs de traduction de chapitres
    @Query(
        "SELECT * FROM translation_jobs WHERE status IN ('QUEUED', 'PASS1_TERMS', 'PASS2_TRANSLATE', 'PASS3_POLISH', 'PAUSED') ORDER BY updatedAt ASC, chapterIndex ASC"
    )
    fun getActiveJobsFlow(): Flow<List<ChapterTranslationJobEntity>>

    @Query("SELECT * FROM translation_jobs WHERE sourceNovelUrl = :sourceNovelUrl ORDER BY chapterIndex ASC")
    fun getJobsForNovelFlow(sourceNovelUrl: String): Flow<List<ChapterTranslationJobEntity>>

    @Query(
        "SELECT * FROM translation_jobs WHERE sourceNovelUrl = :sourceNovelUrl AND status IN ('QUEUED', 'PASS1_TERMS', 'PASS2_TRANSLATE', 'PASS3_POLISH') ORDER BY chapterIndex ASC"
    )
    suspend fun getPendingJobsForNovelSync(sourceNovelUrl: String): List<ChapterTranslationJobEntity>

    @Query("SELECT * FROM translation_jobs WHERE sourceNovelUrl = :sourceNovelUrl AND chapterIndex = :chapterIndex LIMIT 1")
    suspend fun getJob(sourceNovelUrl: String, chapterIndex: Int): ChapterTranslationJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJob(job: ChapterTranslationJobEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJobs(jobs: List<ChapterTranslationJobEntity>)

    @Query(
        """
        UPDATE translation_jobs
        SET status = :status,
            currentPass = :currentPass,
            completedChunks = :completedChunks,
            totalChunks = :totalChunks,
            errorMessage = :errorMessage,
            updatedAt = :updatedAt
        WHERE sourceNovelUrl = :sourceNovelUrl AND chapterIndex = :chapterIndex
        """
    )
    suspend fun updateJobProgress(
        sourceNovelUrl: String,
        chapterIndex: Int,
        status: String,
        currentPass: Int,
        completedChunks: Int,
        totalChunks: Int,
        errorMessage: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE translation_jobs SET pass2DraftContent = :draftContent, updatedAt = :updatedAt WHERE sourceNovelUrl = :sourceNovelUrl AND chapterIndex = :chapterIndex"
    )
    suspend fun updateJobPass2Draft(
        sourceNovelUrl: String,
        chapterIndex: Int,
        draftContent: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM translation_jobs WHERE sourceNovelUrl = :sourceNovelUrl")
    suspend fun deleteJobsForNovel(sourceNovelUrl: String)

    @Query("DELETE FROM translation_jobs WHERE status = 'COMPLETED'")
    suspend fun clearCompletedJobs()
}
