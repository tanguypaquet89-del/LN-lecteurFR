package com.nahrahviing.lecteurnovel.data.repository

import android.content.Context
import com.nahrahviing.lecteurnovel.data.epub.EpubGenerator
import com.nahrahviing.lecteurnovel.data.epub.ExportFormat
import com.nahrahviing.lecteurnovel.data.epub.NovelExporter
import com.nahrahviing.lecteurnovel.data.local.AppDatabase
import com.nahrahviing.lecteurnovel.data.local.BookmarkEntity
import com.nahrahviing.lecteurnovel.data.local.ChapterEntity
import com.nahrahviing.lecteurnovel.data.local.ChapterSummary
import com.nahrahviing.lecteurnovel.data.local.DailyReadingEntity
import com.nahrahviing.lecteurnovel.data.local.NovelDao
import com.nahrahviing.lecteurnovel.data.local.NovelDownloadedCount
import com.nahrahviing.lecteurnovel.data.local.ReadingStatEntity
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.data.network.parsers.ParserManager
import com.nahrahviing.lecteurnovel.data.translation.LocalModelStorage
import com.nahrahviing.lecteurnovel.data.translation.SourceLanguage
import com.nahrahviing.lecteurnovel.data.util.NovelContentCleaner
import com.nahrahviing.lecteurnovel.data.util.ReadingStatsCalculator
import com.nahrahviing.lecteurnovel.util.AppPreferences
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File

/**
 * Dépôt central de données (Repository) de l'application LecteurNovel.
 */
class NovelRepository(
    private val context: Context,
    private val novelDao: NovelDao = AppDatabase.getInstance(context).novelDao()
) {
    companion object {
        /**
         * Génère un nom de fichier déterministe sans collision entre les chapitres 0-based (0) et 1-based (1).
         */
        fun buildOfflineChapterFileName(chapterIndex: Int): String =
            String.format(Locale.US, "chapter_%04d.txt", chapterIndex.coerceAtLeast(0))
    }

    fun getAllSavedNovels(): Flow<List<SavedNovelEntity>> = novelDao.getAllSavedNovels()

    fun getDownloadedCountsByNovelFlow(): Flow<Map<String, Int>> =
        novelDao.getDownloadedCountsByNovelFlow().map { list ->
            list.associate { it.novelUrl to it.downloadedCount }
        }

    suspend fun getAllSavedNovelsSync(): List<SavedNovelEntity> = novelDao.getAllSavedNovelsList()

    suspend fun insertNewChapters(newChapters: List<ChapterEntity>, newTotalChapters: Int, novelUrl: String) {
        novelDao.insertChapters(newChapters)
        novelDao.updateTotalChapters(novelUrl, newTotalChapters)
    }

    suspend fun getSavedNovelByUrl(url: String): SavedNovelEntity? = novelDao.getSavedNovelByUrl(url)

    suspend fun insertSavedNovel(entity: SavedNovelEntity) {
        novelDao.insertSavedNovel(entity)
    }

    suspend fun insertChapters(chapters: List<ChapterEntity>) {
        novelDao.insertChapters(chapters)
    }

    suspend fun updateTotalChapters(novelUrl: String, total: Int) {
        novelDao.updateTotalChapters(novelUrl, total)
    }

    suspend fun saveNovel(novel: NovelInfo) {
        addNovelToLibraryWithoutDownload(novel)
    }

    /**
     * Sauvegarde ou met à jour un roman complet et ses chapitres en base de données locale (Room)
     * de manière transactionnelle tout en préservant les chapitres déjà téléchargés.
     */
    suspend fun saveNovelWithChapters(
        novel: NovelInfo,
        epubPath: String? = null,
        exportMode: String = "SINGLE_EPUB",
        chapterFilePaths: Map<Int, String> = emptyMap()
    ) {
        val existing = novelDao.getSavedNovelByUrl(novel.originalUrl)
        val entity = SavedNovelEntity(
            originalUrl = novel.originalUrl,
            title = novel.title,
            author = novel.author,
            coverUrl = novel.coverUrl,
            synopsis = novel.synopsis,
            genres = novel.genres.joinToString(", "),
            totalChapters = novel.chapters.size,
            lastReadChapterIndex = existing?.lastReadChapterIndex ?: 0,
            lastReadPosition = existing?.lastReadPosition ?: 0,
            category = existing?.category ?: "Général",
            isFavorite = existing?.isFavorite ?: false,
            epubFilePath = epubPath ?: existing?.epubFilePath,
            exportMode = exportMode,
            addedAt = existing?.addedAt ?: System.currentTimeMillis(),
            lastReadAt = existing?.lastReadAt ?: System.currentTimeMillis(),
            isAiTranslated = existing?.isAiTranslated ?: false,
            isAiPolished = existing?.isAiPolished ?: false,
            sourceNovelUrl = existing?.sourceNovelUrl,
            sourceLanguage = existing?.sourceLanguage
        )
        novelDao.insertSavedNovel(entity)

        val existingChaptersMap = novelDao.getChaptersForNovel(novel.originalUrl).associateBy { it.chapterIndex }

        val chapterEntities = novel.chapters.map { chap ->
            val prev = existingChaptersMap[chap.index]
            val validPrevContent = prev?.content
                ?.takeIf { it.isNotBlank() && !it.trimStart().startsWith("Erreur", ignoreCase = true) }
                ?: ""
            val contentToSave = if (chap.content.isNotBlank() && !chap.content.trimStart().startsWith("Erreur", ignoreCase = true)) {
                chap.content
            } else {
                validPrevContent
            }
            val isDownloaded = contentToSave.isNotBlank()
            val finalFilePath = chapterFilePaths[chap.index] ?: prev?.filePath
            ChapterEntity(
                novelUrl = novel.originalUrl,
                chapterIndex = chap.index,
                title = chap.title,
                url = chap.url,
                content = contentToSave,
                isDownloaded = isDownloaded,
                filePath = finalFilePath
            )
        }
        novelDao.replaceChaptersForNovel(novel.originalUrl, chapterEntities)
    }

    suspend fun getChaptersForNovel(novelUrl: String): List<ChapterEntity> =
        novelDao.getChaptersForNovel(novelUrl)

    suspend fun getChapterSummariesForNovel(novelUrl: String): List<ChapterSummary> =
        novelDao.getChapterSummariesForNovel(novelUrl)

    suspend fun getChapter(novelUrl: String, index: Int): ChapterEntity? =
        novelDao.getChapter(novelUrl, index)

    suspend fun updateChapterContent(novelUrl: String, index: Int, content: String, isDownloaded: Boolean = true) {
        novelDao.updateChapterContent(novelUrl, index, content, isDownloaded && content.isNotBlank())
    }

    suspend fun addNovelToLibraryWithoutDownload(novel: NovelInfo) {
        saveNovelWithChapters(
            novel = novel,
            epubPath = null,
            exportMode = "ONLINE_STREAM",
            chapterFilePaths = emptyMap()
        )
    }

    /**
     * Prépare immédiatement le roman et ses chapitres dans Room avant le lancement du worker,
     * permettant l'ouverture immédiate du lecteur et servant de repli si l'extraction en tâche
     * de fond est bloquée par un anti-bot.
     */
    suspend fun prepareNovelForDownload(novel: NovelInfo, requestedExportMode: String) = withContext(Dispatchers.IO) {
        val existing = novelDao.getSavedNovelByUrl(novel.originalUrl)
        val targetMode = if (requestedExportMode.isNotBlank() && requestedExportMode != "ONLINE_STREAM") {
            requestedExportMode
        } else {
            existing?.exportMode?.takeIf { it.isNotBlank() && it != "ONLINE_STREAM" } ?: "SINGLE_EPUB"
        }
        saveNovelWithChapters(
            novel = novel,
            epubPath = existing?.epubFilePath,
            exportMode = targetMode,
            chapterFilePaths = emptyMap()
        )
    }

    suspend fun buildNovelInfoFromDb(novelUrl: String): NovelInfo? {
        val saved = novelDao.getSavedNovelByUrl(novelUrl) ?: return null
        val chapters = novelDao.getChaptersForNovel(novelUrl)
        if (chapters.isEmpty()) return null
        return NovelInfo(
            title = saved.title,
            author = saved.author,
            coverUrl = saved.coverUrl,
            synopsis = saved.synopsis,
            genres = saved.genres.split(",").map { it.trim() }.filter { it.isNotEmpty() },
            chapters = chapters.map {
                Chapter(
                    index = it.chapterIndex,
                    title = it.title,
                    url = it.url,
                    content = if (it.isDownloaded && !it.content.trimStart().startsWith("Erreur", ignoreCase = true)) it.content else ""
                )
            },
            originalUrl = saved.originalUrl
        )
    }

    suspend fun deleteNovel(novelUrl: String) {
        novelDao.deleteNovelCascade(novelUrl)
    }

    suspend fun toggleFavorite(novelUrl: String, isFav: Boolean) {
        novelDao.updateFavorite(novelUrl, isFav)
    }

    suspend fun updateCategory(novelUrl: String, category: String) {
        novelDao.updateCategory(novelUrl, category)
    }

    suspend fun resetNovelCategoryToDefault(oldCategory: String) {
        novelDao.updateNovelsCategory(oldCategory, "Général")
    }

    suspend fun updateProgress(novelUrl: String, chapterIndex: Int, pos: Int) {
        novelDao.updateReadingProgress(novelUrl, chapterIndex, pos)
    }

    // Signets
    fun getBookmarks(novelUrl: String): Flow<List<BookmarkEntity>> =
        novelDao.getBookmarksForNovel(novelUrl)

    suspend fun addBookmark(novelUrl: String, chapterIndex: Int, title: String, snippet: String, pos: Int) {
        novelDao.insertBookmark(
            BookmarkEntity(
                novelUrl = novelUrl,
                chapterIndex = chapterIndex,
                chapterTitle = title,
                snippet = snippet,
                scrollPosition = pos
            )
        )
    }

    suspend fun deleteBookmark(id: Long) = novelDao.deleteBookmark(id)

    // Stats & historique quotidien
    suspend fun getReadingStats(novelUrl: String): ReadingStatEntity? =
        novelDao.getReadingStats(novelUrl)

    fun getAllReadingStatsFlow(): Flow<List<ReadingStatEntity>> =
        novelDao.getAllReadingStatsFlow()

    suspend fun getAllReadingStats(): List<ReadingStatEntity> =
        novelDao.getAllReadingStats()

    fun getAllDailyReadingFlow(): Flow<List<DailyReadingEntity>> =
        novelDao.getAllDailyReadingFlow()

    suspend fun recordReadingSession(novelUrl: String, minutes: Long) {
        if (minutes <= 0L) return
        val now = System.currentTimeMillis()
        val current = novelDao.getReadingStats(novelUrl) ?: ReadingStatEntity(novelUrl = novelUrl)
        val updated = current.copy(
            totalReadingTimeMinutes = current.totalReadingTimeMinutes + minutes,
            lastSessionDate = now
        )
        novelDao.insertOrUpdateReadingStats(updated)

        val todayIso = ReadingStatsCalculator.formatDateIso(now)
        val todayEntry = novelDao.getDailyReading(todayIso) ?: DailyReadingEntity(dateIso = todayIso)
        novelDao.insertOrUpdateDailyReading(
            todayEntry.copy(minutesRead = todayEntry.minutesRead + minutes)
        )
    }

    /**
     * Enregistre la complétion d'un chapitre uniquement lorsqu'on dépasse le plus haut chapitre atteint
     * pour ce roman afin d'éviter le gonflement artificiel des compteurs lors d'allers-retours.
     */
    suspend fun recordChapterCompleted(novelUrl: String, completedChapterIndex: Int) {
        val now = System.currentTimeMillis()
        val current = novelDao.getReadingStats(novelUrl) ?: ReadingStatEntity(novelUrl = novelUrl)
        if (completedChapterIndex <= current.maxChapterReached) return

        val updated = current.copy(
            chaptersCompleted = current.chaptersCompleted + 1,
            maxChapterReached = completedChapterIndex,
            lastSessionDate = now
        )
        novelDao.insertOrUpdateReadingStats(updated)

        val todayIso = ReadingStatsCalculator.formatDateIso(now)
        val todayEntry = novelDao.getDailyReading(todayIso) ?: DailyReadingEntity(dateIso = todayIso)
        novelDao.insertOrUpdateDailyReading(
            todayEntry.copy(chaptersRead = todayEntry.chaptersRead + 1)
        )
    }

    suspend fun downloadNovelWithConfig(
        novel: NovelInfo,
        format: String,
        exportMode: String,
        chaptersSubset: List<Chapter>,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (Int, Int) -> Unit
    ): String {
        val effectiveExportMode = if (exportMode == "ONLINE_STREAM" || exportMode.isBlank()) "SINGLE_EPUB" else exportMode
        val downloadedChapters = mutableListOf<Chapter>()
        val chapterFilePaths = mutableMapOf<Int, String>()
        val exportFormat = ExportFormat.fromString(format)

        val safeTitle = EpubGenerator.getSafeTitle(novel.title)
        val formatDirName = when (exportFormat) {
            ExportFormat.EPUB -> "epubs"
            ExportFormat.PDF -> "pdfs"
            ExportFormat.ODT -> "odts"
            ExportFormat.TXT -> "txts"
        }
        val novelDir = File(File(context.getExternalFilesDir(null), formatDirName), safeTitle)

        val prefs = AppPreferences(context)
        val delayBetweenChapters = prefs.downloadChapterDelayMs

        // Enregistrement initial immédiat dans Room pour permettre la lecture dès le 1er chapitre
        try {
            val existingEntity = novelDao.getSavedNovelByUrl(novel.originalUrl)
            if (existingEntity == null) {
                val initialEntity = SavedNovelEntity(
                    originalUrl = novel.originalUrl,
                    title = novel.title,
                    author = novel.author,
                    coverUrl = novel.coverUrl,
                    synopsis = novel.synopsis,
                    genres = novel.genres.joinToString(", "),
                    totalChapters = novel.chapters.size,
                    lastReadChapterIndex = 0,
                    lastReadPosition = 0,
                    lastReadAt = System.currentTimeMillis(),
                    exportMode = effectiveExportMode,
                    epubFilePath = null
                )
                novelDao.insertSavedNovel(initialEntity)
            }
            val existingChaps = novelDao.getChaptersForNovel(novel.originalUrl)
            if (existingChaps.isEmpty()) {
                val chapterEntities = novel.chapters.map { chap ->
                    ChapterEntity(
                        novelUrl = novel.originalUrl,
                        chapterIndex = chap.index,
                        title = chap.title,
                        url = chap.url,
                        content = chap.content,
                        isDownloaded = chap.content.isNotBlank() &&
                            !chap.content.trimStart().startsWith("Erreur", ignoreCase = true)
                    )
                }
                novelDao.insertChapters(chapterEntities)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }

        val existingDownloadedMap = novelDao.getChaptersForNovel(novel.originalUrl)
            .filter {
                it.isDownloaded &&
                    it.content.isNotBlank() &&
                    !it.content.trimStart().startsWith("Erreur", ignoreCase = true)
            }
            .associateBy { it.chapterIndex }

        if (chaptersSubset.isNotEmpty()) {
            onProgress(0, chaptersSubset.size)
        }

        chaptersSubset.forEachIndexed { i, chapter ->
            yield()
            if (isCancelled()) throw CancellationException("Téléchargement annulé par l'utilisateur")

            val cachedChapter = existingDownloadedMap[chapter.index]
            val cleanContent: String
            var fetchedFromNetwork = false

            if (cachedChapter != null && cachedChapter.content.isNotBlank()) {
                // Reprise intelligente : réutiliser le chapitre déjà présent localement
                cleanContent = cachedChapter.content
            } else {
                fetchedFromNetwork = true
                var validRawContent = ""
                var attempts = 0
                val maxAttempts = 3
                while (attempts < maxAttempts) {
                    if (isCancelled()) throw CancellationException("Téléchargement annulé par l'utilisateur")
                    attempts++
                    try {
                        val candidate = ParserManager.fetchChapterContent(chapter.url, novel.title)
                        if (candidate.isNotBlank() && !candidate.trimStart().startsWith("Erreur", ignoreCase = true)) {
                            validRawContent = candidate
                            break
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (attempts >= maxAttempts) break
                    }
                    if (attempts < maxAttempts) {
                        delay(1000L * attempts)
                    }
                }

                if (isCancelled()) throw CancellationException("Téléchargement annulé par l'utilisateur")
                cleanContent = if (validRawContent.isNotBlank()) {
                    NovelContentCleaner.cleanToPlainText(validRawContent, novel.title)
                } else {
                    ""
                }

                try {
                    novelDao.updateChapterContent(
                        novelUrl = novel.originalUrl,
                        index = chapter.index,
                        content = cleanContent,
                        isDownloaded = cleanContent.isNotBlank()
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }

            if (cleanContent.isNotBlank()) {
                val chapWithContent = chapter.copy(content = cleanContent)
                downloadedChapters.add(chapWithContent)

                if (effectiveExportMode == "SEPARATE_CHAPTERS") {
                    val existingPath = cachedChapter?.filePath
                    val file = if (!existingPath.isNullOrBlank() && File(existingPath).exists()) {
                        File(existingPath)
                    } else {
                        NovelExporter.exportSingleChapter(context, novel, chapWithContent, exportFormat)
                    }
                    chapterFilePaths[chapter.index] = file.absolutePath
                }
            }

            onProgress(i + 1, chaptersSubset.size)

            if (fetchedFromNetwork && delayBetweenChapters > 0L && i < chaptersSubset.size - 1) {
                delay(delayBetweenChapters)
            }
        }

        if (isCancelled()) throw CancellationException("Téléchargement annulé par l'utilisateur")

        if (downloadedChapters.isEmpty()) {
            throw IllegalStateException("Aucun chapitre n'a pu être téléchargé (site protégé ou hors-ligne).")
        }

        val outPath: String = if (effectiveExportMode == "SINGLE_EPUB" || effectiveExportMode == "SINGLE_FILE") {
            val partialNovel = novel.copy(chapters = downloadedChapters)
            val file = NovelExporter.exportNovel(context, partialNovel, exportFormat)
            file.absolutePath
        } else {
            novelDir.absolutePath
        }

        val allChaptersMerged = novel.chapters.map { originalChap ->
            downloadedChapters.find { it.url == originalChap.url } ?: originalChap
        }
        val completeNovelToSave = novel.copy(chapters = allChaptersMerged)
        saveNovelWithChapters(
            novel = completeNovelToSave,
            epubPath = outPath,
            exportMode = effectiveExportMode,
            chapterFilePaths = chapterFilePaths
        )

        return outPath
    }

    suspend fun syncNewChaptersForNovel(
        savedNovel: SavedNovelEntity,
        newChapters: List<Chapter>
    ): Int {
        if (newChapters.isEmpty()) return 0

        val newEntities = mutableListOf<ChapterEntity>()
        val prefs = AppPreferences(context)
        val delayBetweenChapters = prefs.downloadChapterDelayMs

        val detectedFormat = inferExportFormat(savedNovel.epubFilePath)

        for ((idx, chap) in newChapters.withIndex()) {
            yield()
            var validRawContent = ""
            var attempts = 0
            val maxAttempts = 3
            while (attempts < maxAttempts) {
                attempts++
                try {
                    val candidate = ParserManager.fetchChapterContent(chap.url, savedNovel.title)
                    if (candidate.isNotBlank() && !candidate.trimStart().startsWith("Erreur", ignoreCase = true)) {
                        validRawContent = candidate
                        break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (attempts >= maxAttempts) break
                }
                if (attempts < maxAttempts) {
                    delay(1000L * attempts)
                }
            }

            val cleanContent = if (validRawContent.isNotBlank()) {
                NovelContentCleaner.cleanToPlainText(validRawContent, savedNovel.title)
            } else {
                ""
            }
            val downloadedChap = chap.copy(content = cleanContent)

            var singleFilePath: String? = null
            if (savedNovel.exportMode == "SEPARATE_CHAPTERS" && cleanContent.isNotBlank()) {
                val dummyNovel = NovelInfo(
                    title = savedNovel.title,
                    author = savedNovel.author,
                    coverUrl = savedNovel.coverUrl,
                    synopsis = savedNovel.synopsis,
                    genres = savedNovel.genres.split(", ").filter { it.isNotBlank() },
                    chapters = listOf(downloadedChap),
                    originalUrl = savedNovel.originalUrl
                )
                val file = NovelExporter.exportSingleChapter(context, dummyNovel, downloadedChap, detectedFormat)
                singleFilePath = file.absolutePath
            }

            newEntities.add(
                ChapterEntity(
                    novelUrl = savedNovel.originalUrl,
                    chapterIndex = chap.index,
                    title = chap.title,
                    url = chap.url,
                    content = cleanContent,
                    isDownloaded = cleanContent.isNotBlank(),
                    filePath = singleFilePath
                )
            )

            if (delayBetweenChapters > 0L && idx < newChapters.size - 1) {
                delay(delayBetweenChapters)
            }
        }

        novelDao.insertChapters(newEntities)
        val allChapters = novelDao.getChaptersForNovel(savedNovel.originalUrl)
        val newTotal = maxOf(savedNovel.totalChapters + newChapters.size, allChapters.size)

        if (savedNovel.exportMode == "SINGLE_EPUB" || savedNovel.exportMode == "SINGLE_FILE") {
            val allDownloaded = allChapters.filter { it.content.isNotBlank() }.map { entity ->
                Chapter(
                    index = entity.chapterIndex,
                    title = entity.title,
                    url = entity.url,
                    content = entity.content
                )
            }
            val completeNovel = NovelInfo(
                title = savedNovel.title,
                author = savedNovel.author,
                coverUrl = savedNovel.coverUrl,
                synopsis = savedNovel.synopsis,
                genres = savedNovel.genres.split(", ").filter { it.isNotBlank() },
                chapters = allDownloaded,
                originalUrl = savedNovel.originalUrl
            )

            val destFile = savedNovel.epubFilePath
                ?.takeIf { com.nahrahviing.lecteurnovel.data.backup.BackupManager.isPathWithinAllowedAppStorage(context, it) }
                ?.let { File(it) }
            val updatedFile = NovelExporter.exportNovel(context, completeNovel, detectedFormat, destinationFile = destFile)
            novelDao.updateTotalChaptersAndEpub(savedNovel.originalUrl, newTotal, updatedFile.absolutePath)
        } else {
            novelDao.updateTotalChapters(savedNovel.originalUrl, newTotal)
        }

        return newChapters.size
    }

    /**
     * Crée ou récupère l'entrée dédiée « Roman traduit par IA » liée à un roman original.
     * L'original reste totalement intact et indépendant.
     */
    suspend fun ensureAiTranslatedNovel(
        originalNovel: SavedNovelEntity,
        sourceLanguage: SourceLanguage
    ): SavedNovelEntity = withContext(Dispatchers.IO) {
        val aiUrl = SavedNovelEntity.buildAiTranslatedUrl(originalNovel.originalUrl)
        val existing = novelDao.getSavedNovelByUrl(aiUrl)
        if (existing != null) {
            if (existing.totalChapters < originalNovel.totalChapters || existing.sourceLanguage != sourceLanguage.code) {
                val updated = existing.copy(
                    totalChapters = maxOf(existing.totalChapters, originalNovel.totalChapters),
                    sourceLanguage = sourceLanguage.code
                )
                novelDao.insertSavedNovel(updated)
                return@withContext updated
            }
            return@withContext existing
        }

        val safeTitle = EpubGenerator.getSafeTitle(originalNovel.title)
        val folderSlug = LocalModelStorage.buildUniqueNovelFolderSlug(safeTitle, aiUrl)
        val translatedDir = LocalModelStorage.getTranslatedNovelDir(context, folderSlug)
        val newAiNovel = SavedNovelEntity(
            originalUrl = aiUrl,
            title = originalNovel.title,
            author = originalNovel.author,
            coverUrl = originalNovel.coverUrl,
            synopsis = originalNovel.synopsis,
            genres = originalNovel.genres,
            totalChapters = originalNovel.totalChapters,
            lastReadChapterIndex = 0,
            lastReadPosition = 0,
            category = originalNovel.category,
            isFavorite = false,
            epubFilePath = translatedDir.absolutePath,
            exportMode = "SEPARATE_CHAPTERS",
            addedAt = System.currentTimeMillis(),
            lastReadAt = System.currentTimeMillis(),
            isAiTranslated = true,
            sourceNovelUrl = originalNovel.originalUrl,
            sourceLanguage = sourceLanguage.code
        )
        novelDao.insertSavedNovel(newAiNovel)
        newAiNovel
    }

    /**
     * Enregistre d'office un chapitre traduit hors-ligne sur l'appareil (Room + fichier physique
     * dans `translated_ai/<slug>/`) pour la section « Romans traduits par IA ».
     */
    suspend fun saveTranslatedChapterOffline(
        aiNovel: SavedNovelEntity,
        chapterIndex: Int,
        translatedTitle: String,
        translatedContent: String,
        sourceChapterUrl: String,
        qualityScore: Int? = null,
        qualitySummary: String? = null
    ): ChapterEntity = withContext(Dispatchers.IO) {
        val existingDir = aiNovel.epubFilePath?.takeIf { it.isNotBlank() }?.let { File(it) }
        val novelDir = if (existingDir != null) {
            if (!existingDir.exists()) existingDir.mkdirs()
            existingDir
        } else {
            val safeTitle = EpubGenerator.getSafeTitle(aiNovel.title)
            val folderSlug = LocalModelStorage.buildUniqueNovelFolderSlug(safeTitle, aiNovel.originalUrl)
            LocalModelStorage.getTranslatedNovelDir(context, folderSlug)
        }
        val chapterFile = File(novelDir, buildOfflineChapterFileName(chapterIndex))
        chapterFile.writeText("$translatedTitle\n\n$translatedContent", Charsets.UTF_8)

        val existing = novelDao.getChapter(aiNovel.originalUrl, chapterIndex)
        val entity = ChapterEntity(
            id = existing?.id ?: 0L,
            novelUrl = aiNovel.originalUrl,
            chapterIndex = chapterIndex,
            title = translatedTitle,
            url = sourceChapterUrl,
            content = translatedContent,
            isDownloaded = true,
            filePath = chapterFile.absolutePath,
            qualityScore = qualityScore ?: existing?.qualityScore,
            qualitySummary = qualitySummary ?: existing?.qualitySummary
        )
        novelDao.insertChapters(listOf(entity))
        entity
    }

    /**
     * Crée ou récupère l'entrée dédiée « Roman lissé par IA » liée à un roman déjà traduit.
     * Le roman source reste totalement intact et indépendant.
     */
    suspend fun ensureAiPolishedNovel(
        sourceNovel: SavedNovelEntity
    ): SavedNovelEntity = withContext(Dispatchers.IO) {
        val baseUrl = if (sourceNovel.isAiPolished) {
            sourceNovel.sourceNovelUrl ?: SavedNovelEntity.extractSourceUrl(sourceNovel.originalUrl)
        } else {
            sourceNovel.originalUrl
        }
        val polishedUrl = SavedNovelEntity.buildAiPolishedUrl(baseUrl)
        val existing = novelDao.getSavedNovelByUrl(polishedUrl)
        if (existing != null) {
            if (existing.totalChapters < sourceNovel.totalChapters) {
                val updated = existing.copy(
                    totalChapters = maxOf(existing.totalChapters, sourceNovel.totalChapters)
                )
                novelDao.insertSavedNovel(updated)
                return@withContext updated
            }
            return@withContext existing
        }

        val safeTitle = EpubGenerator.getSafeTitle(sourceNovel.title)
        val folderSlug = LocalModelStorage.buildUniqueNovelFolderSlug(safeTitle, polishedUrl)
        val polishedDir = LocalModelStorage.getPolishedNovelDir(context, folderSlug)
        val newPolishedNovel = SavedNovelEntity(
            originalUrl = polishedUrl,
            title = sourceNovel.title,
            author = sourceNovel.author,
            coverUrl = sourceNovel.coverUrl,
            synopsis = sourceNovel.synopsis,
            genres = sourceNovel.genres,
            totalChapters = sourceNovel.totalChapters,
            lastReadChapterIndex = 0,
            lastReadPosition = 0,
            category = sourceNovel.category,
            isFavorite = false,
            epubFilePath = polishedDir.absolutePath,
            exportMode = "SEPARATE_CHAPTERS",
            addedAt = System.currentTimeMillis(),
            lastReadAt = System.currentTimeMillis(),
            isAiTranslated = false,
            isAiPolished = true,
            sourceNovelUrl = baseUrl,
            sourceLanguage = "FR"
        )
        novelDao.insertSavedNovel(newPolishedNovel)
        newPolishedNovel
    }

    /**
     * Enregistre d'office un chapitre lissé hors-ligne sur l'appareil (Room + fichier physique
     * dans `polished_ai/<slug>/`) pour la section « Romans lissés par IA ».
     */
    suspend fun savePolishedChapterOffline(
        polishedNovel: SavedNovelEntity,
        chapterIndex: Int,
        polishedTitle: String,
        polishedContent: String,
        sourceChapterUrl: String,
        qualityScore: Int? = null,
        qualitySummary: String? = null
    ): ChapterEntity = withContext(Dispatchers.IO) {
        val existingDir = polishedNovel.epubFilePath?.takeIf { it.isNotBlank() }?.let { File(it) }
        val novelDir = if (existingDir != null) {
            if (!existingDir.exists()) existingDir.mkdirs()
            existingDir
        } else {
            val safeTitle = EpubGenerator.getSafeTitle(polishedNovel.title)
            val folderSlug = LocalModelStorage.buildUniqueNovelFolderSlug(safeTitle, polishedNovel.originalUrl)
            LocalModelStorage.getPolishedNovelDir(context, folderSlug)
        }
        val chapterFile = File(novelDir, buildOfflineChapterFileName(chapterIndex))
        chapterFile.writeText("$polishedTitle\n\n$polishedContent", Charsets.UTF_8)

        val existing = novelDao.getChapter(polishedNovel.originalUrl, chapterIndex)
        val entity = ChapterEntity(
            id = existing?.id ?: 0L,
            novelUrl = polishedNovel.originalUrl,
            chapterIndex = chapterIndex,
            title = polishedTitle,
            url = sourceChapterUrl,
            content = polishedContent,
            isDownloaded = true,
            filePath = chapterFile.absolutePath,
            qualityScore = qualityScore ?: existing?.qualityScore,
            qualitySummary = qualitySummary ?: existing?.qualitySummary
        )
        novelDao.insertChapters(listOf(entity))
        entity
    }

    suspend fun getNovelStorageSizeBytes(novel: SavedNovelEntity): Long = withContext(Dispatchers.IO) {
        val countedPaths = mutableSetOf<String>()
        var totalBytes = 0L

        fun accumulateFileOrDir(file: File) {
            if (!file.exists()) return
            if (file.isDirectory) {
                file.walkTopDown().filter { it.isFile }.forEach { child ->
                    val key = runCatching { child.canonicalPath }.getOrDefault(child.absolutePath)
                    if (countedPaths.add(key)) {
                        totalBytes += child.length()
                    }
                }
            } else {
                val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                if (countedPaths.add(key)) {
                    totalBytes += file.length()
                }
            }
        }

        val safeTitle = EpubGenerator.getSafeTitle(novel.title)
        val uniqueSlug = LocalModelStorage.buildUniqueNovelFolderSlug(safeTitle, novel.originalUrl)

        novel.epubFilePath?.let { path ->
            accumulateFileOrDir(File(path))
        }

        if (novel.isAiTranslated) {
            accumulateFileOrDir(File(LocalModelStorage.getTranslatedAiRootDir(context), uniqueSlug))
        } else if (novel.isAiPolished) {
            accumulateFileOrDir(File(LocalModelStorage.getPolishedAiRootDir(context), uniqueSlug))
        } else if (safeTitle.isNotBlank()) {
            for (sub in listOf("epubs", "pdfs", "odts", "txts")) {
                accumulateFileOrDir(File(File(context.getExternalFilesDir(null), sub), safeTitle))
                accumulateFileOrDir(File(File(context.getExternalFilesDir(null), sub), "$safeTitle.${sub.dropLast(1)}"))
            }
        }

        val chapters = novelDao.getChapterSummariesForNovel(novel.originalUrl)
        for (chap in chapters) {
            chap.filePath?.let { p ->
                accumulateFileOrDir(File(p))
            }
        }

        if (novel.coverUrl.startsWith("file://")) {
            val coverPath = novel.coverUrl.removePrefix("file://")
            if (com.nahrahviing.lecteurnovel.data.backup.BackupManager.isPathWithinAllowedAppStorage(context, coverPath)) {
                accumulateFileOrDir(File(coverPath))
            }
        }

        totalBytes
    }

    suspend fun deleteNovelFiles(novel: SavedNovelEntity): Long = withContext(Dispatchers.IO) {
        val deletedPaths = mutableSetOf<String>()
        var freedBytes = 0L
        val allowedDirs = com.nahrahviing.lecteurnovel.data.backup.BackupManager.getAllowedAppStorageDirs(context)

        fun deleteFileOrDir(file: File) {
            if (!file.exists()) return
            if (!com.nahrahviing.lecteurnovel.data.backup.BackupManager.isPathWithinAllowedDirs(file.path, allowedDirs)) {
                return
            }
            if (file.isDirectory) {
                file.walkTopDown().filter { it.isFile }.forEach { child ->
                    val key = runCatching { child.canonicalPath }.getOrDefault(child.absolutePath)
                    if (deletedPaths.add(key)) {
                        freedBytes += child.length()
                    }
                }
                file.deleteRecursively()
            } else {
                val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                if (deletedPaths.add(key)) {
                    freedBytes += file.length()
                }
                file.delete()
            }
        }

        val safeTitle = EpubGenerator.getSafeTitle(novel.title)
        val uniqueSlug = LocalModelStorage.buildUniqueNovelFolderSlug(safeTitle, novel.originalUrl)

        novel.epubFilePath?.let { path ->
            deleteFileOrDir(File(path))
        }

        if (novel.isAiTranslated) {
            deleteFileOrDir(File(LocalModelStorage.getTranslatedAiRootDir(context), uniqueSlug))
        } else if (novel.isAiPolished) {
            deleteFileOrDir(File(LocalModelStorage.getPolishedAiRootDir(context), uniqueSlug))
        } else if (safeTitle.isNotBlank()) {
            for (sub in listOf("epubs", "pdfs", "odts", "txts")) {
                deleteFileOrDir(File(File(context.getExternalFilesDir(null), sub), safeTitle))
                deleteFileOrDir(File(File(context.getExternalFilesDir(null), sub), "$safeTitle.${sub.dropLast(1)}"))
            }
        }

        val chapters = novelDao.getChapterSummariesForNovel(novel.originalUrl)
        for (chap in chapters) {
            chap.filePath?.let { p ->
                deleteFileOrDir(File(p))
            }
        }

        // Supprimer la couverture locale dans epub_covers/ si aucun autre roman ne la référence
        if (novel.coverUrl.startsWith("file://")) {
            val coverPath = novel.coverUrl.removePrefix("file://")
            val otherRefs = novelDao.getAllSavedNovelsList()
                .any { it.originalUrl != novel.originalUrl && it.coverUrl == novel.coverUrl }
            if (!otherRefs) {
                deleteFileOrDir(File(coverPath))
            }
        }

        if (!novel.isAiDerived) {
            novelDao.updateTotalChaptersAndEpub(novel.originalUrl, novel.totalChapters, null)
        }
        freedBytes
    }

    suspend fun deleteNovelAndAllFiles(novel: SavedNovelEntity): Long {
        val freedBytes = deleteNovelFiles(novel)
        deleteNovel(novel.originalUrl)
        return freedBytes
    }

    suspend fun exportSavedNovel(
        novel: SavedNovelEntity,
        format: ExportFormat,
        destinationFile: File? = null
    ): File {
        val chapters = novelDao.getChaptersForNovel(novel.originalUrl)
        val modelChapters = chapters.map { entity ->
            Chapter(
                index = entity.chapterIndex,
                title = entity.title,
                url = entity.url,
                content = entity.content
            )
        }

        val novelInfo = NovelInfo(
            title = novel.title,
            author = novel.author,
            coverUrl = novel.coverUrl,
            synopsis = novel.synopsis,
            genres = novel.genres.split(", ").filter { it.isNotBlank() },
            chapters = modelChapters,
            originalUrl = novel.originalUrl
        )

        return NovelExporter.exportNovel(context, novelInfo, format, destinationFile)
    }

    /**
     * Enregistre un volume EPUB déjà parsé dans la bibliothèque Room.
     * Supporte deux modes :
     * - [com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping.MERGE_INTO_ONE_NOVEL] :
     *   regroupe tous les volumes d'une série sous une seule entrée (sans dupliquer un volume déjà importé).
     * - [com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping.SEPARATE_NOVEL_PER_VOLUME] :
     *   crée un livre distinct par volume EPUB.
     */
    suspend fun importParsedEpubVolume(
        parsedBook: com.nahrahviing.lecteurnovel.data.epub.ParsedEpubBook,
        epubFile: File,
        volumeUrl: String,
        volumeLabel: String,
        seriesTitle: String,
        seriesUrl: String,
        fallbackAuthor: String = "",
        fallbackCoverUrl: String = "",
        fallbackSynopsis: String = "",
        fallbackGenres: List<String> = emptyList(),
        grouping: com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping =
            com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping.MERGE_INTO_ONE_NOVEL
    ): SavedNovelEntity = withContext(Dispatchers.IO) {
        val isMerged = grouping == com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping.MERGE_INTO_ONE_NOVEL
        val novelUrl = if (isMerged) seriesUrl else volumeUrl

        val savedCoverUrl = parsedBook.coverBytes?.let { bytes ->
            com.nahrahviing.lecteurnovel.data.epub.EpubImporter.saveCoverLocally(
                context = context,
                coverBytes = bytes,
                extension = parsedBook.coverExtension,
                uniqueKey = novelUrl
            )
        } ?: fallbackCoverUrl

        val resolvedAuthor = parsedBook.author
            .takeIf { it.isNotBlank() && !it.equals("Auteur inconnu", ignoreCase = true) }
            ?: fallbackAuthor.ifBlank { "Auteur inconnu" }
        val resolvedSynopsis = parsedBook.synopsis.ifBlank { fallbackSynopsis }
        val resolvedGenres = (parsedBook.genres.ifEmpty { fallbackGenres }).distinct().joinToString(", ")

        val existing = novelDao.getSavedNovelByUrl(novelUrl)

        if (isMerged && existing != null) {
            val existingChapters = novelDao.getChaptersForNovel(novelUrl)
            // Retirer les anciens chapitres du même volume en cas de ré-importation
            val volumePrefix = "$volumeUrl#epub_ch_"
            val retainedChapters = existingChapters.filterNot { it.url.startsWith(volumePrefix) }
            val shortVolTag = extractShortVolumeTag(volumeLabel)

            val newChapterEntities = parsedBook.chapters.mapIndexed { idx, ch ->
                val displayTitle = if (shortVolTag.isNotBlank() && !ch.title.contains(shortVolTag, ignoreCase = true)) {
                    "[$shortVolTag] ${ch.title}"
                } else {
                    ch.title
                }
                ChapterEntity(
                    novelUrl = novelUrl,
                    chapterIndex = retainedChapters.size + idx + 1,
                    title = displayTitle,
                    url = "$volumePrefix${idx + 1}",
                    content = ch.content,
                    isDownloaded = true,
                    filePath = epubFile.absolutePath
                )
            }

            val allChaptersReindexed = (retainedChapters + newChapterEntities).mapIndexed { i, ch ->
                ch.copy(id = 0, chapterIndex = i + 1)
            }

            val updatedNovel = existing.copy(
                title = existing.title.ifBlank { seriesTitle.ifBlank { parsedBook.title } },
                author = if (existing.author.isBlank() || existing.author == "Auteur inconnu") resolvedAuthor else existing.author,
                coverUrl = existing.coverUrl.ifBlank { savedCoverUrl },
                synopsis = existing.synopsis.ifBlank { resolvedSynopsis },
                genres = existing.genres.ifBlank { resolvedGenres },
                totalChapters = allChaptersReindexed.size,
                epubFilePath = epubFile.absolutePath,
                exportMode = "IMPORTED_EPUB_SERIES",
                sourceLanguage = existing.sourceLanguage ?: parsedBook.language?.uppercase(Locale.ROOT)?.take(2)
            )
            novelDao.insertSavedNovel(updatedNovel)
            novelDao.replaceChaptersForNovel(novelUrl, allChaptersReindexed)
            return@withContext updatedNovel
        }

        val finalTitle = if (isMerged) {
            seriesTitle.ifBlank { parsedBook.title }
        } else {
            parsedBook.title.ifBlank { volumeLabel }
        }
        val shortVolTag = if (isMerged) extractShortVolumeTag(volumeLabel) else ""

        val chapterEntities = parsedBook.chapters.mapIndexed { idx, ch ->
            val displayTitle = if (shortVolTag.isNotBlank() && !ch.title.contains(shortVolTag, ignoreCase = true)) {
                "[$shortVolTag] ${ch.title}"
            } else {
                ch.title
            }
            ChapterEntity(
                novelUrl = novelUrl,
                chapterIndex = idx + 1,
                title = displayTitle,
                url = "$volumeUrl#epub_ch_${idx + 1}",
                content = ch.content,
                isDownloaded = true,
                filePath = epubFile.absolutePath
            )
        }

        val entity = SavedNovelEntity(
            originalUrl = novelUrl,
            title = finalTitle,
            author = resolvedAuthor,
            coverUrl = existing?.coverUrl?.ifBlank { savedCoverUrl } ?: savedCoverUrl,
            synopsis = resolvedSynopsis,
            genres = resolvedGenres,
            totalChapters = chapterEntities.size,
            lastReadChapterIndex = existing?.lastReadChapterIndex ?: 0,
            lastReadPosition = existing?.lastReadPosition ?: 0,
            category = existing?.category ?: "Light Novels",
            isFavorite = existing?.isFavorite ?: false,
            epubFilePath = epubFile.absolutePath,
            exportMode = if (isMerged) "IMPORTED_EPUB_SERIES" else "IMPORTED_EPUB",
            addedAt = existing?.addedAt ?: System.currentTimeMillis(),
            lastReadAt = existing?.lastReadAt ?: System.currentTimeMillis(),
            sourceLanguage = parsedBook.language?.uppercase(Locale.ROOT)?.take(2)
        )
        novelDao.insertSavedNovel(entity)
        novelDao.replaceChaptersForNovel(novelUrl, chapterEntities)
        entity
    }

    /**
     * Importe un fichier `.epub` local sélectionné par l'utilisateur via le sélecteur système (SAF).
     */
    suspend fun importLocalEpubFromUri(
        uri: android.net.Uri,
        displayName: String,
        seriesTitleOverride: String? = null,
        seriesUrlOverride: String? = null,
        grouping: com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping =
            com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping.SEPARATE_NOVEL_PER_VOLUME
    ): Pair<SavedNovelEntity, Int> = withContext(Dispatchers.IO) {
        val outDir = File(context.getExternalFilesDir(null), "imported_epubs")
        if (!outDir.exists()) outDir.mkdirs()

        val cleanName = displayName.substringAfterLast('/').ifBlank { "livre_${System.currentTimeMillis()}.epub" }
        val safeBase = EpubGenerator.getSafeTitle(cleanName.substringBeforeLast('.'))
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(uri.toString().toByteArray(Charsets.UTF_8))
            .take(6)
            .joinToString("") { "%02x".format(it) }
        val localFile = File(outDir, "${safeBase}_$hash.epub")

        context.contentResolver.openInputStream(uri)?.use { input ->
            localFile.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: throw IllegalStateException("Impossible de lire le fichier sélectionné.")

        val parsed = com.nahrahviing.lecteurnovel.data.epub.EpubImporter.parseEpubFile(
            epubFile = localFile,
            fallbackTitle = cleanName.substringBeforeLast('.')
        )
        if (parsed.chapters.isEmpty()) {
            localFile.delete()
            throw IllegalStateException("Aucun chapitre lisible trouvé dans « $cleanName ».")
        }

        val volumeUrl = "local_epub://$safeBase/$hash"
        val resolvedSeriesTitle = seriesTitleOverride?.takeIf { it.isNotBlank() }
            ?: com.nahrahviing.lecteurnovel.data.epub.EpubSiteDetector.guessSeriesTitleFromVolumeName(parsed.title)
        val resolvedSeriesUrl = seriesUrlOverride?.takeIf { it.isNotBlank() }
            ?: "local_epub://series/${EpubGenerator.getSafeTitle(resolvedSeriesTitle)}"

        val saved = importParsedEpubVolume(
            parsedBook = parsed,
            epubFile = localFile,
            volumeUrl = volumeUrl,
            volumeLabel = cleanName.substringBeforeLast('.'),
            seriesTitle = resolvedSeriesTitle,
            seriesUrl = resolvedSeriesUrl,
            grouping = grouping
        )
        saved to parsed.chapters.size
    }

    private fun inferExportFormat(filePath: String?): ExportFormat {
        val lower = filePath?.lowercase(Locale.ROOT) ?: return ExportFormat.EPUB
        return when {
            lower.endsWith(".pdf") || lower.contains("/pdfs/") -> ExportFormat.PDF
            lower.endsWith(".odt") || lower.contains("/odts/") -> ExportFormat.ODT
            lower.endsWith(".txt") || lower.contains("/txts/") -> ExportFormat.TXT
            else -> ExportFormat.EPUB
        }
    }

    private fun extractShortVolumeTag(volumeLabel: String): String {
        val match = Regex("""(?i)\b(?:vol(?:ume)?\.?|tome|v)\s*(\d+(?:\.\d+)?)""").find(volumeLabel)
        if (match != null) {
            return "Vol. ${match.groupValues[1]}"
        }
        return ""
    }
}
