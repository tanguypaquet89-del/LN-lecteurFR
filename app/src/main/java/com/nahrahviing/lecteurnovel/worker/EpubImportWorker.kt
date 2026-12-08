package com.nahrahviing.lecteurnovel.worker

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping
import com.nahrahviing.lecteurnovel.data.epub.EpubImporter
import com.nahrahviing.lecteurnovel.data.epub.EpubRemoteDownloader
import com.nahrahviing.lecteurnovel.data.epub.EpubVolumeCandidate
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import com.nahrahviing.lecteurnovel.util.AutoDriveBackupManager
import com.nahrahviing.lecteurnovel.util.DrivePreferences
import com.nahrahviing.lecteurnovel.util.NotificationHelper
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Worker WorkManager dédié au téléchargement et à l'importation en arrière-plan d'un ou plusieurs
 * volumes EPUB (depuis `server.elscione.com`, `cyrisia.com` Light Novels, `staging.ranobe.app`, etc.)
 * directement dans la bibliothèque Room de l'application.
 */
@HiltWorker
class EpubImportWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: NovelRepository
) : CoroutineWorker(context, workerParams) {

    companion object {
        const val KEY_SERIES_TITLE = "EPUB_SERIES_TITLE"
        const val KEY_SERIES_URL = "EPUB_SERIES_URL"
        const val KEY_AUTHOR = "EPUB_AUTHOR"
        const val KEY_COVER_URL = "EPUB_COVER_URL"
        const val KEY_SYNOPSIS = "EPUB_SYNOPSIS"
        const val KEY_GENRES = "EPUB_GENRES"
        const val KEY_GROUPING = "EPUB_GROUPING"
        const val KEY_VOLUMES_JSON = "EPUB_VOLUMES_JSON"

        private val json = Json { ignoreUnknownKeys = true }
    }

    private fun getNotificationId(): Int {
        return 2000 + (id.hashCode() and 0x7FFFFFFF) % 10000
    }

    private fun createForegroundInfo(
        title: String,
        current: Int,
        total: Int,
        status: String
    ): ForegroundInfo {
        val cancelPendingIntent = WorkManager.getInstance(context).createCancelPendingIntent(id)
        val notifId = getNotificationId()
        val notification = NotificationHelper.createDownloadNotification(
            context = context,
            novelTitle = title,
            progress = current,
            max = total,
            statusText = status,
            cancelPendingIntent = cancelPendingIntent
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val seriesTitle = inputData.getString(KEY_SERIES_TITLE)?.takeIf { it.isNotBlank() } ?: "Light Novel"
        val seriesUrl = inputData.getString(KEY_SERIES_URL)?.takeIf { it.isNotBlank() }
            ?: return@withContext Result.failure(workDataOf(DownloadWorker.KEY_ERROR to "URL de série EPUB manquante."))
        val author = inputData.getString(KEY_AUTHOR) ?: ""
        val coverUrl = inputData.getString(KEY_COVER_URL) ?: ""
        val synopsis = inputData.getString(KEY_SYNOPSIS) ?: ""
        val genres = inputData.getString(KEY_GENRES)
            ?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()
        val grouping = runCatching {
            EpubImportGrouping.valueOf(
                inputData.getString(KEY_GROUPING) ?: EpubImportGrouping.MERGE_INTO_ONE_NOVEL.name
            )
        }.getOrDefault(EpubImportGrouping.MERGE_INTO_ONE_NOVEL)

        val volumesJson = inputData.getString(KEY_VOLUMES_JSON)
            ?: return@withContext Result.failure(workDataOf(DownloadWorker.KEY_ERROR to "Liste de volumes EPUB manquante."))
        val volumes = runCatching {
            json.decodeFromString<List<EpubVolumeCandidate>>(volumesJson)
        }.getOrDefault(emptyList())

        if (volumes.isEmpty()) {
            return@withContext Result.failure(workDataOf(DownloadWorker.KEY_ERROR to "Aucun volume EPUB sélectionné."))
        }

        val totalVolumes = volumes.size

        fun progressData(
            progress: Float,
            status: String,
            currentVol: Int,
            outputPath: String? = null
        ) = workDataOf(
            DownloadWorker.KEY_NOVEL_URL to seriesUrl,
            DownloadWorker.KEY_NOVEL_TITLE to seriesTitle,
            DownloadWorker.KEY_FORMAT to "EPUB",
            DownloadWorker.KEY_EXPORT_MODE to if (grouping == EpubImportGrouping.MERGE_INTO_ONE_NOVEL) {
                "IMPORTED_EPUB_SERIES"
            } else {
                "IMPORTED_EPUB"
            },
            DownloadWorker.KEY_START_CHAP to 1,
            DownloadWorker.KEY_END_CHAP to totalVolumes,
            DownloadWorker.KEY_CURRENT_CHAPTER to currentVol,
            DownloadWorker.KEY_TOTAL_CHAPTERS to totalVolumes,
            DownloadWorker.KEY_PROGRESS to progress.coerceIn(0f, 1f),
            DownloadWorker.KEY_STATUS to status,
            "OUTPUT_PATH" to outputPath
        )

        NotificationHelper.initChannels(context)

        try {
            var importedCount = 0
            var lastOutputPath: String? = null
            var lastErrorMsg: String? = null

            volumes.forEachIndexed { idx, volume ->
                if (isStopped) throw CancellationException("Import EPUB annulé")

                val volNumber = idx + 1
                val baseProgress = idx.toFloat() / totalVolumes.toFloat()
                val volSlice = 1f / totalVolumes.toFloat()

                val dlLabel = "Téléchargement Vol. $volNumber/$totalVolumes : ${volume.title}"
                setProgress(progressData(baseProgress, dlLabel, idx))
                runCatching {
                    setForeground(createForegroundInfo(seriesTitle, (baseProgress * 100).toInt(), 100, dlLabel))
                }

                try {
                    val epubFile = EpubRemoteDownloader.downloadVolumeEpub(
                        context = context,
                        volume = volume,
                        seriesTitle = seriesTitle,
                        isCancelled = { isStopped }
                    ) { downloaded, total ->
                        val ratio = if (total > 0L) {
                            (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0.35f
                        }
                        val overall = baseProgress + (volSlice * 0.75f * ratio)
                        val mb = downloaded / (1024.0 * 1024.0)
                        val statusMsg = String.format(
                            java.util.Locale.US,
                            "Vol. %d/%d — %.1f Mo téléchargés",
                            volNumber,
                            totalVolumes,
                            mb
                        )
                        setProgress(progressData(overall, statusMsg, idx))
                        runCatching {
                            setForeground(createForegroundInfo(seriesTitle, (overall * 100).toInt(), 100, statusMsg))
                        }
                    }

                    if (isStopped) throw CancellationException("Import EPUB annulé")

                    val parseProgress = baseProgress + volSlice * 0.85f
                    val parseStatus = "Extraction des chapitres (Vol. $volNumber/$totalVolumes)..."
                    setProgress(progressData(parseProgress, parseStatus, idx))
                    runCatching {
                        setForeground(createForegroundInfo(seriesTitle, (parseProgress * 100).toInt(), 100, parseStatus))
                    }

                    val parsed = EpubImporter.parseEpubFile(epubFile, fallbackTitle = volume.title)
                    if (parsed.chapters.isEmpty()) {
                        throw IllegalStateException("Aucun chapitre lisible trouvé dans ${volume.title}.")
                    }

                    repository.importParsedEpubVolume(
                        parsedBook = parsed,
                        epubFile = epubFile,
                        volumeUrl = volume.url,
                        volumeLabel = volume.title,
                        seriesTitle = seriesTitle,
                        seriesUrl = seriesUrl,
                        fallbackAuthor = author,
                        fallbackCoverUrl = coverUrl,
                        fallbackSynopsis = synopsis,
                        fallbackGenres = genres,
                        grouping = grouping
                    )

                    importedCount++
                    lastOutputPath = epubFile.absolutePath

                    val doneProgress = volNumber.toFloat() / totalVolumes.toFloat()
                    setProgress(progressData(doneProgress, "Vol. $volNumber/$totalVolumes importé (${parsed.chapters.size} chap.)", volNumber, lastOutputPath))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastErrorMsg = e.localizedMessage ?: "Erreur sur ${volume.title}"
                    if (totalVolumes == 1) throw e
                }
            }

            if (importedCount == 0) {
                NotificationHelper.cancelNotification(context, getNotificationId())
                return@withContext Result.failure(
                    workDataOf(DownloadWorker.KEY_ERROR to (lastErrorMsg ?: "Aucun volume EPUB n'a pu être importé."))
                )
            }

            NotificationHelper.showDownloadCompleteNotification(context, seriesTitle, getNotificationId() + 1)
            setProgress(
                progressData(
                    progress = 1f,
                    status = "✓ $importedCount/$totalVolumes volume(s) EPUB importé(s)",
                    currentVol = importedCount,
                    outputPath = lastOutputPath
                )
            )

            if (DrivePreferences.isAutoBackupEnabled(context)) {
                AutoDriveBackupManager.triggerImmediateBackup(context)
            }

            Result.success(workDataOf("OUTPUT_PATH" to lastOutputPath))
        } catch (e: CancellationException) {
            NotificationHelper.cancelNotification(context, getNotificationId())
            throw e
        } catch (e: Exception) {
            NotificationHelper.cancelNotification(context, getNotificationId())
            Result.failure(
                workDataOf(DownloadWorker.KEY_ERROR to (e.localizedMessage ?: "Échec de l'import EPUB"))
            )
        }
    }
}
