package com.nahrahviing.lecteurnovel.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.data.local.NovelGlossaryEntryEntity

@Composable
fun NovelGlossaryDialog(
    novelTitle: String,
    entries: List<NovelGlossaryEntryEntity>,
    isPolishedMode: Boolean = false,
    onAddOrUpdateEntry: (sourceTerm: String, targetTerm: String, isDoNotTranslate: Boolean, note: String) -> Unit,
    onToggleLock: (NovelGlossaryEntryEntity) -> Unit,
    onDeleteEntry: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    var filterMode by remember { mutableIntStateOf(0) } // 0 = Tous, 1 = Glossaire, 2 = Ne pas traduire
    var sourceInput by remember { mutableStateOf("") }
    var targetInput by remember { mutableStateOf("") }
    var noteInput by remember { mutableStateOf("") }
    var isDoNotTranslate by remember { mutableStateOf(false) }

    val filtered = remember(entries, filterMode) {
        when (filterMode) {
            1 -> entries.filter { it.entryType == NovelGlossaryEntryEntity.TYPE_GLOSSARY }
            2 -> entries.filter { it.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE }
            else -> entries
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = {
            Column {
                Text("Bible / Glossaire du roman", fontWeight = FontWeight.Bold)
                Text(
                    text = novelTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Formulaire rapide d'ajout manuel (verrouillé par l'utilisateur)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = sourceInput,
                            onValueChange = { sourceInput = it },
                            label = {
                                Text(
                                    if (isPolishedMode) "Terme à normaliser / Nom propre"
                                    else "Terme original (ZH/JA/KO/EN)"
                                )
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("glossary_source_input")
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (isPolishedMode) "Intouchable (ne pas modifier)"
                                else "Ne pas traduire (garder tel quel)",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Switch(
                                checked = isDoNotTranslate,
                                onCheckedChange = { isDoNotTranslate = it },
                                modifier = Modifier.testTag("glossary_dnt_switch")
                            )
                        }

                        if (!isDoNotTranslate) {
                            OutlinedTextField(
                                value = targetInput,
                                onValueChange = { targetInput = it },
                                label = {
                                    Text(
                                        if (isPolishedMode) "Forme française souhaitée"
                                        else "Traduction française imposée"
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("glossary_target_input")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = noteInput,
                                onValueChange = { noteInput = it },
                                label = { Text("Note (optionnel)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            FilledTonalButton(
                                enabled = sourceInput.isNotBlank() && (isDoNotTranslate || targetInput.isNotBlank()),
                                onClick = {
                                    onAddOrUpdateEntry(
                                        sourceInput.trim(),
                                        if (isDoNotTranslate) sourceInput.trim() else targetInput.trim(),
                                        isDoNotTranslate,
                                        noteInput.trim()
                                    )
                                    sourceInput = ""
                                    targetInput = ""
                                    noteInput = ""
                                },
                                modifier = Modifier.testTag("glossary_add_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = "Ajouter", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }

                // Filtres
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = filterMode == 0,
                        onClick = { filterMode = 0 },
                        label = { Text("Tous (${entries.size})", style = MaterialTheme.typography.labelSmall) }
                    )
                    FilterChip(
                        selected = filterMode == 1,
                        onClick = { filterMode = 1 },
                        label = { Text("Glossaire", style = MaterialTheme.typography.labelSmall) }
                    )
                    FilterChip(
                        selected = filterMode == 2,
                        onClick = { filterMode = 2 },
                        label = { Text("Intouchables", style = MaterialTheme.typography.labelSmall) }
                    )
                }

                if (filtered.isEmpty()) {
                    Text(
                        text = "Aucun terme enregistré pour le moment. LFM2.5 enrichit automatiquement cette Bible à chaque chapitre traduit, ou vous pouvez ajouter vos propres règles ci-dessus.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        items(filtered, key = { it.id }) { entry ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val isDnt = entry.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE
                                        sourceInput = entry.sourceTerm
                                        isDoNotTranslate = isDnt
                                        targetInput = if (isDnt) "" else entry.targetTerm
                                        noteInput = entry.note
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        val isDnt = entry.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE
                                        Text(
                                            text = if (isDnt) "${entry.sourceTerm} (Intouchable)" else "${entry.sourceTerm} → ${entry.targetTerm}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (entry.note.isNotBlank()) {
                                            Text(
                                                text = entry.note,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    IconButton(onClick = { onToggleLock(entry) }) {
                                        Icon(
                                            imageVector = if (entry.isLockedByUser) Icons.Default.Lock else Icons.Default.LockOpen,
                                            contentDescription = if (entry.isLockedByUser) "Verrouillé" else "Déverrouillé",
                                            tint = if (entry.isLockedByUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(onClick = { onDeleteEntry(entry.id) }) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteOutline,
                                            contentDescription = "Supprimer",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}
