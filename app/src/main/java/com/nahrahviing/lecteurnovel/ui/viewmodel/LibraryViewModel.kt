package com.nahrahviing.lecteurnovel.ui.viewmodel

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nahrahviing.lecteurnovel.data.local.DailyReadingEntity
import com.nahrahviing.lecteurnovel.data.local.NovelGlossaryEntryEntity
import com.nahrahviing.lecteurnovel.data.local.ReadingStatEntity
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.data.local.TranslationDao
import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import com.nahrahviing.lecteurnovel.data.translation.ActiveTranslationUiState
import com.nahrahviing.lecteurnovel.data.translation.LanguageDetector
import com.nahrahviing.lecteurnovel.data.translation.LocalModelManager
import com.nahrahviing.lecteurnovel.data.translation.LocalModelUiState
import com.nahrahviing.lecteurnovel.data.translation.SourceLanguage
import com.nahrahviing.lecteurnovel.data.translation.TranslationQueueManager
import com.nahrahviing.lecteurnovel.util.AppPreferences
import com.nahrahviing.lecteurnovel.util.DownloadQueueManager
import com.nahrahviing.lecteurnovel.util.DownloadTask
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class LibrarySortType(val label: String) {
    LAST_READ("Dernière lecture"),
    DATE_ADDED("Date d'ajout"),
    ALPHABETICAL("Alphabétique (A-Z)"),
    TOTAL_CHAPTERS("Nombre de chapitres")
}

enum class LibrarySection(val label: String) {
    ORIGINALS("Originaux"),
    AI_TRANSLATED("Traduits"),
    AI_POLISHED("Lissés")
}

enum class ReadingStatusFilter(val label: String) {
    ALL("Tous"),
    IN_PROGRESS("En cours"),
    UNREAD("À lire"),
    COMPLETED("Terminé"),
    FAVORITES("Favoris")
}

@HiltViewModel
class LibraryViewModel @Inject constructor(
    val repository: NovelRepository,
    private val localModelManager: LocalModelManager,
    private val translationQueueManager: TranslationQueueManager,
    private val translationDao: TranslationDao,
    private val application: Application
) : ViewModel() {

    private val prefs = AppPreferences(application)

    val savedNovels: StateFlow<List<SavedNovelEntity>> = repository.getAllSavedNovels()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val localModelsState: StateFlow<List<LocalModelUiState>> = localModelManager.modelsState
    val activeTranslation: StateFlow<ActiveTranslationUiState?> = translationQueueManager.activeTranslation

    val allReadingStats: StateFlow<List<ReadingStatEntity>> = repository.getAllReadingStatsFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allDailyReading: StateFlow<List<DailyReadingEntity>> = repository.getAllDailyReadingFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloadedCounts: StateFlow<Map<String, Int>> = repository.getDownloadedCountsByNovelFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val activeDownloadsCount = DownloadQueueManager.activeCount
    val queueTasks: StateFlow<List<DownloadTask>> = DownloadQueueManager.tasks

    private val _selectedSection = MutableStateFlow(LibrarySection.ORIGINALS)
    val selectedSection: StateFlow<LibrarySection> = _selectedSection.asStateFlow()

    private val _selectedCategory = MutableStateFlow("Tous")
    val selectedCategory: StateFlow<String> = _selectedCategory.asStateFlow()

    private val _customCategories = MutableStateFlow(prefs.customCategories)
    val customCategories: StateFlow<Set<String>> = _customCategories.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _sortType = MutableStateFlow(
        try { LibrarySortType.valueOf(prefs.librarySortType) } catch (_: Exception) { LibrarySortType.LAST_READ }
    )
    val sortType: StateFlow<LibrarySortType> = _sortType.asStateFlow()

    private val _sortAscending = MutableStateFlow(prefs.librarySortAscending)
    val sortAscending: StateFlow<Boolean> = _sortAscending.asStateFlow()

    private val _statusFilter = MutableStateFlow(
        try { ReadingStatusFilter.valueOf(prefs.libraryStatusFilter) } catch (_: Exception) { ReadingStatusFilter.ALL }
    )
    val statusFilter: StateFlow<ReadingStatusFilter> = _statusFilter.asStateFlow()

    private val _isListView = MutableStateFlow(prefs.isLibraryListView)
    val isListView: StateFlow<Boolean> = _isListView.asStateFlow()

    private val _isImportingLocalEpub = MutableStateFlow(false)
    val isImportingLocalEpub: StateFlow<Boolean> = _isImportingLocalEpub.asStateFlow()

    fun toggleListView() {
        val next = !_isListView.value
        _isListView.value = next
        prefs.isLibraryListView = next
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSortType(type: LibrarySortType) {
        _sortType.value = type
        prefs.librarySortType = type.name
    }

    fun toggleSortDirection() {
        val newAsc = !_sortAscending.value
        _sortAscending.value = newAsc
        prefs.librarySortAscending = newAsc
    }

    fun setStatusFilter(filter: ReadingStatusFilter) {
        _statusFilter.value = filter
        prefs.libraryStatusFilter = filter.name
    }

    fun setSelectedSection(section: LibrarySection) {
        _selectedSection.value = section
    }

    fun setSelectedCategory(cat: String) {
        _selectedCategory.value = cat
    }

    fun addCustomCategory(category: String) {
        val trimmed = category.trim()
        if (trimmed.isNotBlank() && trimmed != "Tous") {
            val updated = _customCategories.value.toMutableSet()
            updated.add(trimmed)
            _customCategories.value = updated
            prefs.customCategories = updated
            _selectedCategory.value = trimmed
        }
    }

    fun removeCustomCategory(category: String) {
        val updated = _customCategories.value.toMutableSet()
        updated.remove(category)
        _customCategories.value = updated
        prefs.customCategories = updated
        if (_selectedCategory.value == category) {
            _selectedCategory.value = "Tous"
        }
        viewModelScope.launch {
            repository.resetNovelCategoryToDefault(category)
        }
    }

    fun reloadCustomCategories() {
        _customCategories.value = prefs.customCategories
    }

    fun toggleFavorite(novel: SavedNovelEntity) {
        viewModelScope.launch {
            repository.toggleFavorite(novel.originalUrl, !novel.isFavorite)
        }
    }

    fun deleteNovel(novel: SavedNovelEntity) {
        viewModelScope.launch {
            repository.deleteNovel(novel.originalUrl)
        }
    }

    fun deleteNovelAndFiles(novel: SavedNovelEntity, onFreed: (Long) -> Unit = {}) {
        viewModelScope.launch {
            val freed = repository.deleteNovelAndAllFiles(novel)
            onFreed(freed)
        }
    }

    fun deleteOnlyNovelFiles(novel: SavedNovelEntity, onFreed: (Long) -> Unit = {}) {
        viewModelScope.launch {
            val freed = repository.deleteNovelFiles(novel)
            onFreed(freed)
        }
    }

    fun redownloadNovel(novel: SavedNovelEntity) {
        viewModelScope.launch {
            val chapters = repository.getChaptersForNovel(novel.originalUrl)
            val effectiveExportMode = if (novel.exportMode.isBlank() || novel.exportMode == "ONLINE_STREAM") {
                "SINGLE_EPUB"
            } else {
                novel.exportMode
            }
            val novelInfo = NovelInfo(
                title = novel.title,
                author = novel.author,
                coverUrl = novel.coverUrl,
                synopsis = novel.synopsis,
                genres = novel.genres.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                chapters = chapters.map { ch ->
                    Chapter(
                        index = ch.chapterIndex,
                        title = ch.title,
                        url = ch.url,
                        content = if (ch.isDownloaded && !ch.content.trimStart().startsWith("Erreur", ignoreCase = true)) ch.content else ""
                    )
                },
                originalUrl = novel.originalUrl
            )
            if (novelInfo.chapters.isNotEmpty()) {
                repository.prepareNovelForDownload(novelInfo, effectiveExportMode)
            }
            DownloadQueueManager.enqueueDownload(
                context = application,
                novel = novelInfo,
                format = "EPUB",
                exportMode = effectiveExportMode,
                startChap = 1,
                endChap = if (novelInfo.chapters.isEmpty()) -1 else novelInfo.chapters.size
            )
        }
    }

    fun updateNovelCategory(novel: SavedNovelEntity, newCategory: String) {
        viewModelScope.launch {
            repository.updateCategory(novel.originalUrl, newCategory.trim().ifEmpty { "Général" })
        }
    }

    suspend fun detectNovelSourceLanguage(novel: SavedNovelEntity): SourceLanguage {
        SourceLanguage.fromCode(novel.sourceLanguage)?.let { return it }
        val canonicalUrl = SavedNovelEntity.extractSourceUrl(novel.originalUrl)
        val firstDownloaded = repository.getChaptersForNovel(canonicalUrl)
            .firstOrNull { it.isDownloaded && it.content.isNotBlank() }
        return if (firstDownloaded != null) {
            LanguageDetector.detectSourceLanguage("${firstDownloaded.title}\n${firstDownloaded.content}")
        } else {
            LanguageDetector.detectSourceLanguage("${novel.title}\n${novel.synopsis}")
        }
    }

    fun startNovelTranslation(
        novel: SavedNovelEntity,
        startIndex: Int,
        endIndex: Int,
        language: SourceLanguage,
        skipAlreadyTranslated: Boolean
    ) {
        translationQueueManager.enqueueTranslation(
            novel = novel,
            startIndex = startIndex,
            endIndex = endIndex,
            sourceLanguage = language,
            skipAlreadyTranslated = skipAlreadyTranslated
        )
    }

    fun startNovelPolish(
        novel: SavedNovelEntity,
        startIndex: Int,
        endIndex: Int,
        skipAlreadyPolished: Boolean
    ) {
        translationQueueManager.enqueuePolish(
            novel = novel,
            startIndex = startIndex,
            endIndex = endIndex,
            skipAlreadyPolished = skipAlreadyPolished
        )
    }

    fun cancelActiveTranslation() {
        translationQueueManager.cancelTranslation()
    }

    fun dismissTranslationError() {
        translationQueueManager.dismissError()
    }

    fun getGlossaryForNovel(novel: SavedNovelEntity): Flow<List<NovelGlossaryEntryEntity>> {
        val canonicalUrl = SavedNovelEntity.extractSourceUrl(novel.originalUrl)
        return translationDao.getGlossaryForNovelFlow(canonicalUrl)
    }

    fun addOrUpdateGlossaryEntry(
        novel: SavedNovelEntity,
        sourceTerm: String,
        targetTerm: String,
        isDoNotTranslate: Boolean,
        note: String
    ) {
        val canonicalUrl = SavedNovelEntity.extractSourceUrl(novel.originalUrl)
        val trimmedSource = sourceTerm.trim()
        val trimmedTarget = if (isDoNotTranslate) trimmedSource else targetTerm.trim()
        if (trimmedSource.isBlank()) return
        viewModelScope.launch {
            val existing = translationDao.findGlossaryEntryIgnoreCase(canonicalUrl, trimmedSource)
            translationDao.upsertGlossaryEntry(
                NovelGlossaryEntryEntity(
                    id = existing?.id ?: 0L,
                    novelUrl = canonicalUrl,
                    sourceTerm = trimmedSource,
                    targetTerm = trimmedTarget,
                    entryType = if (isDoNotTranslate) {
                        NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE
                    } else {
                        NovelGlossaryEntryEntity.TYPE_GLOSSARY
                    },
                    note = note.trim(),
                    sourceLanguage = novel.sourceLanguage ?: existing?.sourceLanguage ?: "AUTO",
                    isLockedByUser = true,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    fun toggleGlossaryLock(entry: NovelGlossaryEntryEntity) {
        viewModelScope.launch {
            translationDao.upsertGlossaryEntry(
                entry.copy(
                    isLockedByUser = !entry.isLockedByUser,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    fun deleteGlossaryEntry(id: Long) {
        viewModelScope.launch {
            translationDao.deleteGlossaryEntry(id)
        }
    }

    fun importLocalEpubUris(
        uris: List<android.net.Uri>,
        grouping: com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping,
        onResult: (String) -> Unit
    ) {
        if (uris.isEmpty() || _isImportingLocalEpub.value) return
        viewModelScope.launch {
            _isImportingLocalEpub.value = true
            try {
                val sortedItems = uris.map { uri ->
                    uri to resolveDisplayName(uri)
                }.sortedWith(
                    compareBy(com.nahrahviing.lecteurnovel.data.epub.EpubImporter.naturalStringComparator()) { it.second }
                )

                val firstName = sortedItems.first().second.substringBeforeLast('.')
                val sharedSeriesTitle = com.nahrahviing.lecteurnovel.data.epub.EpubSiteDetector
                    .guessSeriesTitleFromVolumeName(firstName)
                val sharedSeriesUrl = "local_epub://series/${
                    com.nahrahviing.lecteurnovel.data.epub.EpubGenerator.getSafeTitle(sharedSeriesTitle)
                }"

                var importedBooks = 0
                var importedChapters = 0
                var lastError: String? = null

                for ((uri, name) in sortedItems) {
                    try {
                        val (_, chapCount) = repository.importLocalEpubFromUri(
                            uri = uri,
                            displayName = name,
                            seriesTitleOverride = if (grouping == com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping.MERGE_INTO_ONE_NOVEL) sharedSeriesTitle else null,
                            seriesUrlOverride = if (grouping == com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping.MERGE_INTO_ONE_NOVEL) sharedSeriesUrl else null,
                            grouping = grouping
                        )
                        importedBooks++
                        importedChapters += chapCount
                    } catch (e: Exception) {
                        lastError = e.localizedMessage ?: "Erreur lors de l'import de $name"
                    }
                }

                val message = if (importedBooks > 0) {
                    "✓ $importedBooks EPUB importé(s) ($importedChapters chapitres ajoutés)"
                } else {
                    "⚠ ${lastError ?: "Impossible d'importer le fichier EPUB."}"
                }
                onResult(message)
            } finally {
                _isImportingLocalEpub.value = false
            }
        }
    }

    private fun resolveDisplayName(uri: android.net.Uri): String {
        runCatching {
            application.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val colIdx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (colIdx >= 0 && cursor.moveToFirst()) {
                    val name = cursor.getString(colIdx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "livre.epub" } ?: "livre.epub"
    }
}
