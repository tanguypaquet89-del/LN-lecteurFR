package com.nahrahviing.lecteurnovel.worker

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.nahrahviing.lecteurnovel.data.local.ChapterEntity
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.data.network.parsers.ParserManager
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import com.nahrahviing.lecteurnovel.data.translation.LocalAiTaskMode
import com.nahrahviing.lecteurnovel.data.translation.LocalModelId
import com.nahrahviing.lecteurnovel.data.translation.LocalModelManager
import com.nahrahviing.lecteurnovel.data.translation.ModelOrchestrator
import com.nahrahviing.lecteurnovel.data.translation.SourceLanguage
import com.nahrahviing.lecteurnovel.data.translation.TranslationPipeline
import com.nahrahviing.lecteurnovel.data.util.NovelContentCleaner
import com.nahrahviing.lecteurnovel.util.AppPreferences
import com.nahrahviing.lecteurnovel.util.NotificationHelper
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

@HiltWorker
class TranslationWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters,
    private val novelRepository: NovelRepository,
    private val localModelManager: LocalModelManager,
    private val modelOrchestrator: ModelOrchestrator,
    private val translationPipeline: TranslationPipeline
) : CoroutineWorker(context, workerParams) {

    companion object {
        const val UNIQUE_WORK_NAME = "local_ai_novel_translation"
        private const val NOTIFICATION_ID = 5301
        private const val SUB_BATCH_SIZE = 5

        const val KEY_TASK_MODE = "TASK_MODE"
        const val KEY_SOURCE_NOVEL_URL = "SOURCE_NOVEL_URL"
        const val KEY_START_INDEX = "START_INDEX"
        const val KEY_END_INDEX = "END_INDEX"
        const val KEY_SOURCE_LANG = "SOURCE_LANG"
        const val KEY_SKIP_EXISTING = "SKIP_EXISTING"

        const val KEY_NOVEL_TITLE = "NOVEL_TITLE"
        const val KEY_PASS_NUMBER = "PASS_NUMBER"
        const val KEY_PASS_LABEL = "PASS_LABEL"
        const val KEY_DETAIL_TEXT = "DETAIL_TEXT"
        const val KEY_PROGRESS = "PROGRESS"
        const val KEY_COMPLETED_COUNT = "COMPLETED_COUNT"
        const val KEY_ERROR = "ERROR"

        /**
         * Sélectionne la plage demandée par position 0-based dans la liste triée des chapitres,
         * indépendamment du fait que les `chapterIndex` en base commencent à 0 ou à 1.
         */
        internal fun selectTargetChapters(
            sortedChapters: List<ChapterEntity>,
            startIndex: Int,
            requestedEndIndex: Int
        ): List<ChapterEntity> {
            if (sortedChapters.isEmpty()) return emptyList()
            val safeStart = startIndex.coerceAtLeast(0)
            if (safeStart > sortedChapters.lastIndex) return emptyList()
            val safeEnd = if (requestedEndIndex < 0) {
                sortedChapters.lastIndex
            } else {
                minOf(requestedEndIndex, sortedChapters.lastIndex)
            }
            if (safeEnd < safeStart) return emptyList()
            return sortedChapters.subList(safeStart, safeEnd + 1)
        }

        private const val TAG = "TranslationWorker"

        internal fun displayChapterNumber(chapterIndex: Int): Int =
            if (chapterIndex <= 0) 1 else chapterIndex
    }

    private fun createForegroundInfo(
        mode: LocalAiTaskMode,
        title: String,
        progressPct: Int,
        statusText: String
    ): ForegroundInfo {
        val cancelIntent = WorkManager.getInstance(context).createCancelPendingIntent(id)
        val notification = NotificationHelper.createAiTaskNotification(
            context = context,
            isPolish = mode == LocalAiTaskMode.POLISH_FR_ONLY,
            novelTitle = title,
            progress = progressPct.coerceIn(0, 100),
            max = 100,
            statusText = statusText,
            cancelPendingIntent = cancelIntent
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private suspend fun setForegroundSafely(info: ForegroundInfo) {
        try {
            setForeground(info)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Sur Android 12+/15, un démarrage différé ou dépassement de quota dataSync peut bloquer FGS
            Log.w(TAG, "Impossible de promouvoir TranslationWorker en service de premier plan", e)
        }
    }

    private fun setForegroundAsyncSafely(info: ForegroundInfo) {
        try {
            setForegroundAsync(info)
        } catch (e: Exception) {
            Log.w(TAG, "Mise à jour de notification FGS ignorée", e)
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        NotificationHelper.initChannels(context)

        val mode = LocalAiTaskMode.fromKey(inputData.getString(KEY_TASK_MODE))
        val rawNovelUrl = inputData.getString(KEY_SOURCE_NOVEL_URL)
            ?: return@withContext Result.failure(workDataOf(KEY_ERROR to "Roman introuvable.", KEY_TASK_MODE to mode.key))

        val sourceNovelUrl = if (mode == LocalAiTaskMode.POLISH_FR_ONLY) {
            rawNovelUrl.removePrefix(SavedNovelEntity.AI_POLISHED_URL_PREFIX)
        } else {
            SavedNovelEntity.extractSourceUrl(rawNovelUrl)
        }
        val startIndex = inputData.getInt(KEY_START_INDEX, 0).coerceAtLeast(0)
        val requestedEndIndex = inputData.getInt(KEY_END_INDEX, -1)
        val sourceLanguage = SourceLanguage.fromCode(inputData.getString(KEY_SOURCE_LANG))
            ?: SourceLanguage.EN
        val skipExisting = inputData.getBoolean(KEY_SKIP_EXISTING, true)

        // Vérifier uniquement les modèles requis selon le mode
        if (mode == LocalAiTaskMode.POLISH_FR_ONLY) {
            if (!localModelManager.isModelInstalled(LocalModelId.LFM_2_5_2_6B)) {
                return@withContext Result.failure(
                    workDataOf(
                        KEY_TASK_MODE to mode.key,
                        KEY_ERROR to "Le modèle LFM2.5 2.6B doit être téléchargé dans les Paramètres pour lisser un roman."
                    )
                )
            }
        } else {
            if (!localModelManager.areAllModelsInstalled()) {
                return@withContext Result.failure(
                    workDataOf(
                        KEY_TASK_MODE to mode.key,
                        KEY_ERROR to "Les deux modèles (HY-MT1.5 1.8B et LFM2.5 2.6B) doivent être téléchargés dans les Paramètres."
                    )
                )
            }
        }

        val sourceNovel = novelRepository.getSavedNovelByUrl(sourceNovelUrl)
            ?: return@withContext Result.failure(
                workDataOf(
                    KEY_TASK_MODE to mode.key,
                    KEY_ERROR to "Le roman source doit d'abord être présent dans votre bibliothèque."
                )
            )

        val allSourceChapters = novelRepository.getChaptersForNovel(sourceNovelUrl)
            .sortedBy { it.chapterIndex }
        if (allSourceChapters.isEmpty()) {
            return@withContext Result.failure(
                workDataOf(
                    KEY_TASK_MODE to mode.key,
                    KEY_ERROR to "Aucun chapitre trouvé pour ce roman."
                )
            )
        }

        val targetChapters = selectTargetChapters(allSourceChapters, startIndex, requestedEndIndex)
        if (targetChapters.isEmpty()) {
            return@withContext Result.failure(
                workDataOf(
                    KEY_TASK_MODE to mode.key,
                    KEY_ERROR to "Aucun chapitre dans la plage sélectionnée."
                )
            )
        }

        val isPolish = mode == LocalAiTaskMode.POLISH_FR_ONLY
        val targetSectionLabel = if (isPolish) "« Lissés par IA »" else "« Traduits par IA »"

        try {
            setForegroundSafely(
                createForegroundInfo(
                    mode = mode,
                    title = sourceNovel.title,
                    progressPct = 0,
                    statusText = if (isPolish) "Préparation du lissage…" else "Préparation de la traduction…"
                )
            )

            // Filtrer les chapitres déjà traités si demandé
            val derivedUrl = if (isPolish) {
                SavedNovelEntity.buildAiPolishedUrl(sourceNovelUrl)
            } else {
                SavedNovelEntity.buildAiTranslatedUrl(sourceNovelUrl)
            }
            val alreadyProcessedIndices = if (skipExisting) {
                novelRepository.getChapterSummariesForNovel(derivedUrl)
                    .filter { it.isDownloaded }
                    .map { it.chapterIndex }
                    .toSet()
            } else emptySet()

            val chaptersToProcess = targetChapters.filter { it.chapterIndex !in alreadyProcessedIndices }
            if (chaptersToProcess.isEmpty()) {
                NotificationHelper.cancelNotification(context, NOTIFICATION_ID)
                return@withContext Result.success(
                    workDataOf(
                        KEY_TASK_MODE to mode.key,
                        KEY_NOVEL_TITLE to sourceNovel.title,
                        KEY_COMPLETED_COUNT to 0,
                        KEY_DETAIL_TEXT to if (isPolish) {
                            "Tous les chapitres sélectionnés sont déjà lissés."
                        } else {
                            "Tous les chapitres sélectionnés sont déjà traduits."
                        }
                    )
                )
            }

            // 1. Prérequis : télécharger localement tout chapitre source manquant (si roman web original)
            val readyChapters = if (!sourceNovel.isAiDerived) {
                ensureSourceChaptersDownloaded(mode, sourceNovel, chaptersToProcess)
            } else {
                chaptersToProcess.filter { it.content.isNotBlank() }
            }
            val skippedSourceCount = (chaptersToProcess.size - readyChapters.size).coerceAtLeast(0)

            if (readyChapters.isEmpty()) {
                NotificationHelper.cancelNotification(context, NOTIFICATION_ID)
                return@withContext Result.failure(
                    workDataOf(
                        KEY_TASK_MODE to mode.key,
                        KEY_SOURCE_NOVEL_URL to sourceNovelUrl,
                        KEY_NOVEL_TITLE to sourceNovel.title,
                        KEY_ERROR to "Impossible de récupérer le texte source des chapitres sélectionnés."
                    )
                )
            }

            // 2. Exécuter le pipeline par sous-lots de 5 chapitres sans recharger inutilement le modèle actif
            val subBatches = readyChapters.chunked(SUB_BATCH_SIZE)
            var totalCompleted = 0

            subBatches.forEachIndexed { batchIdx, batchChapters ->
                yield()
                if (isStopped) throw CancellationException("Traitement IA annulé par l'utilisateur")

                val batchWeight = 1f / subBatches.size.toFloat()
                val batchOffset = batchIdx * batchWeight
                val isLastBatch = batchIdx == subBatches.lastIndex
                val releaseAfterThisBatch = isLastBatch || modelOrchestrator.shouldReleaseBetweenBatches()

                val progressHandler: (com.nahrahviing.lecteurnovel.data.translation.PipelineProgressUpdate) -> Unit = { update ->
                    val globalProgress = (batchOffset + update.overallProgressRatio * batchWeight)
                        .coerceIn(0f, 0.99f)
                    val pct = (globalProgress * 100f).toInt()
                    val fullDetail = if (subBatches.size > 1) {
                        "Lot ${batchIdx + 1}/${subBatches.size} • ${update.detailText}"
                    } else {
                        update.detailText
                    }

                    setProgressAsync(
                        workDataOf(
                            KEY_TASK_MODE to mode.key,
                            KEY_SOURCE_NOVEL_URL to sourceNovelUrl,
                            KEY_NOVEL_TITLE to sourceNovel.title,
                            KEY_PASS_NUMBER to update.passNumber,
                            KEY_PASS_LABEL to update.passLabel,
                            KEY_DETAIL_TEXT to fullDetail,
                            KEY_PROGRESS to globalProgress
                        )
                    )
                    setForegroundAsyncSafely(
                        createForegroundInfo(
                            mode = mode,
                            title = sourceNovel.title,
                            progressPct = pct,
                            statusText = "${update.passLabel} — $fullDetail"
                        )
                    )
                }

                val count = if (isPolish) {
                    translationPipeline.polishChaptersBatch(
                        sourceNovel = sourceNovel,
                        sourceChapters = batchChapters,
                        releaseModelAtEnd = releaseAfterThisBatch,
                        isCancelled = { isStopped },
                        onProgress = progressHandler
                    )
                } else {
                    translationPipeline.translateChaptersBatch(
                        originalNovel = sourceNovel,
                        sourceChapters = batchChapters,
                        sourceLanguage = sourceLanguage,
                        releaseModelAtEnd = releaseAfterThisBatch,
                        isCancelled = { isStopped },
                        onProgress = progressHandler
                    )
                }
                totalCompleted += count
            }

            NotificationHelper.cancelNotification(context, NOTIFICATION_ID)
            NotificationHelper.showAiTaskCompleteNotification(
                context = context,
                isPolish = isPolish,
                novelTitle = sourceNovel.title,
                completedCount = totalCompleted,
                skippedCount = skippedSourceCount,
                notificationId = NOTIFICATION_ID + 1
            )

            val skippedText = if (skippedSourceCount > 0) {
                " ($skippedSourceCount chapitre(s) source inaccessible(s))"
            } else {
                ""
            }

            Result.success(
                workDataOf(
                    KEY_TASK_MODE to mode.key,
                    KEY_SOURCE_NOVEL_URL to sourceNovelUrl,
                    KEY_NOVEL_TITLE to sourceNovel.title,
                    KEY_COMPLETED_COUNT to totalCompleted,
                    KEY_PROGRESS to 1f,
                    KEY_DETAIL_TEXT to "$totalCompleted chapitre(s) enregistré(s) dans $targetSectionLabel.$skippedText"
                )
            )
        } catch (e: CancellationException) {
            NotificationHelper.cancelNotification(context, NOTIFICATION_ID)
            throw e
        } catch (e: Exception) {
            NotificationHelper.cancelNotification(context, NOTIFICATION_ID)
            Result.failure(
                workDataOf(
                    KEY_TASK_MODE to mode.key,
                    KEY_SOURCE_NOVEL_URL to sourceNovelUrl,
                    KEY_NOVEL_TITLE to sourceNovel.title,
                    KEY_ERROR to (e.localizedMessage ?: if (isPolish) {
                        "Erreur lors du lissage local."
                    } else {
                        "Erreur lors de la traduction locale."
                    })
                )
            )
        } finally {
            // Garantie absolue de libération de la RAM native en fin de Worker
            withContext(NonCancellable) {
                modelOrchestrator.releaseActiveModel()
            }
        }
    }

    /**
     * Télécharge automatiquement les chapitres originaux qui ne sont pas encore sur l'appareil
     * afin de garantir que la version source existe localement avant toute traduction ou lissage IA.
     */
    private suspend fun ensureSourceChaptersDownloaded(
        mode: LocalAiTaskMode,
        originalNovel: SavedNovelEntity,
        selectedChapters: List<ChapterEntity>
    ): List<ChapterEntity> {
        val missing = selectedChapters.filter { !it.isDownloaded || it.content.isBlank() }
        if (missing.isEmpty()) return selectedChapters

        val delayMs = AppPreferences(context).downloadChapterDelayMs
        val updatedMap = mutableMapOf<Int, ChapterEntity>()

        missing.forEachIndexed { idx, chap ->
            yield()
            if (isStopped) throw CancellationException("Téléchargement de l'original annulé")

            val detail = "Téléchargement du texte source : ${idx + 1}/${missing.size} (Ch. ${displayChapterNumber(chap.chapterIndex)})"
            val ratio = (idx.toFloat() / missing.size.toFloat()) * 0.15f
            setProgress(
                workDataOf(
                    KEY_TASK_MODE to mode.key,
                    KEY_SOURCE_NOVEL_URL to originalNovel.originalUrl,
                    KEY_NOVEL_TITLE to originalNovel.title,
                    KEY_PASS_NUMBER to 0,
                    KEY_PASS_LABEL to "Téléchargement du texte source",
                    KEY_DETAIL_TEXT to detail,
                    KEY_PROGRESS to ratio
                )
            )
            setForegroundSafely(createForegroundInfo(mode, originalNovel.title, (ratio * 100).toInt(), detail))

            var rawContent = ""
            var attempt = 0
            while (attempt < 3) {
                attempt++
                try {
                    rawContent = ParserManager.fetchChapterContent(chap.url, originalNovel.title)
                    if (rawContent.isNotBlank() && !rawContent.startsWith("Erreur")) break
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                if (attempt < 3) delay(800L * attempt)
            }

            val clean = NovelContentCleaner.cleanToPlainText(rawContent, originalNovel.title)
            if (clean.isNotBlank()) {
                novelRepository.updateChapterContent(
                    novelUrl = originalNovel.originalUrl,
                    index = chap.chapterIndex,
                    content = clean,
                    isDownloaded = true
                )
                updatedMap[chap.chapterIndex] = chap.copy(content = clean, isDownloaded = true)
            }
            if (delayMs > 0L && idx < missing.lastIndex) {
                delay(delayMs)
            }
        }

        return selectedChapters.mapNotNull { chap ->
            val resolved = updatedMap[chap.chapterIndex] ?: chap
            resolved.takeIf { it.content.isNotBlank() }
        }
    }
}
