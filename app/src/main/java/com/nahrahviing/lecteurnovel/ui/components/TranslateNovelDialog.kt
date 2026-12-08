package com.nahrahviing.lecteurnovel.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.data.translation.LocalModelUiState
import com.nahrahviing.lecteurnovel.data.translation.ModelInstallStatus
import com.nahrahviing.lecteurnovel.data.translation.SourceLanguage

enum class TranslationScopeMode(val label: String) {
    SINGLE_CHAPTER("1 chapitre"),
    RANGE("Plage"),
    FULL_NOVEL("Tout le roman")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslateNovelDialog(
    novel: SavedNovelEntity,
    totalChapters: Int,
    downloadedOriginalsCount: Int,
    initialLanguage: SourceLanguage,
    initialChapterIndex: Int? = null,
    modelsState: List<LocalModelUiState>,
    onGoToModelSettings: () -> Unit,
    onStartTranslation: (
        startIndex: Int,
        endIndex: Int,
        language: SourceLanguage,
        skipAlreadyTranslated: Boolean
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val safeTotal = maxOf(1, totalChapters)
    val requiredModels = remember(modelsState) {
        modelsState.filter { it.spec.isRequiredForTranslation }
    }
    val allModelsInstalled = remember(requiredModels) {
        requiredModels.isNotEmpty() && requiredModels.all { it.status == ModelInstallStatus.INSTALLED }
    }
    val missingModels = remember(requiredModels) {
        requiredModels.filter { it.status != ModelInstallStatus.INSTALLED }
    }

    var scopeMode by remember {
        mutableStateOf(
            if (initialChapterIndex != null) TranslationScopeMode.SINGLE_CHAPTER
            else TranslationScopeMode.RANGE
        )
    }
    var singleChapterInput by remember {
        mutableStateOf(((initialChapterIndex ?: 0) + 1).coerceIn(1, safeTotal).toString())
    }
    var startChapterInput by remember { mutableStateOf("1") }
    var endChapterInput by remember { mutableStateOf(minOf(10, safeTotal).toString()) }
    var selectedLanguage by remember { mutableStateOf(initialLanguage) }
    var skipAlreadyTranslated by remember {
        mutableStateOf(initialChapterIndex == null)
    }

    val resolvedRange: Pair<Int, Int>? = remember(scopeMode, singleChapterInput, startChapterInput, endChapterInput, safeTotal) {
        when (scopeMode) {
            TranslationScopeMode.SINGLE_CHAPTER -> {
                val n = singleChapterInput.toIntOrNull()
                if (n != null && n in 1..safeTotal) (n - 1) to (n - 1) else null
            }
            TranslationScopeMode.RANGE -> {
                val s = startChapterInput.toIntOrNull()
                val e = endChapterInput.toIntOrNull()
                if (s != null && e != null && s in 1..safeTotal && e in s..safeTotal) (s - 1) to (e - 1) else null
            }
            TranslationScopeMode.FULL_NOVEL -> 0 to (safeTotal - 1)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Translate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Text(
                text = if (novel.isAiTranslated) "Traduire la suite (IA locale)" else "Traduire par IA locale",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = novel.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )

                if (!allModelsInstalled) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Modèles Hugging Face requis",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "Pour traduire hors-ligne, téléchargez d'abord les deux modèles officiels dans les Paramètres :",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            missingModels.forEach { m ->
                                Text(
                                    text = "• ${m.spec.displayName} (${m.spec.huggingFaceRepoId})",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                } else {
                    // Info pipeline & section dédiée
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                Icons.Default.OfflinePin,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Chaque chapitre traduit (LFM2.5 → HY-MT1.5 → LFM2.5) est automatiquement sauvegardé hors-ligne dans l'onglet « Traduits par IA » sans modifier l'original.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }

                    // Avertissement si tous les originaux ne sont pas encore téléchargés
                    if (downloadedOriginalsCount < safeTotal) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Icon(
                                    Icons.Default.CloudDownload,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "$downloadedOriginalsCount/$safeTotal chapitres originaux en local : les chapitres manquants de votre sélection seront téléchargés automatiquement avant la traduction.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }

                    // Choix de portée
                    Text(
                        text = "Portée de la traduction",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        TranslationScopeMode.entries.forEachIndexed { idx, mode ->
                            SegmentedButton(
                                selected = scopeMode == mode,
                                onClick = {
                                    scopeMode = mode
                                    if (mode == TranslationScopeMode.SINGLE_CHAPTER) {
                                        skipAlreadyTranslated = false
                                    } else {
                                        skipAlreadyTranslated = true
                                    }
                                },
                                shape = SegmentedButtonDefaults.itemShape(idx, TranslationScopeMode.entries.size),
                                modifier = Modifier.testTag("translate_scope_${mode.name}")
                            ) {
                                Text(mode.label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }

                    when (scopeMode) {
                        TranslationScopeMode.SINGLE_CHAPTER -> {
                            OutlinedTextField(
                                value = singleChapterInput,
                                onValueChange = { singleChapterInput = it.filter { ch -> ch.isDigit() } },
                                label = { Text("Numéro du chapitre (1 à $safeTotal)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("translate_single_chapter_input")
                            )
                        }
                        TranslationScopeMode.RANGE -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = startChapterInput,
                                    onValueChange = { startChapterInput = it.filter { ch -> ch.isDigit() } },
                                    label = { Text("De") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("translate_range_start_input")
                                )
                                OutlinedTextField(
                                    value = endChapterInput,
                                    onValueChange = { endChapterInput = it.filter { ch -> ch.isDigit() } },
                                    label = { Text("À (max $safeTotal)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("translate_range_end_input")
                                )
                            }
                        }
                        TranslationScopeMode.FULL_NOVEL -> {
                            Text(
                                text = "Les $safeTotal chapitres du roman seront traduits par lots de 5 chapitres pour optimiser la mémoire.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Langue source (ZH / JA / KO / EN)
                    Text(
                        text = "Langue source → Français",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SourceLanguage.entries.forEach { lang ->
                            FilterChip(
                                selected = selectedLanguage == lang,
                                onClick = { selectedLanguage = lang },
                                label = { Text(lang.code, style = MaterialTheme.typography.labelMedium) },
                                modifier = Modifier.testTag("translate_lang_${lang.code}")
                            )
                        }
                    }

                    // Option ignorer chapitres déjà traduits
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Ignorer les chapitres déjà traduits",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = skipAlreadyTranslated,
                            onCheckedChange = { skipAlreadyTranslated = it },
                            modifier = Modifier.testTag("translate_skip_existing_switch")
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (!allModelsInstalled) {
                Button(
                    onClick = {
                        onDismiss()
                        onGoToModelSettings()
                    },
                    modifier = Modifier.testTag("translate_go_settings_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Télécharger les modèles")
                }
            } else {
                Button(
                    enabled = resolvedRange != null,
                    onClick = {
                        val (s, e) = resolvedRange ?: return@Button
                        onStartTranslation(s, e, selectedLanguage, skipAlreadyTranslated)
                        onDismiss()
                    },
                    modifier = Modifier.testTag("translate_confirm_button")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Lancer la traduction")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
