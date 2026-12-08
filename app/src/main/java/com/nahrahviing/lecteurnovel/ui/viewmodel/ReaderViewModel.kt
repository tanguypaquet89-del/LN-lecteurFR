package com.nahrahviing.lecteurnovel.ui.viewmodel

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nahrahviing.lecteurnovel.data.local.BookmarkEntity
import com.nahrahviing.lecteurnovel.data.local.ChapterSummary
import com.nahrahviing.lecteurnovel.data.local.NovelGlossaryEntryEntity
import com.nahrahviing.lecteurnovel.data.local.ReadingStatEntity
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.data.local.TranslationDao
import com.nahrahviing.lecteurnovel.data.network.parsers.ParserManager
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import com.nahrahviing.lecteurnovel.data.translation.LanguageDetector
import com.nahrahviing.lecteurnovel.data.translation.LocalModelManager
import com.nahrahviing.lecteurnovel.data.translation.SourceLanguage
import com.nahrahviing.lecteurnovel.data.translation.TranslationQueueManager
import com.nahrahviing.lecteurnovel.data.util.NovelContentCleaner
import com.nahrahviing.lecteurnovel.util.AppPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

enum class ReaderThemeMode {
    SYSTEM, LIGHT, SEPIA, DARK, OLED, MINT, MIDNIGHT
}

enum class ReaderFontMode {
    SYSTEM, LORA, MERRIWEATHER, ROBOTO_SERIF, CINZEL, SERIF, SANS_SERIF, MONOSPACE, CURSIVE, GARAMOND, BASKERVILLE, TREBUCHET, PALATINO
}

@HiltViewModel
class ReaderViewModel @Inject constructor(
    private val repository: NovelRepository,
    private val localModelManager: LocalModelManager,
    private val translationQueueManager: TranslationQueueManager,
    private val translationDao: TranslationDao,
    private val application: Application
) : ViewModel() {

    val preferences = AppPreferences(application)
    val localModelsState = localModelManager.modelsState

    private val _keepScreenOn = MutableStateFlow(preferences.keepScreenOn)
    val keepScreenOn: StateFlow<Boolean> = _keepScreenOn.asStateFlow()

    private val _autoScrollSpeed = MutableStateFlow(preferences.autoScrollSpeed)
    val autoScrollSpeed: StateFlow<Int> = _autoScrollSpeed.asStateFlow()

    private val _isPagedReadingMode = MutableStateFlow(preferences.isPagedReadingMode)
    val isPagedReadingMode: StateFlow<Boolean> = _isPagedReadingMode.asStateFlow()

    private val _userFeedbackMessage = MutableStateFlow<String?>(null)
    val userFeedbackMessage: StateFlow<String?> = _userFeedbackMessage.asStateFlow()

    private val _activeNovel = MutableStateFlow<SavedNovelEntity?>(null)
    val activeNovel: StateFlow<SavedNovelEntity?> = _activeNovel.asStateFlow()

    // Projection légère (sans colonne content) pour limiter fortement la mémoire RAM
    private val _activeChapters = MutableStateFlow<List<ChapterSummary>>(emptyList())
    val activeChapters: StateFlow<List<ChapterSummary>> = _activeChapters.asStateFlow()

    private val _currentChapterIndex = MutableStateFlow(0)
    val currentChapterIndex: StateFlow<Int> = _currentChapterIndex.asStateFlow()

    // Paragraphes formatés sur Dispatchers.Default uniquement pour le chapitre actif
    private val _currentParagraphs = MutableStateFlow<List<String>>(emptyList())
    val currentParagraphs: StateFlow<List<String>> = _currentParagraphs.asStateFlow()

    private val _isLoadingChapter = MutableStateFlow(false)
    val isLoadingChapter: StateFlow<Boolean> = _isLoadingChapter.asStateFlow()

    private val _chapterLoadError = MutableStateFlow<String?>(null)
    val chapterLoadError: StateFlow<String?> = _chapterLoadError.asStateFlow()

    private val _fontSize = MutableStateFlow(preferences.readerFontSize)
    val fontSize: StateFlow<Float> = _fontSize.asStateFlow()

    private val _lineHeight = MutableStateFlow(preferences.readerLineHeight)
    val lineHeight: StateFlow<Float> = _lineHeight.asStateFlow()

    private val _horizontalPadding = MutableStateFlow(preferences.readerHorizontalPadding)
    val horizontalPadding: StateFlow<Int> = _horizontalPadding.asStateFlow()

    private val _verticalPadding = MutableStateFlow(preferences.readerVerticalPadding)
    val verticalPadding: StateFlow<Int> = _verticalPadding.asStateFlow()

    private val _themeMode = MutableStateFlow(
        try { ReaderThemeMode.valueOf(preferences.readerThemeMode) } catch (_: Exception) { ReaderThemeMode.SYSTEM }
    )
    val themeMode: StateFlow<ReaderThemeMode> = _themeMode.asStateFlow()

    private val _fontMode = MutableStateFlow(
        try { ReaderFontMode.valueOf(preferences.readerFontMode) } catch (_: Exception) { ReaderFontMode.SYSTEM }
    )
    val fontMode: StateFlow<ReaderFontMode> = _fontMode.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkEntity>> = _bookmarks.asStateFlow()

    private val _readingStats = MutableStateFlow<ReadingStatEntity?>(null)
    val readingStats: StateFlow<ReadingStatEntity?> = _readingStats.asStateFlow()

    // Incrémenté uniquement sur ouverture de roman ou saut vers un signet (pas sur updateProgress)
    private val _navigationNonce = MutableStateFlow(0L)
    val navigationNonce: StateFlow<Long> = _navigationNonce.asStateFlow()

    private var sessionStartTime: Long = 0L
    private var bookmarksJob: Job? = null
    private var chapterLoadJob: Job? = null
    private var preloadJob: Job? = null
    private var openReaderJob: Job? = null
    private val sessionPersistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var chapterLoadRequestId: Long = 0L

    // Correspondance chapterIndex <-> ordinal 0-based du roman source pour les romans IA partiellement traduits/lissés
    private var sourceOrdinalByChapterIndex: Map<Int, Int> = emptyMap()
    private var chapterIndexBySourceOrdinal: Map<Int, Int> = emptyMap()

    /**
     * Convertit une position 0-based dans `_activeChapters` vers l'index canonique persisté
     * (ordinal 0-based dans le roman source pour un roman IA partiel, afin d'éviter tout décalage
     * lorsqu'on traduit/lisse des chapitres antérieurs par la suite).
     */
    private fun toPersistedChapterIndex(novel: SavedNovelEntity, listIndex: Int): Int {
        if (!novel.isAiDerived) return listIndex
        val summary = _activeChapters.value.getOrNull(listIndex) ?: return listIndex
        sourceOrdinalByChapterIndex[summary.chapterIndex]?.let { return it }
        val minChapIdx = _activeChapters.value.minOfOrNull { it.chapterIndex } ?: 0
        return if (minChapIdx >= 1) (summary.chapterIndex - 1).coerceAtLeast(0) else summary.chapterIndex.coerceAtLeast(0)
    }

    /**
     * Convertit un index persisté (`lastReadChapterIndex` ou `BookmarkEntity.chapterIndex`)
     * vers la position 0-based correspondante dans `_activeChapters`.
     */
    private fun toListIndexForPersistedIndex(
        novel: SavedNovelEntity,
        summaries: List<ChapterSummary>,
        persistedIndex: Int
    ): Int {
        if (summaries.isEmpty()) return 0
        if (!novel.isAiDerived) return persistedIndex.coerceIn(0, summaries.lastIndex)

        // 1. Résolution exacte via la table d'indexation du roman source
        chapterIndexBySourceOrdinal[persistedIndex]?.let { targetChapterIndex ->
            val found = summaries.indexOfFirst { it.chapterIndex == targetChapterIndex }
            if (found >= 0) return found
        }
        // 2. Fallback si le roman source a été supprimé : correspondance directe ou décalage 1-based
        val minChapIdx = summaries.minOfOrNull { it.chapterIndex } ?: 0
        val expectedChapterIndex = if (minChapIdx >= 1) persistedIndex + 1 else persistedIndex
        val exactMatch = summaries.indexOfFirst { it.chapterIndex == expectedChapterIndex }
        if (exactMatch >= 0) return exactMatch
        val directMatch = summaries.indexOfFirst { it.chapterIndex == persistedIndex }
        if (directMatch >= 0) return directMatch

        return persistedIndex.coerceIn(0, summaries.lastIndex)
    }

    /**
     * Retourne l'ordinal 0-based réel dans le roman source pour pré-remplir les dialogues Traduction/Lissage.
     */
    fun getCurrentSourceChapterOrdinal(): Int {
        val novel = _activeNovel.value ?: return _currentChapterIndex.value
        return toPersistedChapterIndex(novel, _currentChapterIndex.value)
    }

    fun reloadPreferences() {
        _fontSize.value = preferences.readerFontSize
        _lineHeight.value = preferences.readerLineHeight
        _horizontalPadding.value = preferences.readerHorizontalPadding
        _verticalPadding.value = preferences.readerVerticalPadding
        _themeMode.value = try { ReaderThemeMode.valueOf(preferences.readerThemeMode) } catch (_: Exception) { ReaderThemeMode.SYSTEM }
        _fontMode.value = try { ReaderFontMode.valueOf(preferences.readerFontMode) } catch (_: Exception) { ReaderFontMode.SYSTEM }
        _isPagedReadingMode.value = preferences.isPagedReadingMode
        _keepScreenOn.value = preferences.keepScreenOn
        _autoScrollSpeed.value = preferences.autoScrollSpeed
    }

    fun togglePagedReadingMode() {
        val next = !_isPagedReadingMode.value
        _isPagedReadingMode.value = next
        preferences.isPagedReadingMode = next
        _userFeedbackMessage.value = if (next) "Mode Tourner la page activé" else "Mode Défilement continu activé"
    }

    fun setPagedReadingMode(enabled: Boolean) {
        _isPagedReadingMode.value = enabled
        preferences.isPagedReadingMode = enabled
    }

    fun openReader(novelUrl: String, startChapterIndex: Int? = null) {
        reloadPreferences()
        commitCurrentSession()
        sessionStartTime = System.currentTimeMillis()
        openReaderJob?.cancel()
        chapterLoadJob?.cancel()
        preloadJob?.cancel()

        _activeNovel.value = null
        _activeChapters.value = emptyList()
        _currentParagraphs.value = emptyList()
        _chapterLoadError.value = null
        _isLoadingChapter.value = true

        openReaderJob = viewModelScope.launch {
            var novel = withContext(Dispatchers.IO) {
                repository.getSavedNovelByUrl(novelUrl)
            }
            if (novel == null) {
                val extracted = withContext(Dispatchers.IO) {
                    runCatching { ParserManager.extractNovel(novelUrl) }.getOrNull()
                }
                if (extracted != null && extracted.chapters.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        repository.addNovelToLibraryWithoutDownload(extracted)
                    }
                    novel = withContext(Dispatchers.IO) {
                        repository.getSavedNovelByUrl(novelUrl)
                    }
                }
            }
            if (novel != null) {
                openReader(novel, startChapterIndex)
            } else {
                _isLoadingChapter.value = false
                _chapterLoadError.value = "Impossible d'ouvrir ce roman (page introuvable ou site protégé)."
            }
        }
    }

    fun openReader(novel: SavedNovelEntity, startChapterIndex: Int? = null) {
        reloadPreferences()
        commitCurrentSession()
        sessionStartTime = System.currentTimeMillis()
        openReaderJob?.cancel()
        chapterLoadJob?.cancel()
        preloadJob?.cancel()

        openReaderJob = viewModelScope.launch {
            _activeNovel.value = novel
            _currentParagraphs.value = emptyList()
            _chapterLoadError.value = null
            _isLoadingChapter.value = true

            var summaries = withContext(Dispatchers.IO) {
                repository.getChapterSummariesForNovel(novel.originalUrl)
            }
            if (summaries.isEmpty() && !novel.isAiDerived) {
                try {
                    val extracted = withContext(Dispatchers.IO) {
                        ParserManager.extractNovel(novel.originalUrl)
                    }
                    if (extracted != null && extracted.chapters.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            repository.addNovelToLibraryWithoutDownload(extracted)
                        }
                        summaries = withContext(Dispatchers.IO) {
                            repository.getChapterSummariesForNovel(novel.originalUrl)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }

            if (_activeNovel.value?.originalUrl != novel.originalUrl) return@launch

            if (novel.isAiDerived) {
                val rootUrl = SavedNovelEntity.extractSourceUrl(novel.originalUrl)
                val sourceSummaries = withContext(Dispatchers.IO) {
                    repository.getChapterSummariesForNovel(rootUrl).ifEmpty {
                        novel.sourceNovelUrl?.let { repository.getChapterSummariesForNovel(it) }.orEmpty()
                    }
                }
                sourceOrdinalByChapterIndex = sourceSummaries.mapIndexed { pos, ch -> ch.chapterIndex to pos }.toMap()
                chapterIndexBySourceOrdinal = sourceSummaries.mapIndexed { pos, ch -> pos to ch.chapterIndex }.toMap()
            } else {
                sourceOrdinalByChapterIndex = emptyMap()
                chapterIndexBySourceOrdinal = emptyMap()
            }

            _activeChapters.value = summaries
            if (summaries.isEmpty()) {
                _isLoadingChapter.value = false
                _chapterLoadError.value = "Aucun chapitre détecté pour ce roman."
                return@launch
            }
            val idx = if (startChapterIndex != null) {
                startChapterIndex.coerceIn(0, summaries.lastIndex)
            } else {
                toListIndexForPersistedIndex(novel, summaries, novel.lastReadChapterIndex)
            }
            _currentChapterIndex.value = idx
            _navigationNonce.update { it + 1L }
            loadBookmarks(novel.originalUrl)
            _readingStats.value = withContext(Dispatchers.IO) {
                repository.getReadingStats(novel.originalUrl)
            }
            loadChapter(idx)
        }
    }

    fun ensureChapterLoaded(chapterIndex: Int = _currentChapterIndex.value) {
        val novel = _activeNovel.value
        if (novel == null) return
        if (_activeChapters.value.isEmpty()) {
            openReader(novel, chapterIndex)
            return
        }
        loadChapter(chapterIndex)
    }

    private fun loadChapter(chapterIndex: Int) {
        val summary = _activeChapters.value.getOrNull(chapterIndex) ?: return
        val novel = _activeNovel.value ?: return
        val targetNovelUrl = novel.originalUrl
        val requestId = ++chapterLoadRequestId

        chapterLoadJob?.cancel()
        chapterLoadJob = viewModelScope.launch {
            _isLoadingChapter.value = true
            _chapterLoadError.value = null
            _currentParagraphs.value = emptyList()

            try {
                // 1. Lecture locale légère du seul chapitre actif depuis Room (en ignorant d'éventuelles erreurs mises en cache)
                val localChapter = withContext(Dispatchers.IO) {
                    repository.getChapter(targetNovelUrl, summary.chapterIndex)
                }
                val validLocalContent = localChapter?.content
                    ?.takeIf { it.isNotBlank() && !it.trimStart().startsWith("Erreur", ignoreCase = true) }

                val rawContent = if (validLocalContent != null) {
                    validLocalContent
                } else if (novel.isAiDerived) {
                    // Ne jamais écraser un chapitre traduit/lissé par IA avec la VO téléchargée du web
                    if (_activeNovel.value?.originalUrl == targetNovelUrl && chapterLoadRequestId == requestId) {
                        _chapterLoadError.value = if (novel.isAiPolished) {
                            "Ce chapitre n'a pas encore été lissé par l'IA locale."
                        } else {
                            "Ce chapitre n'a pas encore été traduit par l'IA locale."
                        }
                    }
                    return@launch
                } else {
                    // 2. Sinon téléchargement en ligne du chapitre avec retries progressifs
                    var chapterUrl = summary.url
                    if (chapterUrl.isBlank()) {
                        val extracted = withContext(Dispatchers.IO) {
                            runCatching { ParserManager.extractNovel(targetNovelUrl) }.getOrNull()
                        }
                        val freshChap = extracted?.chapters?.firstOrNull { it.index == summary.chapterIndex }
                        if (freshChap != null && freshChap.url.isNotBlank()) {
                            chapterUrl = freshChap.url
                        }
                    }

                    if (chapterUrl.isBlank()) {
                        if (_activeNovel.value?.originalUrl == targetNovelUrl && chapterLoadRequestId == requestId) {
                            _chapterLoadError.value = "URL du chapitre introuvable."
                        }
                        return@launch
                    }

                    var fetched = ""
                    for (attempt in 0 until 3) {
                        fetched = withContext(Dispatchers.IO) {
                            ParserManager.fetchChapterContent(chapterUrl, novel.title)
                        }
                        if (fetched.isNotBlank() && !fetched.trimStart().startsWith("Erreur", ignoreCase = true)) {
                            break
                        }
                        if (attempt < 2) {
                            kotlinx.coroutines.delay(900L * (attempt + 1))
                        }
                    }

                    if (fetched.trimStart().startsWith("Erreur", ignoreCase = true) || fetched.isBlank()) {
                        if (_activeNovel.value?.originalUrl == targetNovelUrl && chapterLoadRequestId == requestId) {
                            _chapterLoadError.value = "Impossible de charger le chapitre en ligne (site protégé, indisponible ou réseau coupé)."
                        }
                        return@launch
                    }

                    val cleaned = withContext(Dispatchers.Default) {
                        NovelContentCleaner.cleanToPlainText(fetched, novel.title)
                    }
                    if (cleaned.isBlank()) {
                        if (_activeNovel.value?.originalUrl == targetNovelUrl && chapterLoadRequestId == requestId) {
                            _chapterLoadError.value = "Le contenu extrait du chapitre est vide."
                        }
                        return@launch
                    }
                    withContext(Dispatchers.IO) {
                        repository.updateChapterContent(targetNovelUrl, summary.chapterIndex, cleaned, isDownloaded = true)
                    }
                    markSummaryDownloaded(targetNovelUrl, summary.chapterIndex)
                    cleaned
                }

                // 3. Découpage en paragraphes sur Dispatchers.Default (zéro lag sur le main thread)
                val formattedParagraphs = withContext(Dispatchers.Default) {
                    NovelContentCleaner.formatToParagraphs(rawContent, novel.title)
                }

                if (_activeNovel.value?.originalUrl == targetNovelUrl &&
                    _currentChapterIndex.value == chapterIndex &&
                    chapterLoadRequestId == requestId
                ) {
                    _currentParagraphs.value = formattedParagraphs
                    preloadNextChapter(chapterIndex + 1, targetNovelUrl, novel.title)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_activeNovel.value?.originalUrl == targetNovelUrl && chapterLoadRequestId == requestId) {
                    _chapterLoadError.value = e.localizedMessage ?: "Erreur réseau lors du chargement du chapitre."
                }
            } finally {
                if (chapterLoadRequestId == requestId) {
                    _isLoadingChapter.value = false
                }
            }
        }
    }

    private fun markSummaryDownloaded(targetNovelUrl: String, chapterIndex: Int) {
        if (_activeNovel.value?.originalUrl != targetNovelUrl) return
        _activeChapters.update { currentList ->
            val idx = currentList.indexOfFirst { it.chapterIndex == chapterIndex }
            if (idx != -1 && !currentList[idx].isDownloaded) {
                currentList.toMutableList().apply {
                    this[idx] = this[idx].copy(isDownloaded = true)
                }
            } else {
                currentList
            }
        }
    }

    private fun preloadNextChapter(nextIndex: Int, targetNovelUrl: String, novelTitle: String) {
        if (_activeNovel.value?.isAiDerived == true) return
        val nextSummary = _activeChapters.value.getOrNull(nextIndex) ?: return
        if (nextSummary.isDownloaded || nextSummary.url.isBlank()) return

        val preloadDelayMs = preferences.downloadChapterDelayMs.coerceAtLeast(600L)
        preloadJob?.cancel()
        preloadJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                kotlinx.coroutines.delay(preloadDelayMs)
                val existing = repository.getChapter(targetNovelUrl, nextSummary.chapterIndex)
                if (existing != null &&
                    existing.content.isNotBlank() &&
                    !existing.content.trimStart().startsWith("Erreur", ignoreCase = true)
                ) return@launch

                val fetched = ParserManager.fetchChapterContent(nextSummary.url, novelTitle)
                if (!fetched.trimStart().startsWith("Erreur", ignoreCase = true) && fetched.isNotBlank()) {
                    val cleaned = NovelContentCleaner.cleanToPlainText(fetched, novelTitle)
                    if (cleaned.isNotBlank()) {
                        repository.updateChapterContent(targetNovelUrl, nextSummary.chapterIndex, cleaned, isDownloaded = true)
                        markSummaryDownloaded(targetNovelUrl, nextSummary.chapterIndex)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    fun setChapterIndex(index: Int) {
        jumpToChapterAndPosition(index, 0, isBookmarkJump = false)
    }

    fun jumpToBookmark(chapterIndex: Int, paragraphIndex: Int) {
        val novel = _activeNovel.value
        val resolvedListIndex = if (novel != null) {
            toListIndexForPersistedIndex(novel, _activeChapters.value, chapterIndex)
        } else {
            chapterIndex
        }
        jumpToChapterAndPosition(resolvedListIndex, paragraphIndex.coerceAtLeast(0), isBookmarkJump = true)
    }

    private fun jumpToChapterAndPosition(index: Int, paragraphPosition: Int, isBookmarkJump: Boolean) {
        if (index in _activeChapters.value.indices) {
            val prevIndex = _currentChapterIndex.value
            val safePos = paragraphPosition.coerceAtLeast(0)
            _currentChapterIndex.value = index
            val novel = _activeNovel.value ?: return
            val persistedIndex = toPersistedChapterIndex(novel, index)
            val persistedPrevIndex = toPersistedChapterIndex(novel, prevIndex)
            _activeNovel.value = novel.copy(lastReadChapterIndex = persistedIndex, lastReadPosition = safePos)
            _navigationNonce.update { it + 1L }
            loadChapter(index)
            viewModelScope.launch {
                repository.updateProgress(novel.originalUrl, persistedIndex, safePos)
                // Ne compter le chapitre précédent comme terminé que lors d'une progression séquentielle
                if (!isBookmarkJump && index == prevIndex + 1) {
                    repository.recordChapterCompleted(novel.originalUrl, persistedPrevIndex)
                    _readingStats.value = repository.getReadingStats(novel.originalUrl)
                }
            }
        }
    }

    fun commitCurrentSession() {
        if (sessionStartTime > 0L) {
            val elapsedMs = System.currentTimeMillis() - sessionStartTime
            sessionStartTime = System.currentTimeMillis()
            val minutes = (elapsedMs / 60000L).coerceAtLeast(if (elapsedMs >= 30000L) 1L else 0L)
            val novel = _activeNovel.value
            if (novel != null && minutes > 0L) {
                // Scope IO indépendant afin que l'enregistrement aboutisse même depuis onCleared()
                sessionPersistenceScope.launch {
                    runCatching {
                        repository.recordReadingSession(novel.originalUrl, minutes)
                        _readingStats.value = repository.getReadingStats(novel.originalUrl)
                    }
                }
            }
        }
    }

    fun updateProgress(paragraphIndex: Int) {
        val novel = _activeNovel.value ?: return
        val persistedIdx = toPersistedChapterIndex(novel, _currentChapterIndex.value)
        val safePos = paragraphIndex.coerceAtLeast(0)
        _activeNovel.value = novel.copy(lastReadChapterIndex = persistedIdx, lastReadPosition = safePos)
        viewModelScope.launch {
            repository.updateProgress(novel.originalUrl, persistedIdx, safePos)
        }
    }

    fun setFontSize(size: Float) {
        _fontSize.value = size
        preferences.readerFontSize = size
    }

    fun setLineHeight(height: Float) {
        _lineHeight.value = height
        preferences.readerLineHeight = height
    }

    fun setHorizontalPadding(padding: Int) {
        _horizontalPadding.value = padding
        preferences.readerHorizontalPadding = padding
    }

    fun setVerticalPadding(padding: Int) {
        _verticalPadding.value = padding
        preferences.readerVerticalPadding = padding
    }

    fun setThemeMode(mode: ReaderThemeMode) {
        _themeMode.value = mode
        preferences.readerThemeMode = mode.name
    }

    fun setFontMode(mode: ReaderFontMode) {
        _fontMode.value = mode
        preferences.readerFontMode = mode.name
    }

    fun addBookmark(snippet: String, paragraphIndex: Int) {
        val novel = _activeNovel.value ?: return
        val currentChapter = _activeChapters.value.getOrNull(_currentChapterIndex.value) ?: return
        val persistedIdx = toPersistedChapterIndex(novel, _currentChapterIndex.value)
        viewModelScope.launch {
            repository.addBookmark(
                novelUrl = novel.originalUrl,
                chapterIndex = persistedIdx,
                title = currentChapter.title,
                snippet = snippet,
                pos = paragraphIndex
            )
        }
    }

    fun deleteBookmark(id: Long) {
        viewModelScope.launch {
            repository.deleteBookmark(id)
        }
    }

    private fun loadBookmarks(novelUrl: String) {
        bookmarksJob?.cancel()
        bookmarksJob = viewModelScope.launch {
            repository.getBookmarks(novelUrl).collect { list ->
                _bookmarks.value = list
            }
        }
    }

    fun detectActiveNovelLanguage(): SourceLanguage {
        val novel = _activeNovel.value
        val stored = novel?.sourceLanguage
        if (!stored.isNullOrBlank()) {
            SourceLanguage.fromCode(stored)?.let { return it }
        }
        val sample = _currentParagraphs.value.take(12).joinToString("\n")
        return LanguageDetector.detectSourceLanguage(sample.ifBlank { novel?.title.orEmpty() })
    }

    fun startTranslationFromReader(
        startIndex: Int,
        endIndex: Int,
        language: SourceLanguage,
        skipAlreadyTranslated: Boolean
    ) {
        val novel = _activeNovel.value ?: return
        translationQueueManager.enqueueTranslation(
            novel = novel,
            startIndex = startIndex,
            endIndex = endIndex,
            sourceLanguage = language,
            skipAlreadyTranslated = skipAlreadyTranslated
        )
        val count = (endIndex - startIndex + 1).coerceAtLeast(1)
        _userFeedbackMessage.value =
            "Traduction IA locale lancée ($count ch.) — résultat sauvegardé dans « Traduits »."
    }

    fun startPolishFromReader(
        startIndex: Int,
        endIndex: Int,
        skipAlreadyPolished: Boolean
    ) {
        val novel = _activeNovel.value ?: return
        translationQueueManager.enqueuePolish(
            novel = novel,
            startIndex = startIndex,
            endIndex = endIndex,
            skipAlreadyPolished = skipAlreadyPolished
        )
        val count = (endIndex - startIndex + 1).coerceAtLeast(1)
        _userFeedbackMessage.value =
            "Lissage IA local lancé ($count ch.) — résultat sauvegardé dans « Lissés »."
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

    fun clearFeedbackMessage() {
        _userFeedbackMessage.value = null
    }

    override fun onCleared() {
        super.onCleared()
        bookmarksJob?.cancel()
        chapterLoadJob?.cancel()
        preloadJob?.cancel()
        commitCurrentSession()
    }
}
