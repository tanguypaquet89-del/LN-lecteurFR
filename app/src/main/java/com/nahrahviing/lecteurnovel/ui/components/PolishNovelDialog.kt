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
import com.nahrahviing.lecteurnovel.data.translation.LocalModelId
import com.nahrahviing.lecteurnovel.data.translation.LocalModelUiState
import com.nahrahviing.lecteurnovel.data.translation.ModelInstallStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PolishNovelDialog(
    novel: SavedNovelEntity,
    totalChapters: Int,
    downloadedSourceCount: Int,
    initialChapterIndex: Int? = null,
    modelsState: List<LocalModelUiState>,
    onGoToModelSettings: () -> Unit,
    onStartPolish: (
        startIndex: Int,
        endIndex: Int,
        skipAlreadyPolished: Boolean
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val safeTotal = maxOf(1, totalChapters)
    val lfmModel = remember(modelsState) {
        modelsState.firstOrNull { it.spec.id == LocalModelId.LFM_2_5_2_6B }
    }
    val isLfmInstalled = lfmModel?.status == ModelInstallStatus.INSTALLED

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
    var skipAlreadyPolished by remember {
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
                imageVector = Icons.Default.AutoFixHigh,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary
            )
        },
        title = {
            Text(
                text = if (novel.isAiPolished) "Lisser la suite (IA locale)" else "Lisser le texte FR (IA locale)",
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

                if (!isLfmInstalled) {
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
                                text = "Modèle LFM2.5 requis",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "Le lissage d'un roman déjà traduit en français utilise uniquement le modèle LFM2.5-2.6B (pas besoin de HY-MT1.5). Téléchargez-le dans les Paramètres :",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "• ${lfmModel?.spec?.displayName ?: "LFM2.5 2.6B"} (${lfmModel?.spec?.huggingFaceRepoId ?: "LiquidAI/LFM2.5-2.6B-GGUF"})",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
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
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "LFM2.5-2.6B repère les noms propres/termes clés puis fluidifie la syntaxe, la grammaire et les dialogues. Chaque chapitre lissé est sauvegardé hors-ligne dans l'onglet « Lissés » sans toucher à l'original.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }

                    if (!novel.isAiDerived && downloadedSourceCount < safeTotal) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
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
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "$downloadedSourceCount/$safeTotal chapitres source en local : les chapitres manquants de votre sélection seront téléchargés automatiquement avant le lissage.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                        }
                    }

                    Text(
                        text = "Portée du lissage",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        TranslationScopeMode.entries.forEachIndexed { idx, mode ->
                            SegmentedButton(
                                selected = scopeMode == mode,
                                onClick = {
                                    scopeMode = mode
                                    skipAlreadyPolished = mode != TranslationScopeMode.SINGLE_CHAPTER
                                },
                                shape = SegmentedButtonDefaults.itemShape(idx, TranslationScopeMode.entries.size),
                                modifier = Modifier.testTag("polish_scope_${mode.name}")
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
                                    .testTag("polish_single_chapter_input")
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
                                        .testTag("polish_range_start_input")
                                )
                                OutlinedTextField(
                                    value = endChapterInput,
                                    onValueChange = { endChapterInput = it.filter { ch -> ch.isDigit() } },
                                    label = { Text("À (max $safeTotal)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("polish_range_end_input")
                                )
                            }
                        }
                        TranslationScopeMode.FULL_NOVEL -> {
                            Text(
                                text = "Les $safeTotal chapitres seront lissés hors-ligne par lots de 5 chapitres avec un seul chargement de LFM2.5 par lot.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Ignorer les chapitres déjà lissés",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = skipAlreadyPolished,
                            onCheckedChange = { skipAlreadyPolished = it },
                            modifier = Modifier.testTag("polish_skip_existing_switch")
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (!isLfmInstalled) {
                Button(
                    onClick = {
                        onDismiss()
                        onGoToModelSettings()
                    },
                    modifier = Modifier.testTag("polish_go_settings_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Télécharger LFM2.5")
                }
            } else {
                Button(
                    enabled = resolvedRange != null,
                    onClick = {
                        val (s, e) = resolvedRange ?: return@Button
                        onStartPolish(s, e, skipAlreadyPolished)
                        onDismiss()
                    },
                    modifier = Modifier.testTag("polish_confirm_button")
                ) {
                    Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Lancer le lissage")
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
