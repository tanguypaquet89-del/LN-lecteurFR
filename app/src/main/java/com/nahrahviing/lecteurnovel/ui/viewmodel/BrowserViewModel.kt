package com.nahrahviing.lecteurnovel.ui.viewmodel

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nahrahviing.lecteurnovel.data.epub.DetectedEpubCollection
import com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping
import com.nahrahviing.lecteurnovel.data.epub.EpubSiteDetector
import com.nahrahviing.lecteurnovel.data.epub.EpubVolumeCandidate
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.data.network.parsers.ParserManager
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import com.nahrahviing.lecteurnovel.data.search.SupportedPlatforms
import com.nahrahviing.lecteurnovel.util.DownloadQueueManager
import com.nahrahviing.lecteurnovel.util.DownloadStatus
import com.nahrahviing.lecteurnovel.util.DownloadTask
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@HiltViewModel
class BrowserViewModel @Inject constructor(
    private val repository: NovelRepository,
    private val application: Application
) : ViewModel() {

    val queueTasks: StateFlow<List<DownloadTask>> = DownloadQueueManager.tasks
    val activeDownloadsCount: StateFlow<Int> = DownloadQueueManager.activeCount
    private var currentTaskId: String? = null

    private val _browserUrl = MutableStateFlow(SupportedPlatforms.list.first().homeUrl)
    val browserUrl: StateFlow<String> = _browserUrl.asStateFlow()

    private val _detectedNovel = MutableStateFlow<NovelInfo?>(null)
    val detectedNovel: StateFlow<NovelInfo?> = _detectedNovel.asStateFlow()

    private val _detectedEpubCollection = MutableStateFlow<DetectedEpubCollection?>(null)
    val detectedEpubCollection: StateFlow<DetectedEpubCollection?> = _detectedEpubCollection.asStateFlow()

    private val _pendingDirectEpub = MutableStateFlow<DetectedEpubCollection?>(null)
    val pendingDirectEpub: StateFlow<DetectedEpubCollection?> = _pendingDirectEpub.asStateFlow()

    private val _isDownloading = MutableStateFlow(false)
    val isDownloading: StateFlow<Boolean> = _isDownloading.asStateFlow()

    private val _downloadProgress = MutableStateFlow(0f)
    val downloadProgress: StateFlow<Float> = _downloadProgress.asStateFlow()

    private val _downloadStatus = MutableStateFlow("")
    val downloadStatus: StateFlow<String> = _downloadStatus.asStateFlow()

    private val _debugMessage = MutableStateFlow<String>("")
    val debugMessage: StateFlow<String> = _debugMessage

    private val _downloadToastMessage = MutableStateFlow<String?>(null)
    val downloadToastMessage: StateFlow<String?> = _downloadToastMessage.asStateFlow()

    private val reportedFailedTaskIds = mutableSetOf<String>()
    private val sniffedEpubByPageUrl = ConcurrentHashMap<String, String>()

    fun clearDownloadToastMessage() {
        _downloadToastMessage.value = null
    }

    fun dismissPendingDirectEpub() {
        _pendingDirectEpub.value = null
    }

    init {
        viewModelScope.launch {
            DownloadQueueManager.tasks.collectLatest { tasks ->
                val activeTasks = tasks.filter {
                    it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED
                }
                _isDownloading.value = activeTasks.isNotEmpty()
                if (activeTasks.isNotEmpty()) {
                    val primaryTask = activeTasks.find { it.id == currentTaskId } ?: activeTasks.first()
                    _downloadProgress.value = primaryTask.progress
                    val extraInfo = if (activeTasks.size > 1) " (+${activeTasks.size - 1} autre(s))" else ""
                    _downloadStatus.value = "${primaryTask.novelTitle} : ${primaryTask.statusMessage}$extraInfo"
                } else {
                    val lastTask = tasks.firstOrNull()
                    if (lastTask != null && lastTask.status == DownloadStatus.COMPLETED) {
                        _downloadProgress.value = 1f
                        _downloadStatus.value = "✓ ${lastTask.novelTitle} : terminé"
                    } else if (lastTask != null && lastTask.status == DownloadStatus.FAILED && reportedFailedTaskIds.add(lastTask.id)) {
                        val reason = lastTask.errorMessage ?: "Erreur de téléchargement"
                        _downloadStatus.value = "⚠ ${lastTask.novelTitle} : $reason"
                        _debugMessage.value = "⚠ Échec téléchargement : $reason"
                        _downloadToastMessage.value = "Échec du téléchargement (${lastTask.novelTitle}) : $reason"
                    }
                }
            }
        }
    }

    private var checkJob: kotlinx.coroutines.Job? = null
    private var currentlyCheckedUrl: String? = null
    private var lastLoadedUrl: String? = null
    private var lastLoadedHtml: String? = null

    fun setBrowserUrl(url: String) {
        val oldUrl = _browserUrl.value
        _browserUrl.value = url
        if (oldUrl != url) {
            if (_detectedNovel.value?.originalUrl != url) {
                _detectedNovel.value = null
            }
            if (_detectedEpubCollection.value?.sourceUrl != url.substringBefore('?').substringBefore('#')) {
                _detectedEpubCollection.value = null
            }
            _debugMessage.value = ""
            lastLoadedUrl = null
            lastLoadedHtml = null
        }
        if (currentlyCheckedUrl == url &&
            (_detectedNovel.value != null || _detectedEpubCollection.value != null || checkJob?.isActive == true)
        ) {
            return
        }
        checkIfNovelPage(url)
    }

    private fun checkIfNovelPage(url: String) {
        val isWebNovel = ParserManager.isNovelPage(url)
        val isEpubCandidate = EpubSiteDetector.shouldInspectPage(url)

        if (!isWebNovel && !isEpubCandidate) {
            checkJob?.cancel()
            currentlyCheckedUrl = null
            if (_detectedNovel.value?.originalUrl != url) {
                _detectedNovel.value = null
            }
            _detectedEpubCollection.value = null
            _debugMessage.value = ""
            return
        }
        if (currentlyCheckedUrl == url && (_detectedNovel.value != null || _detectedEpubCollection.value != null)) {
            return
        }
        checkJob?.cancel()
        currentlyCheckedUrl = url
        checkJob = viewModelScope.launch {
            kotlinx.coroutines.delay(900)
            _debugMessage.value = "Analyse de la page..."
            val cachedHtml = if (lastLoadedUrl == url) lastLoadedHtml else null
            val cleanKey = url.substringBefore('?').substringBefore('#')
            val sniffed = sniffedEpubByPageUrl[cleanKey]

            if (isWebNovel) {
                val directNovel = ParserManager.extractNovel(url)
                val novel = directNovel ?: cachedHtml?.let { ParserManager.extractNovel(url, it) }
                if (novel != null && novel.chapters.isNotEmpty()) {
                    _debugMessage.value = "✓ ${novel.chapters.size} chapitres détectés !"
                    _detectedNovel.value = novel
                    _detectedEpubCollection.value = null
                    return@launch
                }
            }

            if (isEpubCandidate) {
                val epubCollection = EpubSiteDetector.detectCollection(url, cachedHtml, sniffed)
                if (epubCollection != null && epubCollection.volumes.isNotEmpty()) {
                    val count = epubCollection.volumes.size
                    _debugMessage.value = "✓ $count volume(s) EPUB détecté(s) !"
                    _detectedNovel.value = null
                    _detectedEpubCollection.value = epubCollection
                    return@launch
                }
            }

            if (_detectedNovel.value?.originalUrl != url) {
                _detectedNovel.value = null
            }
            _detectedEpubCollection.value = null
        }
    }

    fun onHtmlLoaded(url: String, html: String) {
        if (html.isBlank()) return
        lastLoadedUrl = url
        lastLoadedHtml = html
        val cleanKey = url.substringBefore('?').substringBefore('#')
        val sniffed = sniffedEpubByPageUrl[cleanKey]

        val hasWebNovel = _detectedNovel.value != null &&
            _detectedNovel.value?.originalUrl == url &&
            (_detectedNovel.value?.chapters?.size ?: 0) > 0
        if (hasWebNovel) return

        val isWebNovel = ParserManager.isNovelPage(url)
        val isEpubCandidate = EpubSiteDetector.shouldInspectPage(url)
        if (!isWebNovel && !isEpubCandidate) return

        checkJob?.cancel()
        currentlyCheckedUrl = url
        checkJob = viewModelScope.launch {
            _debugMessage.value = "Analyse du contenu..."
            if (isWebNovel) {
                val novel = ParserManager.extractNovel(url, html)
                    ?: ParserManager.extractNovel(url)
                if (novel != null && novel.chapters.isNotEmpty()) {
                    _debugMessage.value = "✓ ${novel.chapters.size} chapitres détectés !"
                    _detectedNovel.value = novel
                    _detectedEpubCollection.value = null
                    return@launch
                }
            }

            if (isEpubCandidate) {
                val collection = EpubSiteDetector.detectCollection(url, html, sniffed)
                if (collection != null && collection.volumes.isNotEmpty()) {
                    _debugMessage.value = "✓ ${collection.volumes.size} volume(s) EPUB détecté(s) !"
                    _detectedNovel.value = null
                    _detectedEpubCollection.value = collection
                    return@launch
                }
            }

            if (_detectedNovel.value?.originalUrl != url) {
                _detectedNovel.value = null
            }
            if (_detectedEpubCollection.value?.sourceUrl != cleanKey) {
                _detectedEpubCollection.value = null
            }
        }
    }

    /**
     * Appelé lorsqu'une requête réseau vers un fichier `.epub` (ex. `epub.js` sur Ranobe ou Cyrisia)
     * est interceptée en arrière-plan pendant le chargement de la page courante.
     */
    fun onEpubAssetSniffed(pageUrl: String, assetUrl: String) {
        val cleanPage = pageUrl.substringBefore('?').substringBefore('#')
        if (cleanPage.isBlank() || assetUrl.isBlank()) return
        sniffedEpubByPageUrl[cleanPage] = assetUrl

        val current = _detectedEpubCollection.value
        if (current != null && current.volumes.size == 1) {
            val vol = current.volumes.first()
            if (vol.url.substringBefore('?').substringBefore('#') == cleanPage && vol.directDownloadUrl.isNullOrBlank()) {
                val enriched = vol.copy(isReaderPage = false, directDownloadUrl = assetUrl)
                _detectedEpubCollection.value = current.copy(volumes = listOf(enriched))
            }
        } else if (current == null && lastLoadedUrl == pageUrl && !lastLoadedHtml.isNullOrBlank()) {
            onHtmlLoaded(pageUrl, lastLoadedHtml!!)
        }
    }

    /**
     * Intercepte un clic direct sur un lien `.epub` (ex. dans h5ai sur `server.elscione.com`)
     * et ouvre la boîte de dialogue d'import EPUB.
     */
    fun onDirectEpubLinkClicked(
        epubUrl: String,
        refererUrl: String? = null,
        suggestedFileName: String? = null
    ) {
        val existing = _detectedEpubCollection.value
        val matchedVol = existing?.volumes?.firstOrNull { it.url == epubUrl }
        val collection = if (existing != null && matchedVol != null) {
            existing.copy(volumes = listOf(matchedVol))
        } else {
            EpubSiteDetector.createSingleVolumeCollection(
                epubUrl = epubUrl,
                refererUrl = refererUrl ?: _browserUrl.value,
                suggestedFileName = suggestedFileName
            )
        }
        _pendingDirectEpub.value = collection
    }

    fun importEpubVolumes(
        collection: DetectedEpubCollection,
        selectedVolumes: List<EpubVolumeCandidate>,
        grouping: EpubImportGrouping
    ) {
        if (selectedVolumes.isEmpty()) return
        val taskId = DownloadQueueManager.enqueueEpubImport(
            context = application,
            collection = collection,
            selectedVolumes = selectedVolumes,
            grouping = grouping
        )
        currentTaskId = taskId
        val label = if (selectedVolumes.size == 1) selectedVolumes.first().title else "${collection.seriesTitle} (${selectedVolumes.size} vol.)"
        _downloadToastMessage.value = "Import EPUB lancé : $label"
        _pendingDirectEpub.value = null
    }

    fun addNovelToLibrary(novel: NovelInfo, onComplete: () -> Unit = {}) {
        viewModelScope.launch {
            repository.addNovelToLibraryWithoutDownload(novel)
            _debugMessage.value = "✓ Roman ajouté à la bibliothèque !"
            onComplete()
        }
    }

    fun downloadNovelAdvanced(
        novel: NovelInfo,
        format: String,
        exportMode: String = "SINGLE_EPUB",
        startChap: Int,
        endChap: Int,
        onComplete: () -> Unit = {}
    ) {
        viewModelScope.launch {
            repository.prepareNovelForDownload(novel, exportMode)
            val taskId = DownloadQueueManager.enqueueDownload(
                context = application,
                novel = novel,
                format = format,
                exportMode = exportMode,
                startChap = startChap,
                endChap = endChap
            )
            currentTaskId = taskId
            _downloadToastMessage.value = "Téléchargement lancé : ${novel.title}"
            onComplete()
        }
    }

    fun relaunchNovelDownload(
        novel: NovelInfo,
        format: String,
        exportMode: String = "SINGLE_EPUB",
        startChap: Int,
        endChap: Int
    ) {
        viewModelScope.launch {
            repository.prepareNovelForDownload(novel, exportMode)
            val taskId = DownloadQueueManager.cancelExistingAndEnqueue(
                context = application,
                novel = novel,
                format = format,
                exportMode = exportMode,
                startChap = startChap,
                endChap = endChap
            )
            currentTaskId = taskId
            _downloadToastMessage.value = "Téléchargement relancé : ${novel.title}"
        }
    }

    fun relaunchTask(taskId: String) {
        val newId = DownloadQueueManager.relaunchTask(application, taskId)
        if (newId != null) {
            currentTaskId = newId
        }
    }

    fun cancelCurrentDownload() {
        currentTaskId?.let { taskId ->
            DownloadQueueManager.cancelTask(application, taskId)
        } ?: run {
            val active = DownloadQueueManager.tasks.value.firstOrNull {
                it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED
            }
            if (active != null) {
                DownloadQueueManager.cancelTask(application, active.id)
            }
        }
    }

    fun cancelTask(taskId: String) {
        DownloadQueueManager.cancelTask(application, taskId)
    }

    fun cancelAllDownloads() {
        DownloadQueueManager.cancelAll(application)
        _isDownloading.value = false
    }

    fun deleteTaskFiles(taskId: String): Boolean {
        return DownloadQueueManager.deleteDownloadedFilesForTask(application, taskId)
    }

    fun removeFromQueue(taskId: String) {
        DownloadQueueManager.removeFromQueue(taskId)
    }

    fun clearFinishedQueue() {
        DownloadQueueManager.clearFinished()
    }

    fun downloadNovel(novel: NovelInfo, onComplete: () -> Unit = {}) {
        downloadNovelAdvanced(novel, "EPUB", "SINGLE_EPUB", 1, -1, onComplete)
    }
}
