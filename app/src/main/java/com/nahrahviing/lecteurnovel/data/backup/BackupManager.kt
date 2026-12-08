package com.nahrahviing.lecteurnovel.data.backup

import android.content.Context
import com.nahrahviing.lecteurnovel.data.local.BookmarkEntity
import com.nahrahviing.lecteurnovel.data.local.ChapterEntity
import com.nahrahviing.lecteurnovel.data.local.DailyReadingEntity
import com.nahrahviing.lecteurnovel.data.local.NovelDao
import com.nahrahviing.lecteurnovel.data.local.NovelGlossaryEntryEntity
import com.nahrahviing.lecteurnovel.data.local.ReadingStatEntity
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.data.local.TranslationDao
import com.nahrahviing.lecteurnovel.data.epub.EpubGenerator
import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicParserManager
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import com.nahrahviing.lecteurnovel.data.translation.LocalModelStorage
import com.nahrahviing.lecteurnovel.util.AppPreferences
import com.nahrahviing.lecteurnovel.util.UpdatePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BackupManager @Inject constructor(
    private val novelDao: NovelDao,
    private val translationDao: TranslationDao
) {

    companion object {
        private val backupJson = Json {
            prettyPrint = false
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private fun buildValidationResult(backup: LibraryBackup): BackupValidationResult {
            return if (backup.novels.isEmpty() && backup.preferences == null && backup.bookmarks.isEmpty() && backup.readingStats.isEmpty()) {
                BackupValidationResult(
                    isValid = false,
                    errorMessage = "Le fichier JSON ne contient aucune donnée de bibliothèque valide."
                )
            } else {
                BackupValidationResult(
                    isValid = true,
                    backup = backup,
                    novelsCount = backup.novels.size,
                    bookmarksCount = backup.bookmarks.size,
                    readingStatsCount = backup.readingStats.size,
                    exportedDateFormatted = backup.exportedAtFormatted.ifBlank { "Inconnue" }
                )
            }
        }

        /**
         * Valide le contenu JSON d'un fichier de sauvegarde et retourne un aperçu.
         */
        fun parseAndValidateBackupJson(jsonString: String): BackupValidationResult {
            return try {
                buildValidationResult(backupJson.decodeFromString<LibraryBackup>(jsonString))
            } catch (e: Exception) {
                BackupValidationResult(
                    isValid = false,
                    errorMessage = "Format de fichier non valide : ${e.localizedMessage ?: "Erreur de syntaxe JSON"}"
                )
            }
        }

        /**
         * Décode et valide un flux JSON sans dupliquer l'intégralité du texte brut en RAM.
         */
        @OptIn(ExperimentalSerializationApi::class)
        fun parseAndValidateBackupStream(inputStream: InputStream): BackupValidationResult {
            return try {
                buildValidationResult(backupJson.decodeFromStream<LibraryBackup>(inputStream))
            } catch (e: Exception) {
                BackupValidationResult(
                    isValid = false,
                    errorMessage = "Format de fichier non valide : ${e.localizedMessage ?: "Erreur de syntaxe JSON"}"
                )
            }
        }

        private val ALLOWED_EXTERNAL_SUBDIRS = listOf(
            "epubs", "pdfs", "odts", "txts", "imported_epubs", "translated_ai", "polished_ai"
        )

        /**
         * Vérifie qu'un chemin pointe strictement à l'intérieur d'un des dossiers autorisés
         * (et jamais sur le dossier racine lui-même).
         */
        fun isPathWithinAllowedDirs(rawPath: String?, allowedDirs: List<File>): Boolean {
            if (rawPath.isNullOrBlank()) return false
            val targetCanonical = runCatching { File(rawPath).canonicalFile }.getOrNull() ?: return false
            return allowedDirs.any { dir ->
                val dirCanonical = runCatching { dir.canonicalFile }.getOrNull() ?: return@any false
                val prefix = dirCanonical.path.trimEnd(File.separatorChar) + File.separator
                targetCanonical.path.startsWith(prefix)
            }
        }

        /**
         * Liste des sous-dossiers de stockage applicatif autorisés pour les fichiers de romans/couvertures.
         */
        fun getAllowedAppStorageDirs(context: Context): List<File> {
            val dirs = mutableListOf<File>()
            context.getExternalFilesDir(null)?.let { extRoot ->
                for (sub in ALLOWED_EXTERNAL_SUBDIRS) {
                    dirs.add(File(extRoot, sub))
                }
            }
            dirs.add(File(context.filesDir, "epubs"))
            dirs.add(File(context.filesDir, "epub_covers"))
            return dirs
        }

        /**
         * Vérifie qu'un chemin de fichier issu d'une sauvegarde ou de Room reste confiné
         * dans le stockage dédié de l'application.
         */
        fun isPathWithinAllowedAppStorage(context: Context, rawPath: String?): Boolean {
            return isPathWithinAllowedDirs(rawPath, getAllowedAppStorageDirs(context))
        }
    }

    /**
     * Exporte l'ensemble de la bibliothèque, de la progression et de la configuration au format JSON.
     */
    suspend fun createLibraryBackup(context: Context): LibraryBackup = withContext(Dispatchers.IO) {
        val savedNovels = novelDao.getAllSavedNovelsList()
        val backupNovels = savedNovels.map { novel ->
            val chapters = novelDao.getChaptersForNovel(novel.originalUrl)
            BackupNovel(
                originalUrl = novel.originalUrl,
                title = novel.title,
                author = novel.author,
                coverUrl = novel.coverUrl,
                synopsis = novel.synopsis,
                genres = novel.genres,
                totalChapters = novel.totalChapters,
                lastReadChapterIndex = novel.lastReadChapterIndex,
                lastReadPosition = novel.lastReadPosition,
                category = novel.category,
                isFavorite = novel.isFavorite,
                exportMode = novel.exportMode,
                epubFilePath = novel.epubFilePath,
                addedAt = novel.addedAt,
                lastReadAt = novel.lastReadAt,
                isAiTranslated = novel.isAiTranslated,
                isAiPolished = novel.isAiPolished,
                sourceNovelUrl = novel.sourceNovelUrl,
                sourceLanguage = novel.sourceLanguage,
                chapters = chapters.map { ch ->
                    BackupChapter(
                        chapterIndex = ch.chapterIndex,
                        title = ch.title,
                        url = ch.url,
                        isDownloaded = ch.isDownloaded,
                        filePath = ch.filePath,
                        content = ch.content.takeIf { novel.isAiDerived && it.isNotBlank() }
                    )
                }
            )
        }

        val allBookmarks = novelDao.getAllBookmarks().map { b ->
            BackupBookmark(
                novelUrl = b.novelUrl,
                chapterIndex = b.chapterIndex,
                chapterTitle = b.chapterTitle,
                snippet = b.snippet,
                scrollPosition = b.scrollPosition,
                createdAt = b.createdAt
            )
        }

        val allStats = novelDao.getAllReadingStats().map { s ->
            BackupReadingStat(
                novelUrl = s.novelUrl,
                totalReadingTimeMinutes = s.totalReadingTimeMinutes,
                chaptersCompleted = s.chaptersCompleted,
                maxChapterReached = s.maxChapterReached,
                lastSessionDate = s.lastSessionDate
            )
        }

        val allDailyReading = novelDao.getAllDailyReading().map { d ->
            BackupDailyReading(
                dateIso = d.dateIso,
                minutesRead = d.minutesRead,
                chaptersRead = d.chaptersRead
            )
        }

        val appPrefs = AppPreferences(context)
        val backupPrefs = BackupPreferences(
            readerFontSize = appPrefs.readerFontSize,
            readerLineHeight = appPrefs.readerLineHeight,
            readerHorizontalPadding = appPrefs.readerHorizontalPadding,
            readerVerticalPadding = appPrefs.readerVerticalPadding,
            readerFontMode = appPrefs.readerFontMode,
            readerThemeMode = appPrefs.readerThemeMode,
            keepScreenOn = appPrefs.keepScreenOn,
            autoScrollSpeed = appPrefs.autoScrollSpeed,
            autoUpdateEnabled = UpdatePreferences.isAutoUpdateEnabled(context),
            isPagedReadingMode = appPrefs.isPagedReadingMode,
            customCategories = appPrefs.customCategories.toList(),
            downloadChapterDelayMs = appPrefs.downloadChapterDelayMs,
            autoDownloadOnRestore = appPrefs.autoDownloadOnRestore,
            wifiOnlyModelDownload = appPrefs.wifiOnlyModelDownload,
            aiMemoryPolicy = appPrefs.aiMemoryPolicy,
            aiQualityProfile = appPrefs.aiQualityProfile
        )

        val customParserJsons = mutableListOf<String>()
        try {
            val customDir = File(context.filesDir, "custom_parsers")
            if (customDir.exists()) {
                customDir.listFiles()?.forEach { file ->
                    if (file.name.endsWith(".json")) {
                        customParserJsons.add(file.readText())
                    }
                }
            }
        } catch (_: Exception) {
        }

        val allGlossaryEntries = translationDao.getAllGlossaryEntries().map { g ->
            BackupGlossaryEntry(
                novelUrl = g.novelUrl,
                sourceTerm = g.sourceTerm,
                targetTerm = g.targetTerm,
                entryType = g.entryType,
                note = g.note,
                sourceLanguage = g.sourceLanguage,
                isLockedByUser = g.isLockedByUser,
                updatedAt = g.updatedAt
            )
        }

        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val formattedDate = sdf.format(Date())

        LibraryBackup(
            version = 3,
            appName = "LN lecteurFR",
            exportedAtTimestamp = System.currentTimeMillis(),
            exportedAtFormatted = formattedDate,
            totalNovelsCount = backupNovels.size,
            novels = backupNovels,
            bookmarks = allBookmarks,
            readingStats = allStats,
            dailyReading = allDailyReading,
            preferences = backupPrefs,
            customParsers = customParserJsons,
            glossaryEntries = allGlossaryEntries
        )
    }

    suspend fun exportBackupToJsonString(context: Context): String = withContext(Dispatchers.IO) {
        val backup = createLibraryBackup(context)
        backupJson.encodeToString(backup)
    }

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun exportBackupToStream(context: Context, outputStream: OutputStream) = withContext(Dispatchers.IO) {
        val backup = createLibraryBackup(context)
        backupJson.encodeToStream(backup, outputStream)
    }

    suspend fun exportBackupToCacheFile(context: Context): File = withContext(Dispatchers.IO) {
        val fileDateFormat = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault())
        val fileName = "ln_lecteurfr_backup_${fileDateFormat.format(Date())}.json"

        val file = File(context.cacheDir, fileName)
        file.outputStream().buffered().use { out ->
            exportBackupToStream(context, out)
        }
        file
    }

    fun validateBackupJson(jsonString: String): BackupValidationResult =
        parseAndValidateBackupJson(jsonString)

    fun validateBackupStream(inputStream: InputStream): BackupValidationResult =
        parseAndValidateBackupStream(inputStream)

    /**
     * Restaure l'ensemble de la bibliothèque et des réglages depuis un objet LibraryBackup
     * sans dupliquer les chapitres/signets et sans marquer comme téléchargés des chapitres absents localement.
     */
    suspend fun restoreLibrary(context: Context, backup: LibraryBackup): RestoreResult = withContext(Dispatchers.IO) {
        try {
            var restoredNovels = 0
            val restoredNovelUrls = mutableListOf<String>()
            var restoredBookmarks = 0

            val allowedStorageDirs = getAllowedAppStorageDirs(context)

            // 1. Restaurer les romans
            for (bn in backup.novels) {
                val existing = novelDao.getSavedNovelByUrl(bn.originalUrl)
                val validLocalEpubPath = bn.epubFilePath?.takeIf { path ->
                    isPathWithinAllowedDirs(path, allowedStorageDirs) &&
                        File(path).let { it.exists() && (it.isDirectory || it.length() > 0L) }
                }
                val validExistingEpubPath = existing?.epubFilePath?.takeIf { path ->
                    isPathWithinAllowedDirs(path, allowedStorageDirs) && File(path).exists()
                }

                val isAiNovel = (existing?.isAiTranslated == true || bn.isAiTranslated) ||
                    (existing?.isAiPolished == true || bn.isAiPolished)
                val isAiPolished = existing?.isAiPolished == true || bn.isAiPolished
                val aiNovelDir: File? = if (isAiNovel) {
                    val existingPath = validExistingEpubPath ?: validLocalEpubPath
                    if (existingPath != null) {
                        File(existingPath).also { if (!it.exists()) it.mkdirs() }
                    } else {
                        val safeTitle = EpubGenerator.getSafeTitle(bn.title.ifBlank { existing?.title.orEmpty() })
                        val folderSlug = LocalModelStorage.buildUniqueNovelFolderSlug(safeTitle, bn.originalUrl)
                        if (isAiPolished) {
                            LocalModelStorage.getPolishedNovelDir(context, folderSlug)
                        } else {
                            LocalModelStorage.getTranslatedNovelDir(context, folderSlug)
                        }
                    }
                } else {
                    null
                }

                val targetNovel = if (existing != null) {
                    existing.copy(
                        title = bn.title.ifBlank { existing.title },
                        author = bn.author.ifBlank { existing.author },
                        coverUrl = bn.coverUrl.ifBlank { existing.coverUrl },
                        synopsis = bn.synopsis.ifBlank { existing.synopsis },
                        genres = bn.genres.ifBlank { existing.genres },
                        totalChapters = maxOf(existing.totalChapters, bn.totalChapters),
                        lastReadChapterIndex = maxOf(existing.lastReadChapterIndex, bn.lastReadChapterIndex),
                        lastReadPosition = if (bn.lastReadChapterIndex >= existing.lastReadChapterIndex) bn.lastReadPosition else existing.lastReadPosition,
                        category = if (bn.category.isNotBlank() && bn.category != "Général") bn.category else existing.category,
                        isFavorite = existing.isFavorite || bn.isFavorite,
                        exportMode = if (isAiNovel) "SEPARATE_CHAPTERS" else bn.exportMode.ifBlank { existing.exportMode },
                        epubFilePath = aiNovelDir?.absolutePath ?: validExistingEpubPath ?: validLocalEpubPath,
                        lastReadAt = maxOf(existing.lastReadAt, bn.lastReadAt),
                        isAiTranslated = existing.isAiTranslated || bn.isAiTranslated,
                        isAiPolished = existing.isAiPolished || bn.isAiPolished,
                        sourceNovelUrl = existing.sourceNovelUrl ?: bn.sourceNovelUrl,
                        sourceLanguage = existing.sourceLanguage ?: bn.sourceLanguage
                    )
                } else {
                    SavedNovelEntity(
                        originalUrl = bn.originalUrl,
                        title = bn.title,
                        author = bn.author,
                        coverUrl = bn.coverUrl,
                        synopsis = bn.synopsis,
                        genres = bn.genres,
                        totalChapters = bn.totalChapters,
                        lastReadChapterIndex = bn.lastReadChapterIndex,
                        lastReadPosition = bn.lastReadPosition,
                        category = bn.category,
                        isFavorite = bn.isFavorite,
                        exportMode = when {
                            isAiNovel -> "SEPARATE_CHAPTERS"
                            validLocalEpubPath != null -> bn.exportMode
                            else -> "ONLINE_STREAM"
                        },
                        epubFilePath = aiNovelDir?.absolutePath ?: validLocalEpubPath,
                        addedAt = if (bn.addedAt > 0) bn.addedAt else System.currentTimeMillis(),
                        lastReadAt = bn.lastReadAt,
                        isAiTranslated = bn.isAiTranslated,
                        isAiPolished = bn.isAiPolished,
                        sourceNovelUrl = bn.sourceNovelUrl,
                        sourceLanguage = bn.sourceLanguage
                    )
                }
                novelDao.insertSavedNovel(targetNovel)

                // Restaurer les chapitres en dédupliquant et en recréant les fichiers hors-ligne des romans IA
                if (bn.chapters.isNotEmpty()) {
                    val existingChapters = novelDao.getChaptersForNovel(bn.originalUrl).associateBy { it.chapterIndex }
                    val chapterEntities = bn.chapters
                        .distinctBy { it.chapterIndex }
                        .map { ch ->
                            val ex = existingChapters[ch.chapterIndex]
                            val restoredContent = when {
                                !ex?.content.isNullOrBlank() -> ex!!.content
                                !ch.content.isNullOrBlank() -> ch.content
                                else -> ""
                            }
                            var validFilePath = ex?.filePath?.takeIf { path ->
                                isPathWithinAllowedDirs(path, allowedStorageDirs) && File(path).exists()
                            }
                            if (validFilePath == null && isAiNovel && aiNovelDir != null && restoredContent.isNotBlank()) {
                                val restoredFile = File(
                                    aiNovelDir,
                                    NovelRepository.buildOfflineChapterFileName(ch.chapterIndex)
                                )
                                runCatching {
                                    restoredFile.writeText("${ch.title}\n\n$restoredContent", Charsets.UTF_8)
                                    validFilePath = restoredFile.absolutePath
                                }
                            }
                            ChapterEntity(
                                id = ex?.id ?: 0L,
                                novelUrl = bn.originalUrl,
                                chapterIndex = ch.chapterIndex,
                                title = ch.title,
                                url = ch.url,
                                content = restoredContent,
                                isDownloaded = restoredContent.isNotBlank(),
                                filePath = validFilePath
                            )
                        }
                    novelDao.insertChapters(chapterEntities)
                }

                restoredNovels++
                restoredNovelUrls.add(targetNovel.originalUrl)
            }

            // 2. Restaurer les signets en évitant les doublons
            if (backup.bookmarks.isNotEmpty()) {
                val existingBookmarkKeys = novelDao.getAllBookmarks()
                    .map { Triple(it.novelUrl, it.chapterIndex, it.scrollPosition) to it.snippet }
                    .toSet()

                val newBookmarks = backup.bookmarks
                    .distinctBy { Triple(it.novelUrl, it.chapterIndex, it.scrollPosition) to it.snippet }
                    .filter { b -> (Triple(b.novelUrl, b.chapterIndex, b.scrollPosition) to b.snippet) !in existingBookmarkKeys }
                    .map { b ->
                        BookmarkEntity(
                            novelUrl = b.novelUrl,
                            chapterIndex = b.chapterIndex,
                            chapterTitle = b.chapterTitle,
                            snippet = b.snippet,
                            scrollPosition = b.scrollPosition,
                            createdAt = if (b.createdAt > 0) b.createdAt else System.currentTimeMillis()
                        )
                    }
                if (newBookmarks.isNotEmpty()) {
                    novelDao.insertBookmarks(newBookmarks)
                    restoredBookmarks = newBookmarks.size
                }
            }

            // 3. Restaurer les statistiques de lecture par roman
            var restoredStats = 0
            if (backup.readingStats.isNotEmpty()) {
                val statEntities = backup.readingStats.map { s ->
                    val existing = novelDao.getReadingStats(s.novelUrl)
                    ReadingStatEntity(
                        novelUrl = s.novelUrl,
                        totalReadingTimeMinutes = maxOf(existing?.totalReadingTimeMinutes ?: 0L, s.totalReadingTimeMinutes),
                        chaptersCompleted = maxOf(existing?.chaptersCompleted ?: 0, s.chaptersCompleted),
                        maxChapterReached = maxOf(existing?.maxChapterReached ?: -1, s.maxChapterReached),
                        lastSessionDate = maxOf(existing?.lastSessionDate ?: 0L, s.lastSessionDate)
                    )
                }
                novelDao.insertReadingStats(statEntities)
                restoredStats = statEntities.size
            }

            // 4. Restaurer l'historique quotidien de lecture
            if (backup.dailyReading.isNotEmpty()) {
                val existingDaily = novelDao.getAllDailyReading().associateBy { it.dateIso }
                val mergedDaily = backup.dailyReading.map { d ->
                    val ex = existingDaily[d.dateIso]
                    DailyReadingEntity(
                        dateIso = d.dateIso,
                        minutesRead = maxOf(ex?.minutesRead ?: 0L, d.minutesRead),
                        chaptersRead = maxOf(ex?.chaptersRead ?: 0, d.chaptersRead)
                    )
                }
                novelDao.insertDailyReadings(mergedDaily)
            }

            // 5. Restaurer les préférences de lecture
            backup.preferences?.let { p ->
                val appPrefs = AppPreferences(context)
                appPrefs.readerFontSize = p.readerFontSize
                appPrefs.readerLineHeight = p.readerLineHeight
                appPrefs.readerHorizontalPadding = p.readerHorizontalPadding
                appPrefs.readerVerticalPadding = p.readerVerticalPadding
                appPrefs.readerFontMode = p.readerFontMode
                appPrefs.readerThemeMode = p.readerThemeMode
                appPrefs.keepScreenOn = p.keepScreenOn
                appPrefs.autoScrollSpeed = p.autoScrollSpeed
                UpdatePreferences.setAutoUpdateEnabled(context, p.autoUpdateEnabled)
                appPrefs.isPagedReadingMode = p.isPagedReadingMode
                if (p.customCategories.isNotEmpty()) {
                    appPrefs.customCategories = p.customCategories.toSet()
                }
                appPrefs.downloadChapterDelayMs = p.downloadChapterDelayMs
                appPrefs.autoDownloadOnRestore = p.autoDownloadOnRestore
                appPrefs.wifiOnlyModelDownload = p.wifiOnlyModelDownload
                appPrefs.aiMemoryPolicy = p.aiMemoryPolicy
                appPrefs.aiQualityProfile = p.aiQualityProfile
            }

            // 6. Restaurer les parseurs personnalisés éventuels
            if (backup.customParsers.isNotEmpty()) {
                for (parserJson in backup.customParsers) {
                    try {
                        DynamicParserManager.importParser(context, parserJson)
                    } catch (_: Exception) {
                    }
                }
            }

            // 7. Restaurer la Bible / Glossaire des romans sans écraser les règles verrouillées locales
            if (backup.glossaryEntries.isNotEmpty()) {
                val existingByKey = translationDao.getAllGlossaryEntries()
                    .associateBy { SavedNovelEntity.extractSourceUrl(it.novelUrl) to it.sourceTerm.lowercase(Locale.ROOT) }
                val entriesToRestore = backup.glossaryEntries.mapNotNull { entry ->
                    if (entry.novelUrl.isBlank() || entry.sourceTerm.isBlank()) return@mapNotNull null
                    val canonicalUrl = SavedNovelEntity.extractSourceUrl(entry.novelUrl)
                    val existing = existingByKey[canonicalUrl to entry.sourceTerm.lowercase(Locale.ROOT)]
                    if (existing?.isLockedByUser == true && !entry.isLockedByUser) {
                        return@mapNotNull null
                    }
                    NovelGlossaryEntryEntity(
                        id = existing?.id ?: 0L,
                        novelUrl = canonicalUrl,
                        sourceTerm = existing?.sourceTerm ?: entry.sourceTerm,
                        targetTerm = entry.targetTerm.ifBlank { entry.sourceTerm },
                        entryType = entry.entryType,
                        note = entry.note,
                        sourceLanguage = entry.sourceLanguage,
                        isLockedByUser = entry.isLockedByUser || (existing?.isLockedByUser == true),
                        updatedAt = maxOf(existing?.updatedAt ?: 0L, entry.updatedAt)
                    )
                }
                if (entriesToRestore.isNotEmpty()) {
                    translationDao.upsertGlossaryEntries(entriesToRestore)
                }
            }

            RestoreResult(
                success = true,
                restoredNovelsCount = restoredNovels,
                restoredBookmarksCount = restoredBookmarks,
                restoredStatsCount = restoredStats,
                restoredNovelUrls = restoredNovelUrls,
                message = "Restauration terminée avec succès !"
            )
        } catch (e: Exception) {
            RestoreResult(
                success = false,
                message = "Erreur pendant la restauration : ${e.localizedMessage ?: e.message}"
            )
        }
    }
}
