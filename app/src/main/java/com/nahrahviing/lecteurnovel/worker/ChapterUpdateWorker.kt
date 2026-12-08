package com.nahrahviing.lecteurnovel.worker

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.nahrahviing.lecteurnovel.data.network.parsers.ParserManager
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import com.nahrahviing.lecteurnovel.util.AutoDriveBackupManager
import com.nahrahviing.lecteurnovel.util.DrivePreferences
import com.nahrahviing.lecteurnovel.util.NotificationHelper
import com.nahrahviing.lecteurnovel.util.UpdatePreferences
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@HiltWorker
class ChapterUpdateWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: NovelRepository
) : CoroutineWorker(context, workerParams) {

    private fun createProgressForegroundInfo(checked: Int, total: Int): ForegroundInfo {
        val notification = NotificationHelper.createDownloadNotification(
            context = context,
            novelTitle = "Vérification des nouveaux chapitres",
            progress = checked,
            max = maxOf(1, total),
            statusText = "$checked / $total roman(s) vérifié(s)"
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(FOREGROUND_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        NotificationHelper.initChannels(context)

        try {
            val savedNovels = repository.getAllSavedNovelsSync()
            if (savedNovels.isEmpty()) {
                UpdatePreferences.setLastCheckInfo(context, System.currentTimeMillis(), 0)
                return@withContext Result.success(workDataOf(KEY_NEW_CHAPTERS_COUNT to 0))
            }

            val eligibleNovels = savedNovels.filterNot { savedNovel ->
                savedNovel.isAiDerived ||
                    savedNovel.exportMode.startsWith("IMPORTED_EPUB") ||
                    savedNovel.originalUrl.startsWith("local_epub://") ||
                    savedNovel.originalUrl.startsWith(com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity.AI_TRANSLATED_URL_PREFIX) ||
                    savedNovel.originalUrl.startsWith(com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity.AI_POLISHED_URL_PREFIX)
            }

            if (eligibleNovels.size >= 5) {
                runCatching { setForeground(createProgressForegroundInfo(0, eligibleNovels.size)) }
            }

            var totalNewChaptersFound = 0

            eligibleNovels.forEachIndexed { idx, savedNovel ->
                if (isStopped) return@forEachIndexed
                if (eligibleNovels.size >= 5) {
                    runCatching { setForeground(createProgressForegroundInfo(idx + 1, eligibleNovels.size)) }
                }

                try {
                    val onlineNovel = ParserManager.extractNovel(savedNovel.originalUrl) ?: return@forEachIndexed
                    val existingChapters = repository.getChaptersForNovel(savedNovel.originalUrl)
                    val existingUrls = existingChapters.map { it.url }.toSet()

                    val newChapters = onlineNovel.chapters.filter { it.url !in existingUrls }

                    if (newChapters.isNotEmpty()) {
                        val syncedCount = repository.syncNewChaptersForNovel(savedNovel, newChapters)
                        totalNewChaptersFound += syncedCount

                        val detailMsg = if (savedNovel.exportMode == "SINGLE_EPUB" || savedNovel.exportMode == "SINGLE_FILE") {
                            "${savedNovel.title} : $syncedCount nouveau(x) chapitre(s) intégré(s) à votre fichier !"
                        } else {
                            "${savedNovel.title} : $syncedCount nouveau(x) chapitre(s) ajouté(s) !"
                        }

                        val safeNotifId = UPDATE_NOTIFICATION_ID_BASE +
                            (savedNovel.originalUrl.hashCode() and 0x7FFFFFFF) % 10_000
                        NotificationHelper.showChapterUpdateNotification(
                            context = context,
                            novelTitle = savedNovel.title,
                            newChaptersCount = syncedCount,
                            notificationId = safeNotifId,
                            detailText = detailMsg
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }

            NotificationHelper.cancelNotification(context, FOREGROUND_NOTIFICATION_ID)
            UpdatePreferences.setLastCheckInfo(context, System.currentTimeMillis(), totalNewChaptersFound)

            if (totalNewChaptersFound > 0 && DrivePreferences.isAutoBackupEnabled(context)) {
                AutoDriveBackupManager.triggerImmediateBackup(context)
            }

            Result.success(workDataOf(KEY_NEW_CHAPTERS_COUNT to totalNewChaptersFound))
        } catch (e: CancellationException) {
            NotificationHelper.cancelNotification(context, FOREGROUND_NOTIFICATION_ID)
            throw e
        } catch (_: Exception) {
            NotificationHelper.cancelNotification(context, FOREGROUND_NOTIFICATION_ID)
            Result.retry()
        }
    }

    companion object {
        const val WORK_NAME = "periodic_chapter_update_work"
        const val MANUAL_WORK_NAME = "manual_chapter_update_work"
        const val KEY_NEW_CHAPTERS_COUNT = "NEW_CHAPTERS_COUNT"
        private const val FOREGROUND_NOTIFICATION_ID = 19_999
        private const val UPDATE_NOTIFICATION_ID_BASE = 20_000
    }
}
