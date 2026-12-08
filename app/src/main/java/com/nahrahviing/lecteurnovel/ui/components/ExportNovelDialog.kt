package com.nahrahviing.lecteurnovel.ui.components

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.data.epub.EpubGenerator
import com.nahrahviing.lecteurnovel.data.epub.ExportFormat
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private class CreateDocumentWithMimeTypeContract : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>): Intent {
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = input.second
            putExtra(Intent.EXTRA_TITLE, input.first)
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
        return if (resultCode == Activity.RESULT_OK) intent?.data else null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportNovelDialog(
    novel: SavedNovelEntity,
    repository: NovelRepository,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var selectedFormat by remember { mutableStateOf(ExportFormat.EPUB) }
    var isExporting by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var tempExportedFile by remember { mutableStateOf<File?>(null) }

    val saveDocumentLauncher = rememberLauncherForActivityResult(
        contract = CreateDocumentWithMimeTypeContract()
    ) { uri: Uri? ->
        val fileToSave = tempExportedFile
        if (uri != null && fileToSave != null) {
            coroutineScope.launch {
                try {
                    isExporting = true
                    statusText = "Enregistrement du fichier..."
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            fileToSave.inputStream().use { input ->
                                input.copyTo(out)
                            }
                        }
                    }
                    onMessage("✓ Fichier ${selectedFormat.label} enregistré avec succès !")
                    onDismiss()
                } catch (e: Exception) {
                    onMessage("Erreur d'enregistrement : ${e.localizedMessage}")
                } finally {
                    isExporting = false
                }
            }
        } else {
            isExporting = false
        }
    }

    fun shareFile(file: File, format: ExportFormat) {
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = format.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, novel.title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Partager ${novel.title} (${format.label})"))
            onDismiss()
        } catch (e: Exception) {
            onMessage("Erreur de partage : ${e.localizedMessage}")
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isExporting) onDismiss() },
        icon = {
            Icon(
                Icons.Default.FileDownload,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
        },
        title = {
            Text(
                "Exporter le roman",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = novel.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${novel.totalChapters} chapitres disponibles • ${novel.author}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    "Choisissez le format de sortie :",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExportFormat.entries.forEach { fmt ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .testTag("export_format_${fmt.extension}"),
                            color = if (selectedFormat == fmt) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                            },
                            onClick = { selectedFormat = fmt }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = selectedFormat == fmt,
                                    onClick = { selectedFormat = fmt }
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "${fmt.label} (.${fmt.extension})",
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = fmt.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                if (isExporting) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = statusText.ifBlank { "Génération du fichier ${selectedFormat.label}..." },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    modifier = Modifier.testTag("export_share_button"),
                    onClick = {
                        coroutineScope.launch {
                            try {
                                isExporting = true
                                statusText = "Génération de ${selectedFormat.label}..."
                                val file = withContext(Dispatchers.IO) {
                                    repository.exportSavedNovel(novel, selectedFormat)
                                }
                                shareFile(file, selectedFormat)
                            } catch (e: Exception) {
                                onMessage("Erreur d'exportation : ${e.localizedMessage}")
                            } finally {
                                isExporting = false
                            }
                        }
                    },
                    enabled = !isExporting
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Partager")
                }

                Button(
                    modifier = Modifier.testTag("export_save_button"),
                    onClick = {
                        coroutineScope.launch {
                            try {
                                isExporting = true
                                statusText = "Génération de ${selectedFormat.label}..."
                                val file = withContext(Dispatchers.IO) {
                                    repository.exportSavedNovel(novel, selectedFormat)
                                }
                                tempExportedFile = file
                                val safeTitle = EpubGenerator.getSafeTitle(novel.title)
                                saveDocumentLauncher.launch("${safeTitle}.${selectedFormat.extension}" to selectedFormat.mimeType)
                            } catch (e: Exception) {
                                onMessage("Erreur d'exportation : ${e.localizedMessage}")
                                isExporting = false
                            }
                        }
                    },
                    enabled = !isExporting
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Enregistrer...")
                }
            }
        },
        dismissButton = {
            TextButton(
                modifier = Modifier.testTag("export_cancel_button"),
                onClick = onDismiss,
                enabled = !isExporting
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
