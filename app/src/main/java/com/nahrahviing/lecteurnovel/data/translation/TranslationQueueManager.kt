package com.nahrahviing.lecteurnovel.data.translation

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.worker.TranslationWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

enum class LocalAiTaskMode(val key: String) {
    TRANSLATE_3_PASS("TRANSLATE_3_PASS"),
    POLISH_FR_ONLY("POLISH_FR_ONLY");

    companion object {
        fun fromKey(key: String?): LocalAiTaskMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: TRANSLATE_3_PASS
    }
}

data class ActiveTranslationUiState(
    val sourceNovelUrl: String,
    val novelTitle: String,
    val mode: LocalAiTaskMode = LocalAiTaskMode.TRANSLATE_3_PASS,
    val passNumber: Int,
    val passLabel: String,
    val detailText: String,
    val progressRatio: Float,
    val isRunning: Boolean,
    val isStopping: Boolean = false,
    val queuedCount: Int = 0,
    val errorMessage: String? = null
)

@Singleton
class TranslationQueueManager @Inject constructor(
    context: Context
) {
    companion object {
        private const val TAG = "TranslationQueueManager"
        private const val TAG_PREFIX_MODE = "ai_mode::"
        private const val TAG_PREFIX_TITLE = "ai_title::"
        private const val TAG_PREFIX_URL = "ai_url::"
    }

    private val appContext = context.applicationContext ?: context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workManager: WorkManager by lazy { WorkManager.getInstance(appContext) }

    private val _activeTranslation = MutableStateFlow<ActiveTranslationUiState?>(null)
    val activeTranslation: StateFlow<ActiveTranslationUiState?> = _activeTranslation.asStateFlow()

    @Volatile
    private var cancelRequested = false

    init {
        scope.launch {
            try {
                workManager.getWorkInfosForUniqueWorkFlow(TranslationWorker.UNIQUE_WORK_NAME)
                    .collect { infos ->
                        if (infos.isEmpty()) {
                            cancelRequested = false
                            _activeTranslation.value = null
                            return@collect
                        }
                        val runningInfo = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
                        val pendingInfos = infos.filter {
                            it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
                        }
                        val failedInfo = infos.lastOrNull { it.state == WorkInfo.State.FAILED }

                        val info = runningInfo ?: pendingInfos.firstOrNull() ?: failedInfo ?: infos.last()
                        val queuedBehind = if (runningInfo != null) {
                            pendingInfos.size
                        } else {
                            (pendingInfos.size - 1).coerceAtLeast(0)
                        }

                        val tagMode = extractTagValue(info.tags, TAG_PREFIX_MODE)?.let { LocalAiTaskMode.fromKey(it) }
                        val tagTitle = extractTagValue(info.tags, TAG_PREFIX_TITLE)
                        val tagUrl = extractTagValue(info.tags, TAG_PREFIX_URL)

                        when (info.state) {
                            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                                val current = _activeTranslation.value
                                val mode = info.progress.getString(TranslationWorker.KEY_TASK_MODE)
                                    ?.let { LocalAiTaskMode.fromKey(it) }
                                    ?: tagMode
                                    ?: current?.mode
                                    ?: LocalAiTaskMode.TRANSLATE_3_PASS
                                val title = info.progress.getString(TranslationWorker.KEY_NOVEL_TITLE)
                                    ?: tagTitle
                                    ?: current?.novelTitle
                                    ?: "Roman"
                                _activeTranslation.value = ActiveTranslationUiState(
                                    sourceNovelUrl = info.progress.getString(TranslationWorker.KEY_SOURCE_NOVEL_URL)
                                        ?: tagUrl
                                        ?: current?.sourceNovelUrl.orEmpty(),
                                    novelTitle = title,
                                    mode = mode,
                                    passNumber = 0,
                                    passLabel = if (cancelRequested) "Arrêt en cours…" else "En file d'attente…",
                                    detailText = if (cancelRequested) {
                                        "Annulation de la file d'attente…"
                                    } else if (mode == LocalAiTaskMode.POLISH_FR_ONLY) {
                                        "Démarrage imminent du lissage local (LFM2.5)"
                                    } else {
                                        "Démarrage imminent de la traduction locale"
                                    },
                                    progressRatio = 0f,
                                    isRunning = true,
                                    isStopping = cancelRequested,
                                    queuedCount = queuedBehind
                                )
                            }
                            WorkInfo.State.RUNNING -> {
                                val prog = info.progress
                                val current = _activeTranslation.value
                                val mode = prog.getString(TranslationWorker.KEY_TASK_MODE)
                                    ?.let { LocalAiTaskMode.fromKey(it) }
                                    ?: tagMode
                                    ?: current?.mode
                                    ?: LocalAiTaskMode.TRANSLATE_3_PASS
                                val title = prog.getString(TranslationWorker.KEY_NOVEL_TITLE)
                                    ?: tagTitle
                                    ?: current?.novelTitle
                                    ?: "Roman"
                                val baseDetail = prog.getString(TranslationWorker.KEY_DETAIL_TEXT) ?: ""
                                val detailWithQueue = if (cancelRequested) {
                                    "Fin du bloc en cours et libération de la RAM…"
                                } else if (queuedBehind > 0) {
                                    "$baseDetail • +$queuedBehind en file"
                                } else {
                                    baseDetail
                                }
                                _activeTranslation.value = ActiveTranslationUiState(
                                    sourceNovelUrl = prog.getString(TranslationWorker.KEY_SOURCE_NOVEL_URL)
                                        ?: tagUrl
                                        ?: current?.sourceNovelUrl.orEmpty(),
                                    novelTitle = title,
                                    mode = mode,
                                    passNumber = prog.getInt(TranslationWorker.KEY_PASS_NUMBER, 0),
                                    passLabel = if (cancelRequested) {
                                        "Arrêt en cours…"
                                    } else {
                                        prog.getString(TranslationWorker.KEY_PASS_LABEL)
                                            ?: if (mode == LocalAiTaskMode.POLISH_FR_ONLY) "Lissage local…" else "Traduction locale…"
                                    },
                                    detailText = detailWithQueue,
                                    progressRatio = prog.getFloat(TranslationWorker.KEY_PROGRESS, 0f),
                                    isRunning = true,
                                    isStopping = cancelRequested,
                                    queuedCount = queuedBehind
                                )
                            }
                            WorkInfo.State.FAILED -> {
                                cancelRequested = false
                                val err = info.outputData.getString(TranslationWorker.KEY_ERROR)
                                val current = _activeTranslation.value
                                val mode = info.outputData.getString(TranslationWorker.KEY_TASK_MODE)
                                    ?.let { LocalAiTaskMode.fromKey(it) }
                                    ?: tagMode
                                    ?: current?.mode
                                    ?: LocalAiTaskMode.TRANSLATE_3_PASS
                                val title = info.outputData.getString(TranslationWorker.KEY_NOVEL_TITLE)
                                    ?: tagTitle
                                    ?: current?.novelTitle
                                    ?: "Roman"
                                if (!err.isNullOrBlank()) {
                                    _activeTranslation.value = ActiveTranslationUiState(
                                        sourceNovelUrl = info.outputData.getString(TranslationWorker.KEY_SOURCE_NOVEL_URL)
                                            ?: tagUrl.orEmpty(),
                                        novelTitle = title,
                                        mode = mode,
                                        passNumber = 0,
                                        passLabel = if (mode == LocalAiTaskMode.POLISH_FR_ONLY) "Échec du lissage" else "Échec de traduction",
                                        detailText = err,
                                        progressRatio = 0f,
                                        isRunning = false,
                                        isStopping = false,
                                        errorMessage = err
                                    )
                                } else {
                                    _activeTranslation.value = null
                                }
                            }
                            WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED -> {
                                cancelRequested = false
                                _activeTranslation.value = null
                            }
                        }
                    }
            } catch (e: Exception) {
                Log.w(TAG, "Erreur d'observation de la file de traduction WorkManager", e)
            }
        }
    }

    private fun extractTagValue(tags: Set<String>, prefix: String): String? =
        tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.takeIf { it.isNotBlank() }

    private fun buildConstraints(): Constraints = Constraints.Builder()
        .setRequiresStorageNotLow(true)
        .build()

    fun enqueueTranslation(
        novel: SavedNovelEntity,
        startIndex: Int,
        endIndex: Int,
        sourceLanguage: SourceLanguage,
        skipAlreadyTranslated: Boolean
    ) {
        cancelRequested = false
        val canonicalSourceUrl = SavedNovelEntity.extractSourceUrl(novel.sourceNovelUrl ?: novel.originalUrl)
        if (_activeTranslation.value?.isRunning != true) {
            _activeTranslation.value = ActiveTranslationUiState(
                sourceNovelUrl = canonicalSourceUrl,
                novelTitle = novel.title,
                mode = LocalAiTaskMode.TRANSLATE_3_PASS,
                passNumber = 0,
                passLabel = "Préparation…",
                detailText = "Mise en file de la traduction locale",
                progressRatio = 0f,
                isRunning = true
            )
        }

        val request = OneTimeWorkRequestBuilder<TranslationWorker>()
            .setConstraints(buildConstraints())
            .setInputData(
                workDataOf(
                    TranslationWorker.KEY_TASK_MODE to LocalAiTaskMode.TRANSLATE_3_PASS.key,
                    TranslationWorker.KEY_SOURCE_NOVEL_URL to canonicalSourceUrl,
                    TranslationWorker.KEY_NOVEL_TITLE to novel.title,
                    TranslationWorker.KEY_START_INDEX to startIndex.coerceAtLeast(0),
                    TranslationWorker.KEY_END_INDEX to endIndex,
                    TranslationWorker.KEY_SOURCE_LANG to sourceLanguage.code,
                    TranslationWorker.KEY_SKIP_EXISTING to skipAlreadyTranslated
                )
            )
            .addTag("local_ai_translation")
            .addTag("$TAG_PREFIX_MODE${LocalAiTaskMode.TRANSLATE_3_PASS.key}")
            .addTag("$TAG_PREFIX_TITLE${novel.title.take(80)}")
            .addTag("$TAG_PREFIX_URL$canonicalSourceUrl")
            .build()

        workManager.enqueueUniqueWork(
            TranslationWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }

    fun enqueuePolish(
        novel: SavedNovelEntity,
        startIndex: Int,
        endIndex: Int,
        skipAlreadyPolished: Boolean
    ) {
        cancelRequested = false
        val sourceUrl = if (novel.isAiPolished) {
            novel.sourceNovelUrl ?: novel.originalUrl.removePrefix(SavedNovelEntity.AI_POLISHED_URL_PREFIX)
        } else {
            novel.originalUrl
        }
        if (_activeTranslation.value?.isRunning != true) {
            _activeTranslation.value = ActiveTranslationUiState(
                sourceNovelUrl = sourceUrl,
                novelTitle = novel.title,
                mode = LocalAiTaskMode.POLISH_FR_ONLY,
                passNumber = 0,
                passLabel = "Préparation…",
                detailText = "Mise en file du lissage local (LFM2.5)",
                progressRatio = 0f,
                isRunning = true
            )
        }

        val request = OneTimeWorkRequestBuilder<TranslationWorker>()
            .setConstraints(buildConstraints())
            .setInputData(
                workDataOf(
                    TranslationWorker.KEY_TASK_MODE to LocalAiTaskMode.POLISH_FR_ONLY.key,
                    TranslationWorker.KEY_SOURCE_NOVEL_URL to sourceUrl,
                    TranslationWorker.KEY_NOVEL_TITLE to novel.title,
                    TranslationWorker.KEY_START_INDEX to startIndex.coerceAtLeast(0),
                    TranslationWorker.KEY_END_INDEX to endIndex,
                    TranslationWorker.KEY_SOURCE_LANG to "FR",
                    TranslationWorker.KEY_SKIP_EXISTING to skipAlreadyPolished
                )
            )
            .addTag("local_ai_polish")
            .addTag("$TAG_PREFIX_MODE${LocalAiTaskMode.POLISH_FR_ONLY.key}")
            .addTag("$TAG_PREFIX_TITLE${novel.title.take(80)}")
            .addTag("$TAG_PREFIX_URL$sourceUrl")
            .build()

        workManager.enqueueUniqueWork(
            TranslationWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }

    fun cancelTranslation() {
        val current = _activeTranslation.value
        workManager.cancelUniqueWork(TranslationWorker.UNIQUE_WORK_NAME)
        if (current != null && current.isRunning) {
            // Garder la bannière visible en mode « Arrêt en cours… » tant que le bloc C++ natif se termine
            cancelRequested = true
            _activeTranslation.value = current.copy(
                passLabel = "Arrêt en cours…",
                detailText = "Fin du bloc en cours et libération de la RAM…",
                isStopping = true
            )
        } else {
            cancelRequested = false
            _activeTranslation.value = null
        }
    }

    fun dismissError() {
        if (_activeTranslation.value?.isRunning == false) {
            _activeTranslation.value = null
        }
    }
}
