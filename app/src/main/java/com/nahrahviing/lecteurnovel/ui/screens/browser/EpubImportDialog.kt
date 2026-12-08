package com.nahrahviing.lecteurnovel.ui.screens.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nahrahviing.lecteurnovel.data.epub.DetectedEpubCollection
import com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping
import com.nahrahviing.lecteurnovel.data.epub.EpubVolumeCandidate
import java.util.Locale

@Composable
fun EpubImportDialog(
    collection: DetectedEpubCollection,
    onDismiss: () -> Unit,
    onConfirmImport: (List<EpubVolumeCandidate>, EpubImportGrouping) -> Unit
) {
    val volumes = collection.volumes
    var selectedUrls by remember(collection) {
        mutableStateOf(volumes.map { it.url }.toSet())
    }
    var grouping by remember(collection) {
        mutableStateOf(
            if (volumes.size > 1) EpubImportGrouping.MERGE_INTO_ONE_NOVEL
            else EpubImportGrouping.SEPARATE_NOVEL_PER_VOLUME
        )
    }

    val selectedList = remember(volumes, selectedUrls) {
        volumes.filter { it.url in selectedUrls }
    }

    fun formatSize(bytes: Long?): String? {
        if (bytes == null || bytes <= 0L) return null
        return when {
            bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f Mo", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format(Locale.US, "%.0f Ko", bytes / 1024.0)
            else -> "$bytes o"
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.AutoMirrored.Filled.LibraryBooks,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
        },
        title = {
            Text(
                text = if (volumes.size == 1) "Importer un volume EPUB" else "Importer des volumes EPUB",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // En-tête série
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (collection.coverUrl.isNotBlank()) {
                            AsyncImage(
                                model = collection.coverUrl,
                                contentDescription = collection.seriesTitle,
                                modifier = Modifier
                                    .size(width = 42.dp, height = 58.dp)
                                    .clip(RoundedCornerShape(6.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                        } else {
                            Icon(
                                Icons.AutoMirrored.Filled.MenuBook,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = collection.seriesTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${volumes.size} volume(s) EPUB" +
                                    if (collection.sourceSite.isNotBlank()) " • ${collection.sourceSite}" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Mode d'organisation
                Text(
                    text = "Organisation dans la bibliothèque",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { grouping = EpubImportGrouping.MERGE_INTO_ONE_NOVEL }
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = grouping == EpubImportGrouping.MERGE_INTO_ONE_NOVEL,
                            onClick = { grouping = EpubImportGrouping.MERGE_INTO_ONE_NOVEL }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Column {
                            Text("Regrouper dans un seul roman", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                            Text(
                                "Les chapitres de chaque volume s'enchaînent dans la série.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { grouping = EpubImportGrouping.SEPARATE_NOVEL_PER_VOLUME }
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = grouping == EpubImportGrouping.SEPARATE_NOVEL_PER_VOLUME,
                            onClick = { grouping = EpubImportGrouping.SEPARATE_NOVEL_PER_VOLUME }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Column {
                            Text("Un roman séparé par volume", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                            Text(
                                "Chaque fichier EPUB crée une fiche distincte.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // Sélection des volumes
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Volumes (${selectedList.size}/${volumes.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (volumes.size > 1) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = { selectedUrls = volumes.map { it.url }.toSet() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(32.dp)
                            ) {
                                Text("Tout", fontSize = 12.sp)
                            }
                            TextButton(
                                onClick = { selectedUrls = emptySet() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(32.dp)
                            ) {
                                Text("Aucun", fontSize = 12.sp)
                            }
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    itemsIndexed(volumes, key = { idx, v -> "${idx}_${v.url}" }) { _, volume ->
                        val isChecked = volume.url in selectedUrls
                        val sizeText = formatSize(volume.sizeBytes)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    selectedUrls = if (isChecked) {
                                        selectedUrls - volume.url
                                    } else {
                                        selectedUrls + volume.url
                                    }
                                }
                                .padding(vertical = 4.dp, horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = { checked ->
                                    selectedUrls = if (checked) {
                                        selectedUrls + volume.url
                                    } else {
                                        selectedUrls - volume.url
                                    }
                                }
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = volume.title,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (sizeText != null) {
                                    Text(
                                        text = sizeText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                modifier = Modifier.testTag("epub_import_confirm_button"),
                onClick = { onConfirmImport(selectedList, grouping) },
                enabled = selectedList.isNotEmpty()
            ) {
                Text(
                    if (selectedList.size <= 1) "Importer l'EPUB"
                    else "Importer (${selectedList.size} vol.)"
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annuler")
            }
        }
    )
}
