package com.nahrahviing.lecteurnovel.data.translation

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.nahrahviing.lecteurnovel.util.AppPreferences
import com.nahrahviing.lecteurnovel.worker.ModelDownloadWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

enum class ModelInstallStatus {
    NOT_INSTALLED,
    QUEUED,
    DOWNLOADING,
    PAUSED_PARTIAL,
    INSTALLED,
    ERROR
}

data class LocalModelUiState(
    val spec: LocalModelSpec,
    val status: ModelInstallStatus,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = spec.estimatedSizeBytes,
    val statusDetail: String = "",
    val errorMessage: String? = null,
    val resolvedFileName: String? = null
) {
    val progressRatio: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class DeviceAiCapabilities(
    val totalRamGb: Double,
    val availableRamGb: Double,
    val freeStorageGb: Double,
    val isArm64Device: Boolean,
    val recommendedStrictUnload: Boolean
)

/**
 * Gère le cycle de vie 100 % optionnel des deux modèles GGUF Hugging Face
 * (`HY-MT1.5-1.8B` et `LFM2.5-2.6B`) et expose leur état réactif pour l'UI.
 */
@Singleton
class LocalModelManager @Inject constructor(
    context: Context
) {
    companion object {
        private const val TAG = "LocalModelManager"
    }

    private val appContext = context.applicationContext ?: context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = AppPreferences(appContext)
    private val workManager: WorkManager by lazy { WorkManager.getInstance(appContext) }
    private val activeWorkStates = mutableMapOf<LocalModelId, WorkInfo>()
    private val beforeDeleteHooks = mutableListOf<suspend (LocalModelId) -> Unit>()

    fun registerBeforeDeleteHook(hook: suspend (LocalModelId) -> Unit) {
        synchronized(beforeDeleteHooks) {
            beforeDeleteHooks.add(hook)
        }
    }

    private val _wifiOnlyDownload = MutableStateFlow(prefs.wifiOnlyModelDownload)
    val wifiOnlyDownload: StateFlow<Boolean> = _wifiOnlyDownload.asStateFlow()

    private val _memoryPolicy = MutableStateFlow(AiMemoryPolicy.fromStorageKey(prefs.aiMemoryPolicy))
    val memoryPolicy: StateFlow<AiMemoryPolicy> = _memoryPolicy.asStateFlow()

    private val _qualityProfile = MutableStateFlow(QualityModelProfile.fromStorageKey(prefs.aiQualityProfile))
    val qualityProfile: StateFlow<QualityModelProfile> = _qualityProfile.asStateFlow()

    private val _deviceCapabilities = MutableStateFlow(
        DeviceAiCapabilities(
            totalRamGb = 0.0,
            availableRamGb = 0.0,
            freeStorageGb = 0.0,
            isArm64Device = (Build.SUPPORTED_ABIS ?: emptyArray()).any { it.equals("arm64-v8a", ignoreCase = true) },
            recommendedStrictUnload = true
        )
    )
    val deviceCapabilities: StateFlow<DeviceAiCapabilities> = _deviceCapabilities.asStateFlow()

    private val _modelsState = MutableStateFlow(
        LocalModelCatalog.allSpecs.map { spec ->
            LocalModelUiState(
                spec = spec,
                status = ModelInstallStatus.NOT_INSTALLED,
                downloadedBytes = 0L,
                totalBytes = spec.estimatedSizeBytes,
                statusDetail = "Vérification…"
            )
        }
    )
    val modelsState: StateFlow<List<LocalModelUiState>> = _modelsState.asStateFlow()

    init {
        scope.launch {
            refreshStates()
        }
        observeDownloads()
    }

    private fun observeDownloads() {
        LocalModelCatalog.allSpecs.forEach { spec ->
            scope.launch {
                try {
                    workManager.getWorkInfosForUniqueWorkFlow(ModelDownloadWorker.uniqueWorkName(spec.id))
                        .collect { infos ->
                            val latest = infos.firstOrNull()
                            synchronized(activeWorkStates) {
                                if (latest != null) {
                                    activeWorkStates[spec.id] = latest
                                } else {
                                    activeWorkStates.remove(spec.id)
                                }
                            }
                            refreshStates()
                        }
                } catch (e: Exception) {
                    Log.w(TAG, "Erreur d'observation WorkManager pour ${spec.id}", e)
                }
            }
        }
    }

    fun refreshStates() {
        _deviceCapabilities.value = inspectDeviceCapabilities()
        _modelsState.value = buildSnapshotFromDisk()
    }

    fun setWifiOnlyDownload(enabled: Boolean) {
        _wifiOnlyDownload.value = enabled
        prefs.wifiOnlyModelDownload = enabled
    }

    fun setMemoryPolicy(policy: AiMemoryPolicy) {
        _memoryPolicy.value = policy
        prefs.aiMemoryPolicy = policy.storageKey
    }

    fun setQualityProfile(profile: QualityModelProfile) {
        _qualityProfile.value = profile
        prefs.aiQualityProfile = profile.storageKey
    }

    /**
     * Détermine quel modèle ONNX de contrôle qualité (Max LaBSE ou Lite E5-small) doit être utilisé
     * selon le profil choisi et les modèles réellement installés, ou `null` pour le mode déterministe pur.
     */
    fun resolveActiveQualityModelId(): LocalModelId? {
        val hasMax = isModelInstalled(LocalModelId.QUALITY_LABSE_MAX)
        val hasLite = isModelInstalled(LocalModelId.QUALITY_E5_LITE)
        return when (_qualityProfile.value) {
            QualityModelProfile.DETERMINISTIC_ONLY -> null
            QualityModelProfile.MAX_LABSE -> when {
                hasMax -> LocalModelId.QUALITY_LABSE_MAX
                hasLite -> LocalModelId.QUALITY_E5_LITE
                else -> null
            }
            QualityModelProfile.LITE_E5 -> when {
                hasLite -> LocalModelId.QUALITY_E5_LITE
                hasMax -> LocalModelId.QUALITY_LABSE_MAX
                else -> null
            }
            QualityModelProfile.AUTO -> when {
                hasMax -> LocalModelId.QUALITY_LABSE_MAX
                hasLite -> LocalModelId.QUALITY_E5_LITE
                else -> null
            }
        }
    }

    fun startDownload(modelId: LocalModelId) {
        if (LocalModelStorage.isModelInstalled(appContext, modelId)) {
            refreshStates()
            return
        }

        val networkType = if (_wifiOnlyDownload.value) {
            NetworkType.UNMETERED
        } else {
            NetworkType.CONNECTED
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(networkType)
            .setRequiresStorageNotLow(true)
            .build()

        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(ModelDownloadWorker.KEY_MODEL_ID to modelId.storageKey))
            .addTag("local_ai_model_download")
            .build()

        workManager.enqueueUniqueWork(
            ModelDownloadWorker.uniqueWorkName(modelId),
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun pauseDownload(modelId: LocalModelId) {
        workManager.cancelUniqueWork(ModelDownloadWorker.uniqueWorkName(modelId))
        refreshStates()
    }

    suspend fun deleteModel(modelId: LocalModelId): Long {
        val workName = ModelDownloadWorker.uniqueWorkName(modelId)
        workManager.cancelUniqueWork(workName)

        // Attendre brièvement l'arrêt effectif du Worker de téléchargement avant d'effacer le .part
        var attempts = 0
        while (attempts < 20) {
            val isStillRunning = synchronized(activeWorkStates) {
                activeWorkStates[modelId]?.state == WorkInfo.State.RUNNING
            }
            if (!isStillRunning) break
            delay(150L)
            attempts++
        }

        // Libérer le modèle de la RAM native s'il est actuellement chargé (llama.cpp ou ONNX Runtime)
        val hooksSnapshot = synchronized(beforeDeleteHooks) { beforeDeleteHooks.toList() }
        hooksSnapshot.forEach { hook ->
            try {
                hook.invoke(modelId)
            } catch (e: Exception) {
                Log.w(TAG, "Erreur lors du déchargement avant suppression de $modelId", e)
            }
        }

        val freed = LocalModelStorage.deleteModelFiles(appContext, modelId)
        synchronized(activeWorkStates) {
            activeWorkStates.remove(modelId)
        }
        refreshStates()
        return freed
    }

    fun isModelInstalled(modelId: LocalModelId): Boolean =
        LocalModelStorage.isModelInstalled(appContext, modelId)

    fun areAllModelsInstalled(): Boolean =
        LocalModelCatalog.coreTranslationSpecs.all { LocalModelStorage.isModelInstalled(appContext, it.id) }

    fun getInstalledModelFile(modelId: LocalModelId): File? {
        return if (LocalModelStorage.isModelInstalled(appContext, modelId)) {
            LocalModelStorage.getModelFile(appContext, modelId)
        } else null
    }

    fun getInstalledTokenizerFile(modelId: LocalModelId): File? {
        return if (LocalModelStorage.isModelInstalled(appContext, modelId)) {
            LocalModelStorage.getTokenizerFile(appContext, modelId)
        } else null
    }

    fun inspectDeviceCapabilities(): DeviceAiCapabilities {
        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)

        val totalRamGb = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
        val availRamGb = memInfo.availMem / (1024.0 * 1024.0 * 1024.0)
        val freeStorageGb = LocalModelStorage.getAvailableStorageBytes(appContext) / (1024.0 * 1024.0 * 1024.0)
        val isArm64 = (Build.SUPPORTED_ABIS ?: emptyArray()).any { it.equals("arm64-v8a", ignoreCase = true) }

        return DeviceAiCapabilities(
            totalRamGb = totalRamGb,
            availableRamGb = availRamGb,
            freeStorageGb = freeStorageGb,
            isArm64Device = isArm64,
            recommendedStrictUnload = totalRamGb < 11.5
        )
    }

    private fun buildSnapshotFromDisk(): List<LocalModelUiState> {
        return LocalModelCatalog.allSpecs.map { spec ->
            val workInfo = synchronized(activeWorkStates) { activeWorkStates[spec.id] }
            val meta = LocalModelStorage.loadMetadata(appContext, spec.id)
            val expectedTotal = meta?.sizeBytes?.takeIf { it > 0L } ?: spec.estimatedSizeBytes

            if (LocalModelStorage.isModelInstalled(appContext, spec.id)) {
                val installedSize = LocalModelStorage.getInstalledModelSizeBytes(appContext, spec.id)
                LocalModelUiState(
                    spec = spec,
                    status = ModelInstallStatus.INSTALLED,
                    downloadedBytes = installedSize,
                    totalBytes = installedSize,
                    statusDetail = "Prêt hors-ligne",
                    resolvedFileName = meta?.filePath ?: spec.defaultFileName
                )
            } else {
                val partialBytes = LocalModelStorage.getPartialSizeBytes(appContext, spec.id)
                when (workInfo?.state) {
                    WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                        LocalModelUiState(
                            spec = spec,
                            status = ModelInstallStatus.QUEUED,
                            downloadedBytes = partialBytes,
                            totalBytes = expectedTotal,
                            statusDetail = if (_wifiOnlyDownload.value) "En attente du Wi-Fi…" else "En file d'attente…",
                            resolvedFileName = meta?.filePath
                        )
                    }
                    WorkInfo.State.RUNNING -> {
                        val progBytes = workInfo.progress.getLong(ModelDownloadWorker.KEY_BYTES_DOWNLOADED, partialBytes)
                        val progTotal = workInfo.progress.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, expectedTotal)
                        val detail = workInfo.progress.getString(ModelDownloadWorker.KEY_STATUS_TEXT) ?: "Téléchargement…"
                        LocalModelUiState(
                            spec = spec,
                            status = ModelInstallStatus.DOWNLOADING,
                            downloadedBytes = maxOf(progBytes, partialBytes),
                            totalBytes = progTotal.takeIf { it > 0L } ?: expectedTotal,
                            statusDetail = detail,
                            resolvedFileName = meta?.filePath
                        )
                    }
                    WorkInfo.State.FAILED -> {
                        val err = workInfo.outputData.getString(ModelDownloadWorker.KEY_ERROR)
                            ?: "Échec du téléchargement"
                        LocalModelUiState(
                            spec = spec,
                            status = ModelInstallStatus.ERROR,
                            downloadedBytes = partialBytes,
                            totalBytes = expectedTotal,
                            statusDetail = "Erreur",
                            errorMessage = err,
                            resolvedFileName = meta?.filePath
                        )
                    }
                    else -> {
                        if (partialBytes > 0L) {
                            LocalModelUiState(
                                spec = spec,
                                status = ModelInstallStatus.PAUSED_PARTIAL,
                                downloadedBytes = partialBytes,
                                totalBytes = expectedTotal,
                                statusDetail = "En pause — reprise disponible",
                                resolvedFileName = meta?.filePath
                            )
                        } else {
                            LocalModelUiState(
                                spec = spec,
                                status = ModelInstallStatus.NOT_INSTALLED,
                                downloadedBytes = 0L,
                                totalBytes = expectedTotal,
                                statusDetail = "Optionnel — non téléchargé",
                                resolvedFileName = meta?.filePath
                            )
                        }
                    }
                }
            }
        }
    }
}
