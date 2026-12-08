package com.nahrahviing.lecteurnovel.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nahrahviing.lecteurnovel.BuildConfig
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.data.backup.BackupValidationResult
import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicParserConfig

@Composable
internal fun ParserViewDialog(
    parser: DynamicParserConfig,
    onCopySuccess: () -> Unit,
    onDismiss: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(parser.flag)
                Spacer(modifier = Modifier.width(8.dp))
                Text("${parser.name} (${parser.id}.json)")
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    parser.description.ifEmpty { parser.baseUrl },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(10.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = parser.toJson(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                clipboardManager.setText(AnnotatedString(parser.toJson()))
                onCopySuccess()
                onDismiss()
            }) { Text("Copier JSON") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        }
    )
}

@Composable
internal fun ImportParserDialog(
    onImport: (String) -> Pair<Boolean, String>,
    onSuccess: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var importJsonText by remember { mutableStateOf("") }
    var importErrorMessage by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Importer un parseur JSON") },
        text = {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(
                    "Collez la définition JSON du parseur ci-dessous avec les sélecteurs CSS :",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = importJsonText,
                    onValueChange = { importJsonText = it; importErrorMessage = null },
                    label = { Text("Configuration JSON") },
                    placeholder = {
                        Text(
                            "{\n  \"id\": \"monsite\",\n  \"name\": \"Mon Site\",\n  \"baseUrl\": \"https://monsite.com\",\n  \"urlPatterns\": [\"monsite.com\"],\n  \"selectors\": {\n    \"title\": \"h1\",\n    \"chapters\": {\"list\": \"a.chapitre\"},\n    \"content\": {\"body\": \"div.text p\"}\n  }\n}",
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    },
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                )
                importErrorMessage?.let { err ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                if (importJsonText.isBlank()) {
                    importErrorMessage = "Veuillez coller un JSON valide."
                    return@Button
                }
                val (success, message) = onImport(importJsonText)
                if (success) {
                    onSuccess(message)
                    onDismiss()
                } else {
                    importErrorMessage = message
                }
            }) { Text("Valider l'import") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@Composable
internal fun PasteBackupDialog(
    onValidate: (String) -> BackupValidationResult,
    onRestore: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    var pasteBackupJsonText by remember { mutableStateOf("") }
    var pasteBackupValidation by remember { mutableStateOf<BackupValidationResult?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Backup, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Restaurer depuis un texte JSON")
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Collez le contenu JSON de votre sauvegarde :", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = pasteBackupJsonText,
                    onValueChange = { pasteBackupJsonText = it; pasteBackupValidation = null },
                    label = { Text("Données JSON") },
                    placeholder = { Text("{\n  \"version\": 2,\n  \"novels\": [...]\n}") },
                    modifier = Modifier.fillMaxWidth().height(180.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = {
                        val clipboardText = clipboardManager.getText()?.text
                        if (!clipboardText.isNullOrBlank()) {
                            pasteBackupJsonText = clipboardText
                            pasteBackupValidation = onValidate(clipboardText)
                        }
                    }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Coller presse-papier", fontSize = 12.sp)
                    }
                    TextButton(onClick = {
                        if (pasteBackupJsonText.isNotBlank()) {
                            pasteBackupValidation = onValidate(pasteBackupJsonText)
                        }
                    }) { Text("Analyser", fontSize = 12.sp) }
                }

                pasteBackupValidation?.let { valResult ->
                    if (valResult.isValid && valResult.backup != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text("✓ Fichier de sauvegarde valide !", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    "• Romans : ${valResult.novelsCount}\n• Signets : ${valResult.bookmarksCount}\n• Stats : ${valResult.readingStatsCount}\n• Exporté le : ${valResult.exportedDateFormatted}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = valResult.errorMessage ?: "JSON invalide.",
                                modifier = Modifier.padding(10.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val validation = pasteBackupValidation ?: onValidate(pasteBackupJsonText)
                    if (validation.isValid && validation.backup != null) {
                        onRestore(pasteBackupJsonText)
                        onDismiss()
                    } else {
                        pasteBackupValidation = validation
                    }
                },
                enabled = pasteBackupJsonText.isNotBlank()
            ) { Text("Restaurer les lectures") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@Composable
internal fun DriveConfigGuideDialog(
    onCopyMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    val rawClientId = BuildConfig.GOOGLE_DRIVE_CLIENT_ID
    val clientId = if (rawClientId == "GOOGLE_DRIVE_CLIENT_ID_NOT_SET") "" else rawClientId

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CloudUpload, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Configuration Google Cloud", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Vérifiez ces 4 points dans Google Cloud Console :", style = MaterialTheme.typography.bodySmall)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("1. API Google Drive", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        Text("Activez 'Google Drive API' dans la bibliothèque d'API.", style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text("2. Utilisateurs test", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        Text("Ajoutez votre adresse Gmail dans l'écran de consentement OAuth.", style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text("3. Champ d'application (Scope)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        Text("https://www.googleapis.com/auth/drive.appdata", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text("4. Identifiant Client OAuth", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = clientId.ifBlank { "Non configuré (définir GOOGLE_DRIVE_CLIENT_ID)" },
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (clientId.isNotBlank()) {
                                TextButton(onClick = {
                                    clipboardManager.setText(AnnotatedString(clientId))
                                    onCopyMessage("Client ID copié !")
                                }) { Text("Copier", fontSize = 11.sp) }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(BuildConfig.APPLICATION_ID, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                            TextButton(onClick = {
                                clipboardManager.setText(AnnotatedString(BuildConfig.APPLICATION_ID))
                                onCopyMessage("Nom de package copié !")
                            }) { Text("Copier", fontSize = 11.sp) }
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onDismiss) { Text("Compris") } }
    )
}
