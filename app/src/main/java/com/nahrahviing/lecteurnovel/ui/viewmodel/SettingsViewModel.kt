package com.nahrahviing.lecteurnovel.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.api.client.googleapis.extensions.android.gms.auth.UserRecoverableAuthIOException
import com.nahrahviing.lecteurnovel.data.backup.BackupManager
import com.nahrahviing.lecteurnovel.data.backup.BackupValidationResult
import com.nahrahviing.lecteurnovel.data.backup.RestoreResult
import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.data.network.parsers.ParserManager
import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicParserConfig
import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicParserManager
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import com.nahrahviing.lecteurnovel.data.sync.GoogleDriveSyncManager
import com.nahrahviing.lecteurnovel.data.translation.AiMemoryPolicy
import com.nahrahviing.lecteurnovel.data.translation.DeviceAiCapabilities
import com.nahrahviing.lecteurnovel.data.translation.LocalModelId
import com.nahrahviing.lecteurnovel.data.translation.LocalModelManager
import com.nahrahviing.lecteurnovel.data.translation.LocalModelUiState
import com.nahrahviing.lecteurnovel.data.translation.QualityModelProfile
import com.nahrahviing.lecteurnovel.util.AppPreferences
import com.nahrahviing.lecteurnovel.util.AutoDriveBackupManager
import com.nahrahviing.lecteurnovel.util.ChapterUpdateManager
import com.nahrahviing.lecteurnovel.util.DownloadQueueManager
import com.nahrahviing.lecteurnovel.util.DrivePreferences
import com.nahrahviing.lecteurnovel.util.StorageCacheManager
import com.nahrahviing.lecteurnovel.util.StorageSummary
import com.nahrahviing.lecteurnovel.util.UpdatePreferences
import com.nahrahviing.lecteurnovel.worker.ChapterUpdateWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: NovelRepository,
    private val backupManager: BackupManager,
    val googleDriveSyncManager: GoogleDriveSyncManager,
    private val localModelManager: LocalModelManager,
    private val application: Application
) : ViewModel() {

    val dynamicParsers: StateFlow<List<DynamicParserConfig>> = DynamicParserManager.parsersConfig
    val localModelsState: StateFlow<List<LocalModelUiState>> = localModelManager.modelsState
    val wifiOnlyModelDownload: StateFlow<Boolean> = localModelManager.wifiOnlyDownload
    val aiMemoryPolicy: StateFlow<AiMemoryPolicy> = localModelManager.memoryPolicy
    val aiQualityProfile: StateFlow<QualityModelProfile> = localModelManager.qualityProfile
    val deviceAiCapabilities: StateFlow<DeviceAiCapabilities> = localModelManager.deviceCapabilities
    private val appPreferences by lazy { AppPreferences(application) }

    private val _storageSummary = MutableStateFlow<StorageSummary?>(null)
    val storageSummary: StateFlow<StorageSummary?> = _storageSummary.asStateFlow()

    private val _isAutoUpdateEnabled = MutableStateFlow(true)
    val isAutoUpdateEnabled: StateFlow<Boolean> = _isAutoUpdateEnabled.asStateFlow()

    private val _lastCheckTimestamp = MutableStateFlow(0L)
    val lastCheckTimestamp: StateFlow<Long> = _lastCheckTimestamp.asStateFlow()

    private val _lastNewChaptersCount = MutableStateFlow(0)
    val lastNewChaptersCount: StateFlow<Int> = _lastNewChaptersCount.asStateFlow()

    private val _isCheckingUpdates = MutableStateFlow(false)
    val isCheckingUpdates: StateFlow<Boolean> = _isCheckingUpdates.asStateFlow()

    private val _updateCheckResult = MutableStateFlow<String?>(null)
    val updateCheckResult: StateFlow<String?> = _updateCheckResult.asStateFlow()

    private val _isProcessingBackup = MutableStateFlow(false)
    val isProcessingBackup: StateFlow<Boolean> = _isProcessingBackup.asStateFlow()

    private val _backupStatusMessage = MutableStateFlow<String?>(null)
    val backupStatusMessage: StateFlow<String?> = _backupStatusMessage.asStateFlow()

    private val _recoverableAuthIntent = MutableStateFlow<Intent?>(null)
    val recoverableAuthIntent: StateFlow<Intent?> = _recoverableAuthIntent.asStateFlow()

    private val _isAutoDriveBackupEnabled = MutableStateFlow(false)
    val isAutoDriveBackupEnabled: StateFlow<Boolean> = _isAutoDriveBackupEnabled.asStateFlow()

    private val _isAutoEpubSyncEnabled = MutableStateFlow(true)
    val isAutoEpubSyncEnabled: StateFlow<Boolean> = _isAutoEpubSyncEnabled.asStateFlow()

    private val _lastDriveBackupTimestamp = MutableStateFlow(0L)
    val lastDriveBackupTimestamp: StateFlow<Long> = _lastDriveBackupTimestamp.asStateFlow()

    private val _lastDriveBackupStatus = MutableStateFlow<String?>(null)
    val lastDriveBackupStatus: StateFlow<String?> = _lastDriveBackupStatus.asStateFlow()

    private val _driveConnectedEmail = MutableStateFlow<String?>(null)
    val driveConnectedEmail: StateFlow<String?> = _driveConnectedEmail.asStateFlow()

    // Préférences de lecture par défaut
    private val _readerThemeMode = MutableStateFlow(appPreferences.readerThemeMode)
    val readerThemeMode: StateFlow<String> = _readerThemeMode.asStateFlow()

    private val _isPagedReadingMode = MutableStateFlow(appPreferences.isPagedReadingMode)
    val isPagedReadingMode: StateFlow<Boolean> = _isPagedReadingMode.asStateFlow()

    private val _readerFontMode = MutableStateFlow(appPreferences.readerFontMode)
    val readerFontMode: StateFlow<String> = _readerFontMode.asStateFlow()

    private val _readerFontSize = MutableStateFlow(appPreferences.readerFontSize)
    val readerFontSize: StateFlow<Float> = _readerFontSize.asStateFlow()

    private val _readerLineHeight = MutableStateFlow(appPreferences.readerLineHeight)
    val readerLineHeight: StateFlow<Float> = _readerLineHeight.asStateFlow()

    private val _keepScreenOn = MutableStateFlow(appPreferences.keepScreenOn)
    val keepScreenOn: StateFlow<Boolean> = _keepScreenOn.asStateFlow()

    private val _autoScrollSpeed = MutableStateFlow(appPreferences.autoScrollSpeed)
    val autoScrollSpeed: StateFlow<Int> = _autoScrollSpeed.asStateFlow()

    private val _downloadChapterDelayMs = MutableStateFlow(400L)
    val downloadChapterDelayMs: StateFlow<Long> = _downloadChapterDelayMs.asStateFlow()

    private val _autoDownloadOnRestore = MutableStateFlow(appPreferences.autoDownloadOnRestore)
    val autoDownloadOnRestore: StateFlow<Boolean> = _autoDownloadOnRestore.asStateFlow()

    private var lastAccount: GoogleSignInAccount? = null
    private var lastAction: String? = null
    private var updateCheckJob: Job? = null

    init {
        _downloadChapterDelayMs.value = appPreferences.downloadChapterDelayMs
        refreshStorageSummary()
        loadUpdateSettings()
        loadDriveSettings()
    }

    fun setReaderThemeMode(mode: String) {
        _readerThemeMode.value = mode
        appPreferences.readerThemeMode = mode
    }

    fun setPagedReadingMode(paged: Boolean) {
        _isPagedReadingMode.value = paged
        appPreferences.isPagedReadingMode = paged
    }

    fun setReaderFontMode(font: String) {
        _readerFontMode.value = font
        appPreferences.readerFontMode = font
    }

    fun setReaderFontSize(size: Float) {
        _readerFontSize.value = size
        appPreferences.readerFontSize = size
    }

    fun setReaderLineHeight(height: Float) {
        _readerLineHeight.value = height
        appPreferences.readerLineHeight = height
    }

    fun setKeepScreenOn(keep: Boolean) {
        _keepScreenOn.value = keep
        appPreferences.keepScreenOn = keep
    }

    fun setAutoScrollSpeed(speed: Int) {
        _autoScrollSpeed.value = speed
        appPreferences.autoScrollSpeed = speed
    }

    fun setDownloadChapterDelayMs(delayMs: Long) {
        _downloadChapterDelayMs.value = delayMs
        appPreferences.downloadChapterDelayMs = delayMs
    }

    fun setAutoDownloadOnRestore(enabled: Boolean) {
        _autoDownloadOnRestore.value = enabled
        appPreferences.autoDownloadOnRestore = enabled
    }

    fun setWifiOnlyModelDownload(enabled: Boolean) {
        localModelManager.setWifiOnlyDownload(enabled)
    }

    fun setAiMemoryPolicy(policy: AiMemoryPolicy) {
        localModelManager.setMemoryPolicy(policy)
    }

    fun setAiQualityProfile(profile: QualityModelProfile) {
        localModelManager.setQualityProfile(profile)
    }

    fun downloadLocalModel(modelId: LocalModelId) {
        localModelManager.startDownload(modelId)
    }

    fun pauseLocalModelDownload(modelId: LocalModelId) {
        localModelManager.pauseDownload(modelId)
    }

    fun deleteLocalModel(modelId: LocalModelId, onDeleted: (Long) -> Unit = {}) {
        viewModelScope.launch {
            val freed = withContext(Dispatchers.IO) {
                localModelManager.deleteModel(modelId)
            }
            refreshStorageSummary()
            onDeleted(freed)
        }
    }

    fun clearRecoverableAuthIntent() {
        _recoverableAuthIntent.value = null
    }

    fun retryPendingDriveAction() {
        val account = lastAccount ?: return
        when (lastAction) {
            "backup" -> startDriveBackup(account)
            "restore" -> startDriveRestore(account)
            "sync_epubs" -> syncAllEpubs(account)
        }
    }

    private fun loadDriveSettings() {
        _isAutoDriveBackupEnabled.value = DrivePreferences.isAutoBackupEnabled(application)
        _isAutoEpubSyncEnabled.value = DrivePreferences.isAutoEpubSyncEnabled(application)
        _lastDriveBackupTimestamp.value = DrivePreferences.getLastBackupTimestamp(application)
        _lastDriveBackupStatus.value = DrivePreferences.getLastBackupStatus(application)
        val lastAcc = try {
            GoogleSignIn.getLastSignedInAccount(application)
        } catch (_: Throwable) {
            null
        }
        _driveConnectedEmail.value = lastAcc?.email ?: DrivePreferences.getConnectedAccountEmail(application)
    }

    fun setAutoDriveBackupEnabled(enabled: Boolean, account: GoogleSignInAccount? = null) {
        _isAutoDriveBackupEnabled.value = enabled
        DrivePreferences.setAutoBackupEnabled(application, enabled)
        if (account != null) {
            DrivePreferences.setConnectedAccountEmail(application, account.email)
            _driveConnectedEmail.value = account.email
        }
        if (enabled) {
            AutoDriveBackupManager.schedulePeriodicBackup(application)
            AutoDriveBackupManager.triggerImmediateBackup(application)
            _backupStatusMessage.value = "Sauvegarde automatique sur Google Drive activée"
        } else {
            AutoDriveBackupManager.cancelPeriodicBackup(application)
            _backupStatusMessage.value = "Sauvegarde automatique désactivée"
        }
        loadDriveSettings()
    }

    fun setAutoEpubSyncEnabled(enabled: Boolean) {
        _isAutoEpubSyncEnabled.value = enabled
        DrivePreferences.setAutoEpubSyncEnabled(application, enabled)
        _backupStatusMessage.value = if (enabled) {
            "Enregistrement automatique des EPUB sur Drive activé"
        } else {
            "Enregistrement des EPUB sur Drive désactivé"
        }
    }

    fun syncAllEpubs(account: GoogleSignInAccount) {
        lastAccount = account
        lastAction = "sync_epubs"
        _driveConnectedEmail.value = account.email
        DrivePreferences.setConnectedAccountEmail(application, account.email)

        viewModelScope.launch {
            _isProcessingBackup.value = true
            _backupStatusMessage.value = "Synchronisation des fichiers EPUB sur Drive..."
            try {
                val epubsToSync = withContext(Dispatchers.IO) {
                    val savedNovels = repository.getAllSavedNovelsSync()
                    val list = mutableListOf<Pair<String, File>>()
                    for (novel in savedNovels) {
                        val path = novel.epubFilePath
                        if (!path.isNullOrBlank()) {
                            val file = File(path)
                            if (file.exists() && file.isFile) {
                                list.add(novel.title to file)
                            }
                        }
                    }
                    for (subDirName in listOf("epubs", "imported_epubs")) {
                        val dir = File(application.getExternalFilesDir(null), subDirName)
                        if (dir.exists() && dir.isDirectory) {
                            dir.walkTopDown().forEach { file ->
                                if (file.isFile && file.name.endsWith(".epub", ignoreCase = true)) {
                                    val title = file.nameWithoutExtension
                                    if (list.none { it.second.absolutePath == file.absolutePath }) {
                                        list.add(title to file)
                                    }
                                }
                            }
                        }
                    }
                    list
                }

                if (epubsToSync.isEmpty()) {
                    _backupStatusMessage.value = "Aucun fichier EPUB local trouvé à synchroniser."
                } else {
                    val result = googleDriveSyncManager.syncAllLocalEpubsToDrive(application, account, epubsToSync)
                    if (result.isSuccess) {
                        val count = result.getOrDefault(0)
                        _backupStatusMessage.value = "✓ $count fichier(s) EPUB synchronisé(s) sur Google Drive !"
                        DrivePreferences.setLastBackupInfo(application, System.currentTimeMillis(), "EPUBs synchronisés ($count)")
                        loadDriveSettings()
                    } else {
                        handleDriveError(result.exceptionOrNull(), "Échec de synchronisation")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleDriveError(e, e.message ?: "Erreur")
            } finally {
                _isProcessingBackup.value = false
            }
        }
    }

    private fun handleDriveError(ex: Throwable?, fallbackMessage: String) {
        if (ex is UserRecoverableAuthIOException) {
            _recoverableAuthIntent.value = ex.intent
            _backupStatusMessage.value = "Autorisation Google Drive requise..."
        } else {
            _backupStatusMessage.value = "✗ Erreur : ${ex?.message ?: fallbackMessage}"
        }
    }

    private fun loadUpdateSettings() {
        _isAutoUpdateEnabled.value = UpdatePreferences.isAutoUpdateEnabled(application)
        _lastCheckTimestamp.value = UpdatePreferences.getLastCheckTimestamp(application)
        _lastNewChaptersCount.value = UpdatePreferences.getLastNewChaptersCount(application)
    }

    fun setAutoUpdateEnabled(enabled: Boolean) {
        _isAutoUpdateEnabled.value = enabled
        UpdatePreferences.setAutoUpdateEnabled(application, enabled)
        if (enabled) {
            ChapterUpdateManager.scheduleDailyUpdate(application)
        } else {
            ChapterUpdateManager.cancelDailyUpdate(application)
        }
    }

    fun checkForUpdatesNow() {
        if (_isCheckingUpdates.value) return
        _isCheckingUpdates.value = true
        _updateCheckResult.value = "Vérification en cours..."

        val workId = ChapterUpdateManager.checkNow(application)
        val workManager = WorkManager.getInstance(application)

        updateCheckJob?.cancel()
        updateCheckJob = viewModelScope.launch {
            workManager.getWorkInfoByIdFlow(workId).collect { workInfo ->
                if (workInfo != null && workInfo.state.isFinished) {
                    _isCheckingUpdates.value = false
                    when (workInfo.state) {
                        WorkInfo.State.SUCCEEDED -> {
                            val newCount = workInfo.outputData.getInt(ChapterUpdateWorker.KEY_NEW_CHAPTERS_COUNT, 0)
                            loadUpdateSettings()
                            _updateCheckResult.value = if (newCount > 0) {
                                "✓ $newCount nouveau(x) chapitre(s) détecté(s) !"
                            } else {
                                "✓ Tous vos romans sont à jour."
                            }
                        }
                        WorkInfo.State.FAILED -> {
                            _updateCheckResult.value = "Erreur lors de la vérification (connexion internet requise)."
                        }
                        WorkInfo.State.CANCELLED -> {
                            _updateCheckResult.value = "Vérification annulée."
                        }
                        else -> Unit
                    }
                    updateCheckJob?.cancel()
                }
            }
        }
    }

    fun refreshStorageSummary() {
        viewModelScope.launch {
            val allNovels = repository.getAllSavedNovels().first()
            val originalsCount = allNovels.count { !it.isAiDerived }
            val aiTranslatedCount = allNovels.count { it.isAiTranslated }
            val aiPolishedCount = allNovels.count { it.isAiPolished }
            _storageSummary.value = StorageCacheManager.getStorageSummary(
                context = application,
                novelsCount = originalsCount,
                aiTranslatedNovelsCount = aiTranslatedCount,
                aiPolishedNovelsCount = aiPolishedCount
            )
        }
    }

    fun clearCache() {
        viewModelScope.launch {
            StorageCacheManager.clearCache(application)
            refreshStorageSummary()
        }
    }

    fun importParserJson(jsonStr: String): Pair<Boolean, String> {
        val result = DynamicParserManager.importParser(application, jsonStr)
        return if (result.isSuccess) {
            val cfg = result.getOrNull()
            true to "Parseur '${cfg?.name}' importé avec succès !"
        } else {
            false to (result.exceptionOrNull()?.localizedMessage ?: "Erreur lors de l'import du JSON.")
        }
    }

    fun deleteParser(id: String) {
        DynamicParserManager.deleteCustomParser(application, id)
    }

    fun resetParsersToDefault() {
        DynamicParserManager.resetToDefaults(application)
    }

    fun startDriveBackup(account: GoogleSignInAccount) {
        lastAccount = account
        lastAction = "backup"
        viewModelScope.launch {
            _isProcessingBackup.value = true
            _backupStatusMessage.value = "Sauvegarde sur Google Drive en cours..."
            var tempBackupFile: File? = null
            try {
                val file = backupManager.exportBackupToCacheFile(application)
                tempBackupFile = file
                val result = googleDriveSyncManager.uploadBackupToDrive(application, account, file)
                if (result.isSuccess && result.getOrDefault(false)) {
                    _backupStatusMessage.value = "✓ Sauvegarde Google Drive réussie"
                    DrivePreferences.setLastBackupInfo(application, System.currentTimeMillis(), "Réussie")
                    DrivePreferences.setConnectedAccountEmail(application, account.email)
                    loadDriveSettings()
                } else {
                    handleDriveError(result.exceptionOrNull(), "Échec de sauvegarde")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleDriveError(e, e.message ?: "Échec de sauvegarde")
            } finally {
                withContext(Dispatchers.IO) { tempBackupFile?.delete() }
                _isProcessingBackup.value = false
            }
        }
    }

    fun startDriveRestore(account: GoogleSignInAccount) {
        lastAccount = account
        lastAction = "restore"
        viewModelScope.launch {
            _isProcessingBackup.value = true
            _backupStatusMessage.value = "Téléchargement depuis Google Drive..."
            val cacheFile = File(application.cacheDir, "drive_restore.json")
            try {
                val result = googleDriveSyncManager.downloadBackupFromDrive(application, account, cacheFile)
                val downloadedFile = result.getOrNull()
                if (result.isSuccess && downloadedFile != null) {
                    _backupStatusMessage.value = "Restauration en cours..."
                    val validation = withContext(Dispatchers.IO) {
                        downloadedFile.inputStream().use { inputStream ->
                            backupManager.validateBackupStream(
                                BoundedInputStream(inputStream.buffered(), MAX_BACKUP_FILE_BYTES)
                            )
                        }
                    }
                    if (!validation.isValid || validation.backup == null) {
                        _backupStatusMessage.value = "✗ Fichier de sauvegarde invalide : ${validation.errorMessage}"
                    } else {
                        val restoreResult = backupManager.restoreLibrary(application, validation.backup)
                        if (restoreResult.success) {
                            if (restoreResult.restoredNovelUrls.isNotEmpty()) {
                                autoRedownloadRestoredNovels(restoreResult.restoredNovelUrls)
                            }
                            _backupStatusMessage.value =
                                "✓ Restauration réussie (${restoreResult.restoredNovelsCount} roman(s), ${restoreResult.restoredStatsCount} stat(s))"
                            refreshStorageSummary()
                        } else {
                            _backupStatusMessage.value = "✗ Erreur restauration : ${restoreResult.message}"
                        }
                    }
                } else {
                    handleDriveError(result.exceptionOrNull(), "Aucune sauvegarde trouvée sur Drive")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleDriveError(e, e.message ?: "Échec de restauration")
            } finally {
                withContext(Dispatchers.IO) { cacheFile.delete() }
                _isProcessingBackup.value = false
            }
        }
    }

    private fun autoRedownloadRestoredNovels(urls: List<String>) {
        if (!_autoDownloadOnRestore.value) {
            Toast.makeText(
                application,
                "✓ Restauration terminée (${urls.size} roman(s)). Téléchargement auto désactivé.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        Toast.makeText(
            application,
            "Téléchargement automatique des chapitres manquants...",
            Toast.LENGTH_LONG
        ).show()
        viewModelScope.launch {
            for (url in urls) {
                val novel = repository.getSavedNovelByUrl(url) ?: continue
                if (novel.isAiDerived) continue
                var chapters = repository.getChaptersForNovel(novel.originalUrl)
                if (chapters.isEmpty()) {
                    try {
                        val extracted = ParserManager.extractNovel(novel.originalUrl)
                        if (extracted != null && extracted.chapters.isNotEmpty()) {
                            repository.addNovelToLibraryWithoutDownload(extracted)
                            chapters = repository.getChaptersForNovel(novel.originalUrl)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
                val isMissingFiles = chapters.any { !it.isDownloaded } || chapters.isEmpty()
                if (isMissingFiles) {
                    val novelInfo = NovelInfo(
                        title = novel.title,
                        author = novel.author,
                        coverUrl = novel.coverUrl,
                        synopsis = novel.synopsis,
                        genres = novel.genres.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                        chapters = chapters.map { ch ->
                            Chapter(index = ch.chapterIndex, title = ch.title, url = ch.url, content = ch.content)
                        },
                        originalUrl = novel.originalUrl
                    )
                    DownloadQueueManager.enqueueDownload(
                        context = application,
                        novel = novelInfo,
                        format = "EPUB",
                        exportMode = if (novel.exportMode.isNotBlank()) novel.exportMode else "SINGLE_EPUB",
                        startChap = 1,
                        endChap = novelInfo.chapters.size
                    )
                }
            }
        }
    }

    fun generateDefaultBackupFileName(): String {
        val sdf = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault())
        return "ln_lecteurfr_backup_${sdf.format(Date())}.json"
    }

    fun saveBackupToUri(uri: Uri, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            _isProcessingBackup.value = true
            _backupStatusMessage.value = "Exportation en cours..."
            try {
                withContext(Dispatchers.IO) {
                    application.contentResolver.openOutputStream(uri)?.buffered()?.use { outputStream ->
                        backupManager.exportBackupToStream(application, outputStream)
                    } ?: throw IllegalStateException("Impossible d'ouvrir le fichier de destination.")
                }
                _backupStatusMessage.value = "✓ Sauvegarde exportée avec succès !"
                onResult(true, "Sauvegarde enregistrée avec succès !")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = "Erreur lors de l'enregistrement : ${e.localizedMessage ?: e.message}"
                _backupStatusMessage.value = err
                onResult(false, err)
            } finally {
                _isProcessingBackup.value = false
            }
        }
    }

    fun createBackupShareIntent(onReady: (Intent) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            _isProcessingBackup.value = true
            _backupStatusMessage.value = "Préparation du fichier de sauvegarde..."
            try {
                val file = backupManager.exportBackupToCacheFile(application)
                val uri = FileProvider.getUriForFile(application, "${application.packageName}.fileprovider", file)
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "Sauvegarde LN lecteurFR")
                    putExtra(Intent.EXTRA_TEXT, "Fichier de sauvegarde de bibliothèque et lectures LN lecteurFR.")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(sendIntent, "Partager la sauvegarde JSON").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                _backupStatusMessage.value = null
                onReady(chooser)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = "Erreur de partage : ${e.localizedMessage ?: e.message}"
                _backupStatusMessage.value = err
                onError(err)
            } finally {
                _isProcessingBackup.value = false
            }
        }
    }

    fun getBackupJsonForClipboard(onReady: (String) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            _isProcessingBackup.value = true
            try {
                val jsonString = backupManager.exportBackupToJsonString(application)
                val sizeBytes = jsonString.toByteArray(Charsets.UTF_8).size
                if (sizeBytes > MAX_CLIPBOARD_BACKUP_BYTES) {
                    onError("Sauvegarde trop volumineuse pour le presse-papier (${sizeBytes / 1024} Ko). Utilisez « Exporter en fichier » ou « Partager ».")
                } else {
                    onReady(jsonString)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError("Erreur : ${e.localizedMessage ?: e.message}")
            } finally {
                _isProcessingBackup.value = false
            }
        }
    }

    fun validateBackupJson(jsonString: String): BackupValidationResult {
        return backupManager.validateBackupJson(jsonString)
    }

    fun restoreFromUri(uri: Uri, onResult: (RestoreResult) -> Unit) {
        viewModelScope.launch {
            _isProcessingBackup.value = true
            _backupStatusMessage.value = "Lecture et vérification du fichier..."
            try {
                val validation = withContext(Dispatchers.IO) {
                    application.contentResolver.openInputStream(uri)?.use { inputStream ->
                        backupManager.validateBackupStream(
                            BoundedInputStream(inputStream.buffered(), MAX_BACKUP_FILE_BYTES)
                        )
                    } ?: throw IllegalArgumentException("Impossible de lire le fichier sélectionné.")
                }
                performValidatedRestore(validation, onResult)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val res = RestoreResult(false, 0, 0, 0, emptyList(), "Erreur lors de la lecture : ${e.localizedMessage ?: e.message}")
                _backupStatusMessage.value = res.message
                onResult(res)
            } finally {
                _isProcessingBackup.value = false
            }
        }
    }

    fun restoreFromJsonText(jsonString: String, onResult: (RestoreResult) -> Unit) {
        viewModelScope.launch {
            _isProcessingBackup.value = true
            _backupStatusMessage.value = "Vérification du JSON..."
            try {
                performRestore(jsonString, onResult)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val res = RestoreResult(false, 0, 0, 0, emptyList(), "Erreur : ${e.localizedMessage ?: e.message}")
                _backupStatusMessage.value = res.message
                onResult(res)
            } finally {
                _isProcessingBackup.value = false
            }
        }
    }

    private suspend fun performRestore(jsonString: String, onResult: (RestoreResult) -> Unit) {
        val validation = backupManager.validateBackupJson(jsonString)
        performValidatedRestore(validation, onResult)
    }

    private suspend fun performValidatedRestore(
        validation: BackupValidationResult,
        onResult: (RestoreResult) -> Unit
    ) {
        if (!validation.isValid || validation.backup == null) {
            val res = RestoreResult(false, 0, 0, 0, emptyList(), validation.errorMessage ?: "JSON invalide.")
            _backupStatusMessage.value = res.message
            onResult(res)
            return
        }
        _backupStatusMessage.value = "Restauration des données..."
        val result = backupManager.restoreLibrary(application, validation.backup)
        if (result.success && result.restoredNovelUrls.isNotEmpty()) {
            autoRedownloadRestoredNovels(result.restoredNovelUrls)
        }
        refreshStorageSummary()
        loadUpdateSettings()
        _backupStatusMessage.value = if (result.success) {
            "✓ ${result.restoredNovelsCount} roman(s), ${result.restoredStatsCount} stat(s) restauré(s) !"
        } else {
            result.message
        }
        onResult(result)
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private val maxBytes: Long
    ) : InputStream() {
        private var bytesRead = 0L

        private fun checkLimit(added: Int) {
            if (added <= 0) return
            bytesRead += added
            if (bytesRead > maxBytes) {
                throw IllegalArgumentException(
                    "Fichier de sauvegarde trop volumineux (limite de ${maxBytes / (1024 * 1024)} Mo dépassée)."
                )
            }
        }

        override fun read(): Int {
            val b = delegate.read()
            if (b != -1) checkLimit(1)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) checkLimit(n)
            return n
        }

        override fun close() = delegate.close()
    }

    override fun onCleared() {
        super.onCleared()
        updateCheckJob?.cancel()
    }

    companion object {
        private const val MAX_CLIPBOARD_BACKUP_BYTES = 512 * 1024 // 512 Ko (sécurité Binder Android)
        private const val MAX_BACKUP_FILE_BYTES = 128L * 1024L * 1024L // 128 Mo max en streaming
    }
}
