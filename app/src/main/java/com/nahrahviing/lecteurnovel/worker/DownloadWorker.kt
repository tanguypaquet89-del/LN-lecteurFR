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
import com.nahrahviing.lecteurnovel.data.network.parsers.ParserManager
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import com.nahrahviing.lecteurnovel.util.AutoDriveBackupManager
import com.nahrahviing.lecteurnovel.util.DrivePreferences
import com.nahrahviing.lecteurnovel.util.NotificationHelper
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@HiltWorker
class DownloadWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: NovelRepository
) : CoroutineWorker(context, workerParams) {

    companion object {
        const val NOTIFICATION_ID = 1001
        const val KEY_NOVEL_URL = "NOVEL_URL"
        const val KEY_NOVEL_TITLE = "NOVEL_TITLE"
        const val KEY_FORMAT = "FORMAT"
        const val KEY_EXPORT_MODE = "EXPORT_MODE"
        const val KEY_START_CHAP = "START_CHAP"
        const val KEY_END_CHAP = "END_CHAP"
        const val KEY_PROGRESS = "PROGRESS"
        const val KEY_STATUS = "STATUS"
        const val KEY_ERROR = "ERROR"
        const val KEY_TOTAL_CHAPTERS = "TOTAL_CHAPTERS"
        const val KEY_CURRENT_CHAPTER = "CURRENT_CHAPTER"
    }

    private fun getNotificationId(): Int {
        return 1000 + (id.hashCode() and 0x7FFFFFFF) % 10000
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
            ForegroundInfo(
                notifId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val novelUrl = inputData.getString(KEY_NOVEL_URL)
            ?: return@withContext Result.failure(workDataOf(KEY_ERROR to "URL du roman manquante."))
        val format = inputData.getString(KEY_FORMAT) ?: "EPUB"
        val exportMode = inputData.getString(KEY_EXPORT_MODE) ?: "SINGLE_EPUB"
        val startChap = inputData.getInt(KEY_START_CHAP, 1)
        val endChap = inputData.getInt(KEY_END_CHAP, -1)
        var novelTitle = inputData.getString(KEY_NOVEL_TITLE) ?: "Roman"

        fun progressData(
            progress: Float,
            status: String,
            currentChap: Int = 0,
            totalChaps: Int = 0,
            outputPath: String? = null
        ) = workDataOf(
            KEY_NOVEL_URL to novelUrl,
            KEY_NOVEL_TITLE to novelTitle,
            KEY_FORMAT to format,
            KEY_EXPORT_MODE to exportMode,
            KEY_START_CHAP to startChap,
            KEY_END_CHAP to endChap,
            KEY_CURRENT_CHAPTER to currentChap,
            KEY_TOTAL_CHAPTERS to totalChaps,
            KEY_PROGRESS to progress,
            KEY_STATUS to status,
            "OUTPUT_PATH" to outputPath
        )

        NotificationHelper.initChannels(context)

        try {
            runCatching { setForeground(createForegroundInfo(novelTitle, 0, 100, "Analyse du roman...")) }
            setProgress(progressData(0f, "Analyse du roman..."))

            // Priorité à l'extraction fraîche, avec repli sur les chapitres déjà enregistrés dans Room
            // (ex: extraits par la WebView du navigateur si le site bloque l'accès direct en arrière-plan).
            val novel = ParserManager.extractNovel(novelUrl)
                ?: repository.buildNovelInfoFromDb(novelUrl)

            if (novel == null) {
                NotificationHelper.cancelNotification(context, getNotificationId())
                return@withContext if (runAttemptCount < 3) {
                    Result.retry()
                } else {
                    Result.failure(workDataOf(KEY_ERROR to "Impossible de récupérer les chapitres (site protégé ou hors-ligne)."))
                }
            }

            if (novel.title.isNotBlank()) {
                novelTitle = novel.title
            }

            if (isStopped) {
                NotificationHelper.cancelNotification(context, getNotificationId())
                return@withContext Result.failure(workDataOf(KEY_ERROR to "Téléchargement annulé"))
            }

            val validStart = maxOf(1, startChap)
            val validEnd = if (endChap == -1) novel.chapters.size else minOf(novel.chapters.size, endChap)

            if (novel.chapters.isEmpty() || validStart > validEnd) {
                NotificationHelper.cancelNotification(context, getNotificationId())
                return@withContext if (novel.chapters.isEmpty() && runAttemptCount < 3) {
                    Result.retry()
                } else {
                    Result.failure(workDataOf(KEY_ERROR to "Aucun chapitre valide à télécharger pour ce roman."))
                }
            }

            val subset = novel.chapters.subList(validStart - 1, validEnd)
            val modeLabel = if (exportMode == "SEPARATE_CHAPTERS") "fichiers séparés" else "$format unique"

            val outPath = repository.downloadNovelWithConfig(
                novel = novel,
                format = format,
                exportMode = exportMode,
                chaptersSubset = subset,
                isCancelled = { isStopped }
            ) { current, total ->
                if (isStopped) return@downloadNovelWithConfig
                val safeTotal = maxOf(1, total)
                val progressRatio = (current.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f)
                val statusText = "Téléchargement ($format - $modeLabel) : $current / $total"

                setProgress(progressData(progressRatio, statusText, current, total))
                runCatching { setForeground(createForegroundInfo(novelTitle, current, safeTotal, statusText)) }
            }

            if (isStopped) {
                NotificationHelper.cancelNotification(context, getNotificationId())
                return@withContext Result.failure(workDataOf(KEY_ERROR to "Téléchargement annulé"))
            }

            NotificationHelper.showDownloadCompleteNotification(context, novelTitle, getNotificationId() + 1)
            setProgress(progressData(1f, "Terminé", subset.size, subset.size, outPath))

            if (DrivePreferences.isAutoBackupEnabled(context)) {
                AutoDriveBackupManager.triggerImmediateBackup(context)
            }

            Result.success(workDataOf("OUTPUT_PATH" to outPath))
        } catch (e: CancellationException) {
            NotificationHelper.cancelNotification(context, getNotificationId())
            throw e
        } catch (e: Exception) {
            NotificationHelper.cancelNotification(context, getNotificationId())
            val isPermanentError = e is SecurityException ||
                e is IllegalArgumentException ||
                e is IllegalStateException
            if (!isPermanentError && runAttemptCount < 3) {
                Result.retry()
            } else {
                Result.failure(workDataOf(KEY_ERROR to (e.localizedMessage ?: "Erreur de téléchargement")))
            }
        }
    }
}
