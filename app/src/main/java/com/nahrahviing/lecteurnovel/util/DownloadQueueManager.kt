package com.nahrahviing.lecteurnovel.util

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.worker.DownloadWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    CANCELLED,
    FAILED
}

data class DownloadTask(
    val id: String,
    val novelUrl: String,
    val novelTitle: String,
    val coverUrl: String,
    val author: String,
    val format: String,
    val exportMode: String,
    val startChap: Int,
    val endChap: Int,
    val totalChapters: Int,
    val currentChapter: Int = 0,
    val progress: Float = 0f,
    val statusMessage: String = "En attente...",
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val outputPath: String? = null,
    val fileSizeBytes: Long = 0L,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null
)

/**
 * Gestionnaire de file d'attente de téléchargements asynchrones adossé à WorkManager.
 */
object DownloadQueueManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val observerJobs = ConcurrentHashMap<String, Job>()
    private val epubPayloads = ConcurrentHashMap<String, Triple<com.nahrahviing.lecteurnovel.data.epub.DetectedEpubCollection, List<com.nahrahviing.lecteurnovel.data.epub.EpubVolumeCandidate>, com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping>>()

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val _activeCount = MutableStateFlow(0)
    val activeCount: StateFlow<Int> = _activeCount.asStateFlow()

    private fun updateActiveCount() {
        _activeCount.value = _tasks.value.count {
            it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING
        }
    }

    /**
     * Réhydrate les tâches WorkManager encore actives après un redémarrage du processus.
     */
    fun syncWithWorkManager(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            try {
                val workManager = WorkManager.getInstance(appContext)
                val infos = withContext(Dispatchers.IO) {
                    workManager.getWorkInfosByTag("novel_download").get()
                }
                val activeInfos = infos.filter { !it.state.isFinished }
                for (info in activeInfos) {
                    val taskId = info.id.toString()
                    if (_tasks.value.none { it.id == taskId }) {
                        val restoredTotal = info.progress.getInt(DownloadWorker.KEY_TOTAL_CHAPTERS, 1).coerceAtLeast(1)
                        val restored = DownloadTask(
                            id = taskId,
                            novelUrl = info.progress.getString(DownloadWorker.KEY_NOVEL_URL) ?: "",
                            novelTitle = info.progress.getString(DownloadWorker.KEY_NOVEL_TITLE) ?: "Téléchargement en cours",
                            coverUrl = "",
                            author = "",
                            format = info.progress.getString(DownloadWorker.KEY_FORMAT) ?: "EPUB",
                            exportMode = info.progress.getString(DownloadWorker.KEY_EXPORT_MODE) ?: "SINGLE_EPUB",
                            startChap = info.progress.getInt(DownloadWorker.KEY_START_CHAP, 1),
                            endChap = info.progress.getInt(DownloadWorker.KEY_END_CHAP, restoredTotal),
                            totalChapters = restoredTotal,
                            currentChapter = info.progress.getInt(DownloadWorker.KEY_CURRENT_CHAPTER, 0),
                            progress = info.progress.getFloat(DownloadWorker.KEY_PROGRESS, 0f),
                            statusMessage = info.progress.getString(DownloadWorker.KEY_STATUS) ?: "Reprise du téléchargement...",
                            status = if (info.state == WorkInfo.State.RUNNING) DownloadStatus.DOWNLOADING else DownloadStatus.QUEUED
                        )
                        _tasks.update { listOf(restored) + it }
                        updateActiveCount()
                    }
                    observeWork(workManager, info.id, taskId)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun observeWork(workManager: WorkManager, workId: UUID, taskId: String) {
        observerJobs.remove(taskId)?.cancel()
        val job = scope.launch {
            workManager.getWorkInfoByIdFlow(workId).collect { workInfo ->
                if (workInfo != null) {
                    handleWorkInfoUpdate(taskId, workInfo)
                    if (workInfo.state.isFinished) {
                        observerJobs.remove(taskId)?.cancel()
                    }
                }
            }
        }
        observerJobs[taskId] = job
    }

    fun enqueueDownload(
        context: Context,
        novel: NovelInfo,
        format: String,
        exportMode: String = "SINGLE_EPUB",
        startChap: Int = 1,
        endChap: Int = -1
    ): String {
        val totalChaps = novel.chapters.size
        val validStart = maxOf(1, startChap)
        val validEnd = if (endChap == -1) totalChaps else minOf(totalChaps, endChap)
        val targetCount = maxOf(0, validEnd - validStart + 1)

        val data = workDataOf(
            DownloadWorker.KEY_NOVEL_URL to novel.originalUrl,
            DownloadWorker.KEY_NOVEL_TITLE to novel.title,
            DownloadWorker.KEY_FORMAT to format,
            DownloadWorker.KEY_EXPORT_MODE to exportMode,
            DownloadWorker.KEY_START_CHAP to validStart,
            DownloadWorker.KEY_END_CHAP to validEnd
        )

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val workRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(data)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag("novel_download")
            .build()

        val taskId = workRequest.id.toString()

        val newTask = DownloadTask(
            id = taskId,
            novelUrl = novel.originalUrl,
            novelTitle = novel.title.ifBlank { "Roman inconnu" },
            coverUrl = novel.coverUrl,
            author = novel.author,
            format = format,
            exportMode = exportMode,
            startChap = validStart,
            endChap = validEnd,
            totalChapters = targetCount,
            currentChapter = 0,
            progress = 0f,
            statusMessage = "En attente dans la file...",
            status = DownloadStatus.QUEUED
        )

        _tasks.update { listOf(newTask) + it }
        updateActiveCount()

        val workManager = WorkManager.getInstance(context.applicationContext)
        workManager.enqueue(workRequest)
        observeWork(workManager, workRequest.id, taskId)

        return taskId
    }

    fun enqueueEpubImport(
        context: Context,
        collection: com.nahrahviing.lecteurnovel.data.epub.DetectedEpubCollection,
        selectedVolumes: List<com.nahrahviing.lecteurnovel.data.epub.EpubVolumeCandidate>,
        grouping: com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping
    ): String {
        val volumesJson = kotlinx.serialization.json.Json.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(
                com.nahrahviing.lecteurnovel.data.epub.EpubVolumeCandidate.serializer()
            ),
            selectedVolumes
        )

        val exportModeLabel = if (grouping == com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping.MERGE_INTO_ONE_NOVEL) {
            "IMPORTED_EPUB_SERIES"
        } else {
            "IMPORTED_EPUB"
        }

        val data = workDataOf(
            com.nahrahviing.lecteurnovel.worker.EpubImportWorker.KEY_SERIES_TITLE to collection.seriesTitle,
            com.nahrahviing.lecteurnovel.worker.EpubImportWorker.KEY_SERIES_URL to collection.sourceUrl,
            com.nahrahviing.lecteurnovel.worker.EpubImportWorker.KEY_AUTHOR to collection.author,
            com.nahrahviing.lecteurnovel.worker.EpubImportWorker.KEY_COVER_URL to collection.coverUrl,
            com.nahrahviing.lecteurnovel.worker.EpubImportWorker.KEY_SYNOPSIS to collection.synopsis,
            com.nahrahviing.lecteurnovel.worker.EpubImportWorker.KEY_GENRES to collection.genres.joinToString(", "),
            com.nahrahviing.lecteurnovel.worker.EpubImportWorker.KEY_GROUPING to grouping.name,
            com.nahrahviing.lecteurnovel.worker.EpubImportWorker.KEY_VOLUMES_JSON to volumesJson
        )

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val workRequest = OneTimeWorkRequestBuilder<com.nahrahviing.lecteurnovel.worker.EpubImportWorker>()
            .setInputData(data)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag("novel_download")
            .build()

        val taskId = workRequest.id.toString()

        val displayTitle = if (selectedVolumes.size == 1) {
            selectedVolumes.first().title
        } else {
            "${collection.seriesTitle} (${selectedVolumes.size} vol.)"
        }

        val newTask = DownloadTask(
            id = taskId,
            novelUrl = collection.sourceUrl,
            novelTitle = displayTitle,
            coverUrl = collection.coverUrl,
            author = collection.author.ifBlank { collection.sourceSite },
            format = "EPUB",
            exportMode = exportModeLabel,
            startChap = 1,
            endChap = selectedVolumes.size,
            totalChapters = selectedVolumes.size,
            currentChapter = 0,
            progress = 0f,
            statusMessage = "Préparation de l'import EPUB...",
            status = DownloadStatus.QUEUED
        )

        _tasks.update { listOf(newTask) + it }
        epubPayloads[taskId] = Triple(collection, selectedVolumes, grouping)
        updateActiveCount()

        val workManager = WorkManager.getInstance(context.applicationContext)
        workManager.enqueue(workRequest)
        observeWork(workManager, workRequest.id, taskId)

        return taskId
    }

    private fun handleWorkInfoUpdate(taskId: String, workInfo: WorkInfo) {
        _tasks.update { list ->
            val currentTasks = list.toMutableList()
            val index = currentTasks.indexOfFirst { it.id == taskId }
            if (index < 0) return@update list

            val existing = currentTasks[index]
            when (workInfo.state) {
                WorkInfo.State.ENQUEUED -> {
                    val attempt = workInfo.runAttemptCount
                    val statusMsg = if (attempt > 0) {
                        "Nouvelle tentative en cours (#$attempt)..."
                    } else {
                        "En attente dans la file..."
                    }
                    currentTasks[index] = existing.copy(
                        status = DownloadStatus.QUEUED,
                        statusMessage = statusMsg
                    )
                }
                WorkInfo.State.RUNNING -> {
                    val progress = workInfo.progress.getFloat(DownloadWorker.KEY_PROGRESS, existing.progress)
                    val statusMsg = workInfo.progress.getString(DownloadWorker.KEY_STATUS) ?: existing.statusMessage
                    val reportedTitle = workInfo.progress.getString(DownloadWorker.KEY_NOVEL_TITLE)?.takeIf { it.isNotBlank() }
                    val reportedTotal = workInfo.progress.getInt(DownloadWorker.KEY_TOTAL_CHAPTERS, 0)
                    val totalChaps = if (reportedTotal > 0) reportedTotal else existing.totalChapters
                    val reportedCurrent = workInfo.progress.getInt(DownloadWorker.KEY_CURRENT_CHAPTER, -1)
                    val currentChap = if (reportedCurrent >= 0) {
                        reportedCurrent.coerceIn(0, maxOf(totalChaps, 1))
                    } else {
                        (progress * totalChaps).toInt().coerceIn(0, maxOf(totalChaps, 1))
                    }
                    currentTasks[index] = existing.copy(
                        novelTitle = reportedTitle ?: existing.novelTitle,
                        totalChapters = totalChaps,
                        status = DownloadStatus.DOWNLOADING,
                        progress = progress,
                        currentChapter = currentChap,
                        statusMessage = statusMsg.ifBlank { "Téléchargement en cours..." }
                    )
                }
                WorkInfo.State.SUCCEEDED -> {
                    val outPath = workInfo.outputData.getString("OUTPUT_PATH") ?: existing.outputPath
                    currentTasks[index] = existing.copy(
                        status = DownloadStatus.COMPLETED,
                        progress = 1f,
                        currentChapter = existing.totalChapters,
                        statusMessage = "✓ Téléchargement terminé",
                        outputPath = outPath,
                        finishedAt = System.currentTimeMillis()
                    )
                    if (!outPath.isNullOrBlank()) {
                        scope.launch(Dispatchers.IO) {
                            val computedSize = runCatching {
                                val f = File(outPath)
                                if (f.exists()) {
                                    if (f.isDirectory) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else f.length()
                                } else 0L
                            }.getOrDefault(0L)
                            if (computedSize > 0L) {
                                _tasks.update { tasksList ->
                                    tasksList.map { t ->
                                        if (t.id == taskId) t.copy(fileSizeBytes = computedSize) else t
                                    }
                                }
                            }
                        }
                    }
                }
                WorkInfo.State.FAILED -> {
                    val error = workInfo.outputData.getString(DownloadWorker.KEY_ERROR) ?: "Erreur de téléchargement"
                    currentTasks[index] = existing.copy(
                        status = DownloadStatus.FAILED,
                        statusMessage = error,
                        errorMessage = error,
                        finishedAt = System.currentTimeMillis()
                    )
                }
                WorkInfo.State.CANCELLED -> {
                    currentTasks[index] = existing.copy(
                        status = DownloadStatus.CANCELLED,
                        statusMessage = "Téléchargement annulé",
                        finishedAt = System.currentTimeMillis()
                    )
                }
                else -> {}
            }
            currentTasks
        }
        updateActiveCount()
    }

    fun cancelTask(context: Context, taskId: String) {
        try {
            WorkManager.getInstance(context.applicationContext).cancelWorkById(UUID.fromString(taskId))
            observerJobs.remove(taskId)?.cancel()
            _tasks.update { list ->
                list.map {
                    if (it.id == taskId) {
                        it.copy(
                            status = DownloadStatus.CANCELLED,
                            statusMessage = "Téléchargement annulé",
                            finishedAt = System.currentTimeMillis()
                        )
                    } else it
                }
            }
            updateActiveCount()
        } catch (_: Exception) {
        }
    }

    fun cancelAll(context: Context) {
        try {
            WorkManager.getInstance(context.applicationContext).cancelAllWorkByTag("novel_download")
            observerJobs.values.forEach { it.cancel() }
            observerJobs.clear()
            _tasks.update { list ->
                list.map { task ->
                    if (task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.DOWNLOADING) {
                        task.copy(
                            status = DownloadStatus.CANCELLED,
                            statusMessage = "Téléchargement annulé",
                            finishedAt = System.currentTimeMillis()
                        )
                    } else task
                }
            }
            updateActiveCount()
        } catch (_: Exception) {
        }
    }

    fun deleteDownloadedFilesForTask(context: Context, taskId: String): Boolean {
        val task = _tasks.value.find { it.id == taskId } ?: return false
        var deleted = false
        task.outputPath?.let { path ->
            if (com.nahrahviing.lecteurnovel.data.backup.BackupManager.isPathWithinAllowedAppStorage(context, path)) {
                try {
                    val f = File(path)
                    if (f.exists()) {
                        deleted = if (f.isDirectory) f.deleteRecursively() else f.delete()
                    }
                } catch (_: Exception) {
                }
            }
        }
        removeFromQueue(taskId)
        return deleted
    }

    fun removeFromQueue(taskId: String) {
        observerJobs.remove(taskId)?.cancel()
        _tasks.update { list -> list.filterNot { it.id == taskId } }
        updateActiveCount()
    }

    fun relaunchTask(context: Context, taskId: String): String? {
        val task = _tasks.value.find { it.id == taskId } ?: return null

        val epubPayload = epubPayloads[taskId]
        if (epubPayload != null) {
            if (task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.DOWNLOADING) {
                cancelTask(context, taskId)
            }
            removeFromQueue(taskId)
            return enqueueEpubImport(context, epubPayload.first, epubPayload.second, epubPayload.third)
        }

        if (task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.DOWNLOADING) {
            cancelTask(context, taskId)
        }

        val data = workDataOf(
            DownloadWorker.KEY_NOVEL_URL to task.novelUrl,
            DownloadWorker.KEY_NOVEL_TITLE to task.novelTitle,
            DownloadWorker.KEY_FORMAT to task.format,
            DownloadWorker.KEY_EXPORT_MODE to task.exportMode,
            DownloadWorker.KEY_START_CHAP to task.startChap,
            DownloadWorker.KEY_END_CHAP to task.endChap
        )

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val workRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(data)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag("novel_download")
            .build()

        val newTaskId = workRequest.id.toString()

        val updatedTask = task.copy(
            id = newTaskId,
            currentChapter = 0,
            progress = 0f,
            statusMessage = "En attente dans la file...",
            status = DownloadStatus.QUEUED,
            errorMessage = null,
            finishedAt = null
        )

        _tasks.update { list -> list.map { if (it.id == taskId) updatedTask else it } }
        updateActiveCount()

        val workManager = WorkManager.getInstance(context.applicationContext)
        workManager.enqueue(workRequest)
        observeWork(workManager, workRequest.id, newTaskId)

        return newTaskId
    }

    fun cancelExistingAndEnqueue(
        context: Context,
        novel: NovelInfo,
        format: String,
        exportMode: String = "SINGLE_EPUB",
        startChap: Int = 1,
        endChap: Int = -1
    ): String {
        val activeTasks = _tasks.value.filter {
            it.novelUrl == novel.originalUrl &&
                (it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING)
        }
        for (t in activeTasks) {
            cancelTask(context, t.id)
        }
        return enqueueDownload(context, novel, format, exportMode, startChap, endChap)
    }

    fun getActiveTaskForNovel(novelUrl: String): DownloadTask? {
        return _tasks.value.find {
            it.novelUrl == novelUrl &&
                (it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING)
        }
    }

    fun clearFinished() {
        _tasks.update { list ->
            list.filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING }
        }
        updateActiveCount()
    }
}
