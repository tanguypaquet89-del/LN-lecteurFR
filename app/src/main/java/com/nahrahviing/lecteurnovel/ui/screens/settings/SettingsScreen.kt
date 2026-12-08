package com.nahrahviing.lecteurnovel.ui.screens.settings

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicParserConfig
import com.nahrahviing.lecteurnovel.ui.screens.settings.components.*
import com.nahrahviing.lecteurnovel.ui.viewmodel.SettingsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel) {
    val context = LocalContext.current

    val storageSummary by viewModel.storageSummary.collectAsStateWithLifecycle()
    val isAutoUpdateEnabled by viewModel.isAutoUpdateEnabled.collectAsStateWithLifecycle()
    val lastCheckTimestamp by viewModel.lastCheckTimestamp.collectAsStateWithLifecycle()
    val isCheckingUpdates by viewModel.isCheckingUpdates.collectAsStateWithLifecycle()
    val updateCheckResult by viewModel.updateCheckResult.collectAsStateWithLifecycle()
    val dynamicParsers by viewModel.dynamicParsers.collectAsStateWithLifecycle()
    val isProcessingBackup by viewModel.isProcessingBackup.collectAsStateWithLifecycle()
    val backupStatusMessage by viewModel.backupStatusMessage.collectAsStateWithLifecycle()
    val recoverableAuthIntent by viewModel.recoverableAuthIntent.collectAsStateWithLifecycle()
    val isAutoDriveBackupEnabled by viewModel.isAutoDriveBackupEnabled.collectAsStateWithLifecycle()
    val isAutoEpubSyncEnabled by viewModel.isAutoEpubSyncEnabled.collectAsStateWithLifecycle()
    val lastDriveBackupTimestamp by viewModel.lastDriveBackupTimestamp.collectAsStateWithLifecycle()
    val lastDriveBackupStatus by viewModel.lastDriveBackupStatus.collectAsStateWithLifecycle()
    val driveConnectedEmail by viewModel.driveConnectedEmail.collectAsStateWithLifecycle()
    val downloadChapterDelayMs by viewModel.downloadChapterDelayMs.collectAsStateWithLifecycle()
    val autoDownloadOnRestore by viewModel.autoDownloadOnRestore.collectAsStateWithLifecycle()

    val readerThemeMode by viewModel.readerThemeMode.collectAsStateWithLifecycle()
    val isPagedReadingMode by viewModel.isPagedReadingMode.collectAsStateWithLifecycle()
    val readerFontMode by viewModel.readerFontMode.collectAsStateWithLifecycle()
    val readerFontSize by viewModel.readerFontSize.collectAsStateWithLifecycle()
    val readerLineHeight by viewModel.readerLineHeight.collectAsStateWithLifecycle()
    val keepScreenOn by viewModel.keepScreenOn.collectAsStateWithLifecycle()
    val autoScrollSpeed by viewModel.autoScrollSpeed.collectAsStateWithLifecycle()

    val localModelsState by viewModel.localModelsState.collectAsStateWithLifecycle()
    val deviceAiCapabilities by viewModel.deviceAiCapabilities.collectAsStateWithLifecycle()
    val wifiOnlyModelDownload by viewModel.wifiOnlyModelDownload.collectAsStateWithLifecycle()
    val aiMemoryPolicy by viewModel.aiMemoryPolicy.collectAsStateWithLifecycle()
    val aiQualityProfile by viewModel.aiQualityProfile.collectAsStateWithLifecycle()

    var showImportDialog by remember { mutableStateOf(false) }
    var showDriveConfigDialog by remember { mutableStateOf(false) }
    var showPasteBackupDialog by remember { mutableStateOf(false) }
    var selectedParserForView by remember { mutableStateOf<DynamicParserConfig?>(null) }
    var snackbarMessage by remember { mutableStateOf<String?>(null) }
    var pendingDriveAction by remember { mutableStateOf<String?>(null) }

    val recoverableAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.retryPendingDriveAction()
        } else {
            snackbarMessage = "Autorisation Google Drive refusée ou annulée."
        }
        viewModel.clearRecoverableAuthIntent()
    }

    LaunchedEffect(recoverableAuthIntent) {
        recoverableAuthIntent?.let { recoverableAuthLauncher.launch(it) }
    }

    val googleSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (data == null && result.resultCode != Activity.RESULT_OK) {
            snackbarMessage = "Connexion Google annulée."
            pendingDriveAction = null
            return@rememberLauncherForActivityResult
        }
        val task = GoogleSignIn.getSignedInAccountFromIntent(data)
        try {
            val account = task.getResult(ApiException::class.java)
            if (account != null) {
                when (pendingDriveAction) {
                    "backup" -> viewModel.startDriveBackup(account)
                    "restore" -> viewModel.startDriveRestore(account)
                    "sync_epubs" -> viewModel.syncAllEpubs(account)
                    "enable_auto_backup" -> viewModel.setAutoDriveBackupEnabled(true, account)
                }
            } else {
                snackbarMessage = "Aucun compte sélectionné."
            }
        } catch (e: ApiException) {
            snackbarMessage = when (e.statusCode) {
                10 -> "Erreur 10 : vérifiez l'API Google Drive et l'empreinte SHA-1 dans Google Cloud Console."
                12500 -> "Erreur 12500 : vérifiez que votre compte figure dans les utilisateurs test OAuth."
                12501 -> "Sélection de compte annulée."
                12502 -> "Connexion déjà en cours."
                else -> "Erreur Google (${e.statusCode}) : ${e.message ?: "Échec de connexion"}"
            }
        } catch (e: Exception) {
            snackbarMessage = "Erreur de connexion Google : ${e.message}"
        }
        pendingDriveAction = null
    }

    LaunchedEffect(backupStatusMessage) {
        backupStatusMessage?.let { msg -> if (msg.isNotBlank()) snackbarMessage = msg }
    }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.saveBackupToUri(uri) { _, msg -> snackbarMessage = msg }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.settings_title), fontWeight = FontWeight.Bold) })
        },
        snackbarHost = {
            snackbarMessage?.let { msg ->
                Snackbar(
                    modifier = Modifier.padding(16.dp),
                    action = {
                        TextButton(onClick = { snackbarMessage = null }) {
                            Text("OK", color = MaterialTheme.colorScheme.inversePrimary)
                        }
                    }
                ) { Text(msg) }
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier.fillMaxSize().padding(paddingValues),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 860.dp)
                    .fillMaxWidth()
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                LocalModelsSettingsCard(
                    models = localModelsState,
                    capabilities = deviceAiCapabilities,
                    wifiOnlyDownload = wifiOnlyModelDownload,
                    memoryPolicy = aiMemoryPolicy,
                    qualityProfile = aiQualityProfile,
                    onToggleWifiOnly = { viewModel.setWifiOnlyModelDownload(it) },
                    onMemoryPolicyChange = { viewModel.setAiMemoryPolicy(it) },
                    onQualityProfileChange = { viewModel.setAiQualityProfile(it) },
                    onDownloadModel = { modelId ->
                        viewModel.downloadLocalModel(modelId)
                        snackbarMessage = "Téléchargement du modèle démarré en arrière-plan…"
                    },
                    onPauseDownload = { modelId ->
                        viewModel.pauseLocalModelDownload(modelId)
                        snackbarMessage = "Téléchargement mis en pause (reprise conservée)."
                    },
                    onDeleteModel = { modelId ->
                        viewModel.deleteLocalModel(modelId) { freed ->
                            val freedMb = freed / (1024.0 * 1024.0)
                            snackbarMessage = String.format(java.util.Locale.FRANCE, "✓ Modèle supprimé (%.0f Mo libérés).", freedMb)
                        }
                    }
                )

                DynamicParsersSection(
                    parsers = dynamicParsers,
                    onViewParser = { selectedParserForView = it },
                    onDeleteParser = { parserId ->
                        val parser = dynamicParsers.find { it.id == parserId }
                        viewModel.deleteParser(parserId)
                        snackbarMessage = "Parseur '${parser?.name ?: parserId}' supprimé."
                    },
                    onImportClick = { showImportDialog = true },
                    onResetToDefault = {
                        viewModel.resetParsersToDefault()
                        snackbarMessage = "Parseurs réinitialisés aux versions par défaut."
                    }
                )

                ReaderPreferencesCard(
                    themeMode = readerThemeMode,
                    onThemeModeChange = { viewModel.setReaderThemeMode(it) },
                    isPagedMode = isPagedReadingMode,
                    onPagedModeChange = { viewModel.setPagedReadingMode(it) },
                    fontMode = readerFontMode,
                    onFontModeChange = { viewModel.setReaderFontMode(it) },
                    fontSize = readerFontSize,
                    onFontSizeChange = { viewModel.setReaderFontSize(it) },
                    lineHeight = readerLineHeight,
                    onLineHeightChange = { viewModel.setReaderLineHeight(it) },
                    keepScreenOn = keepScreenOn,
                    onKeepScreenOnChange = { viewModel.setKeepScreenOn(it) },
                    autoScrollSpeed = autoScrollSpeed,
                    onAutoScrollSpeedChange = { viewModel.setAutoScrollSpeed(it) }
                )

                DownloadPacingCard(
                    delayMs = downloadChapterDelayMs,
                    onDelayChange = { viewModel.setDownloadChapterDelayMs(it) }
                )

                ChapterUpdatesCard(
                    isAutoUpdateEnabled = isAutoUpdateEnabled,
                    onToggleAutoUpdate = { viewModel.setAutoUpdateEnabled(it) },
                    lastCheckTimestamp = lastCheckTimestamp,
                    updateCheckResult = updateCheckResult,
                    isCheckingUpdates = isCheckingUpdates,
                    onCheckForUpdatesNow = { viewModel.checkForUpdatesNow() }
                )

                BackupSection(
                    driveConnectedEmail = driveConnectedEmail,
                    lastDriveBackupTimestamp = lastDriveBackupTimestamp,
                    lastDriveBackupStatus = lastDriveBackupStatus,
                    isAutoDriveBackupEnabled = isAutoDriveBackupEnabled,
                    isAutoEpubSyncEnabled = isAutoEpubSyncEnabled,
                    isAutoDownloadOnRestoreEnabled = autoDownloadOnRestore,
                    isProcessingBackup = isProcessingBackup,
                    backupStatusMessage = backupStatusMessage,
                    onShowDriveConfigDialog = { showDriveConfigDialog = true },
                    onToggleAutoDriveBackup = { isChecked ->
                        if (isChecked) {
                            val currentAcc = GoogleSignIn.getLastSignedInAccount(context)
                            if (currentAcc != null) {
                                viewModel.setAutoDriveBackupEnabled(true, currentAcc)
                            } else {
                                pendingDriveAction = "enable_auto_backup"
                                val client = viewModel.googleDriveSyncManager.getGoogleSignInClient(context)
                                googleSignInLauncher.launch(client.signInIntent)
                            }
                        } else {
                            viewModel.setAutoDriveBackupEnabled(false)
                        }
                    },
                    onToggleAutoEpubSync = { viewModel.setAutoEpubSyncEnabled(it) },
                    onToggleAutoDownloadOnRestore = { viewModel.setAutoDownloadOnRestore(it) },
                    onRestoreDriveClick = {
                        pendingDriveAction = "restore"
                        val client = viewModel.googleDriveSyncManager.getGoogleSignInClient(context)
                        googleSignInLauncher.launch(client.signInIntent)
                    },
                    onBackupDriveClick = {
                        pendingDriveAction = "backup"
                        val client = viewModel.googleDriveSyncManager.getGoogleSignInClient(context)
                        googleSignInLauncher.launch(client.signInIntent)
                    },
                    onSyncAllEpubsClick = {
                        pendingDriveAction = "sync_epubs"
                        val client = viewModel.googleDriveSyncManager.getGoogleSignInClient(context)
                        googleSignInLauncher.launch(client.signInIntent)
                    },
                    onImportJsonClick = { showPasteBackupDialog = true },
                    onShareBackupClick = {
                        viewModel.createBackupShareIntent(
                            onReady = { intent -> context.startActivity(intent) },
                            onError = { err -> snackbarMessage = err }
                        )
                    },
                    onExportBackupClick = {
                        createBackupLauncher.launch(viewModel.generateDefaultBackupFileName())
                    }
                )

                StorageSettingsCard(
                    storageSummary = storageSummary,
                    onClearCache = { viewModel.clearCache() }
                )

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row {
                            Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Plateformes de lecture prises en charge", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        com.nahrahviing.lecteurnovel.data.search.SupportedPlatforms.list.forEach { platform ->
                            Text("• ${platform.name} ${platform.flag} — ${platform.description}")
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "Grâce aux parseurs dynamiques, vous pouvez ajouter d'autres sites de webnovels sans recompiler l'application.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    selectedParserForView?.let { parser ->
        ParserViewDialog(
            parser = parser,
            onCopySuccess = { snackbarMessage = "JSON copié dans le presse-papier !" },
            onDismiss = { selectedParserForView = null }
        )
    }

    if (showImportDialog) {
        ImportParserDialog(
            onImport = { viewModel.importParserJson(it) },
            onSuccess = { snackbarMessage = it },
            onDismiss = { showImportDialog = false }
        )
    }

    if (showPasteBackupDialog) {
        PasteBackupDialog(
            onValidate = { viewModel.validateBackupJson(it) },
            onRestore = { json ->
                viewModel.restoreFromJsonText(json) { res ->
                    snackbarMessage = if (res.success) {
                        "✓ Restauration réussie : ${res.restoredNovelsCount} roman(s) restauré(s) !"
                    } else {
                        res.message
                    }
                }
            },
            onDismiss = { showPasteBackupDialog = false }
        )
    }

    if (showDriveConfigDialog) {
        DriveConfigGuideDialog(
            onCopyMessage = { snackbarMessage = it },
            onDismiss = { showDriveConfigDialog = false }
        )
    }
}
