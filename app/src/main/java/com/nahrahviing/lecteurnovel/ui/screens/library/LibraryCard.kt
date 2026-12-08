package com.nahrahviing.lecteurnovel.ui.screens.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.util.DownloadStatus
import com.nahrahviing.lecteurnovel.util.DownloadTask
import java.io.File

@Composable
fun NovelCard(
    novel: SavedNovelEntity,
    downloadedCount: Int = 0,
    activeTask: DownloadTask?,
    onClick: () -> Unit,
    onFavoriteToggle: () -> Unit,
    onChangeCategory: () -> Unit,
    onExport: () -> Unit,
    onDeleteFilesOnly: () -> Unit,
    onDeleteNovelAndFiles: () -> Unit,
    onRedownload: () -> Unit,
    onTranslateAi: () -> Unit = {},
    onPolishAi: () -> Unit = {},
    onOpenGlossary: () -> Unit = {}
) {
    var showMenu by remember { mutableStateOf(false) }

    val isDownloading = activeTask != null &&
        (activeTask.status == DownloadStatus.DOWNLOADING || activeTask.status == DownloadStatus.QUEUED)

    val isOfflineAvailable = remember(novel.epubFilePath, novel.exportMode) {
        if (novel.exportMode == "ONLINE_STREAM") {
            false
        } else if (novel.epubFilePath != null) {
            val f = File(novel.epubFilePath)
            f.exists() && f.length() > 0
        } else {
            novel.exportMode != "ONLINE_STREAM"
        }
    }

    val readProgressRatio = remember(novel.lastReadChapterIndex, novel.totalChapters) {
        if (novel.totalChapters > 0) {
            ((novel.lastReadChapterIndex + 1).toFloat() / novel.totalChapters).coerceIn(0f, 1f)
        } else 0f
    }

    val isCompleted = novel.totalChapters > 0 && novel.lastReadChapterIndex >= novel.totalChapters - 1

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("novel_card_${novel.originalUrl.hashCode()}")
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.72f)
            ) {
                if (novel.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = novel.coverUrl,
                        contentDescription = novel.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Book,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Badge de statut (Traduit IA / Lissé IA / En cours / Hors-ligne / En ligne)
                val aiLangBadge = remember(novel.isAiTranslated, novel.sourceLanguage) {
                    if (!novel.isAiTranslated) null
                    else if (!novel.sourceLanguage.isNullOrBlank()) "${novel.sourceLanguage} → FR"
                    else "IA → FR"
                }
                Surface(
                    shape = RoundedCornerShape(bottomEnd = 8.dp),
                    color = when {
                        novel.isAiTranslated -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.94f)
                        novel.isAiPolished -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.94f)
                        isDownloading -> Color(0xFFFF9800).copy(alpha = 0.92f)
                        isOfflineAvailable -> Color(0xFF2E7D32).copy(alpha = 0.92f)
                        else -> Color(0xFF1565C0).copy(alpha = 0.90f)
                    },
                    modifier = Modifier.align(Alignment.TopStart)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (aiLangBadge != null) {
                            Icon(Icons.Default.Translate, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiary, modifier = Modifier.size(11.dp))
                            Text(aiLangBadge, color = MaterialTheme.colorScheme.onTertiary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        } else if (novel.isAiPolished) {
                            Icon(Icons.Default.AutoFixHigh, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondary, modifier = Modifier.size(11.dp))
                            Text("Lissé IA", color = MaterialTheme.colorScheme.onSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        } else if (isDownloading) {
                            if (activeTask?.status == DownloadStatus.QUEUED) {
                                Icon(Icons.Default.HourglassEmpty, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
                                Text("En file...", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            } else {
                                Icon(Icons.Default.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
                                Text("${((activeTask?.progress ?: 0f) * 100).toInt()}%", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        } else if (isOfflineAvailable) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
                            Text("Hors-ligne", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        } else {
                            Icon(Icons.Default.Cloud, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
                            Text("En ligne", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Bouton favori
                IconButton(
                    onClick = onFavoriteToggle,
                    modifier = Modifier.align(Alignment.TopEnd)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                        modifier = Modifier.size(32.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (novel.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Favori",
                                tint = if (novel.isFavorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Badge de progression
                Surface(
                    shape = RoundedCornerShape(topStart = 8.dp),
                    color = Color.Black.copy(alpha = 0.75f),
                    modifier = Modifier.align(Alignment.BottomEnd)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (isCompleted) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = Color(0xFF81C784), modifier = Modifier.size(11.dp))
                            Text("Terminé", color = Color(0xFF81C784), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        } else {
                            val badgeLabel = if (novel.isAiDerived && novel.lastReadChapterIndex == 0 && novel.lastReadPosition == 0 && downloadedCount > 0 && downloadedCount < novel.totalChapters) {
                                "$downloadedCount/${novel.totalChapters} ch."
                            } else {
                                "Ch. ${novel.lastReadChapterIndex + 1}/${novel.totalChapters}"
                            }
                            Text(
                                badgeLabel,
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                if (readProgressRatio > 0f) {
                    LinearProgressIndicator(
                        progress = { readProgressRatio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .align(Alignment.BottomCenter),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color.Black.copy(alpha = 0.3f)
                    )
                }
            }

            Column(modifier = Modifier.padding(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = novel.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    Box {
                        IconButton(
                            onClick = { showMenu = true },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "Options du roman",
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Lire le roman") },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                                onClick = { showMenu = false; onClick() }
                            )
                            if (!novel.isAiPolished) {
                                DropdownMenuItem(
                                    text = { Text(if (novel.isAiTranslated) "Traduire la suite / Re-traduire…" else "Traduire par IA locale…") },
                                    leadingIcon = { Icon(Icons.Default.Translate, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                                    onClick = { showMenu = false; onTranslateAi() }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(if (novel.isAiPolished) "Lisser la suite / Re-lisser…" else "Lisser le texte FR (IA locale)…") },
                                leadingIcon = { Icon(Icons.Default.AutoFixHigh, contentDescription = null, tint = MaterialTheme.colorScheme.secondary) },
                                onClick = { showMenu = false; onPolishAi() }
                            )
                            DropdownMenuItem(
                                text = { Text("Bible / Glossaire du roman") },
                                leadingIcon = { Icon(Icons.Default.AutoStories, contentDescription = null) },
                                onClick = { showMenu = false; onOpenGlossary() }
                            )
                            DropdownMenuItem(
                                text = { Text("Changer de catégorie / Tag") },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Label, contentDescription = null) },
                                onClick = { showMenu = false; onChangeCategory() }
                            )
                            DropdownMenuItem(
                                text = { Text("Exporter (EPUB, PDF, ODT, TXT)...") },
                                leadingIcon = { Icon(Icons.Default.FileDownload, contentDescription = null) },
                                onClick = { showMenu = false; onExport() }
                            )
                            if (!novel.isAiDerived) {
                                DropdownMenuItem(
                                    text = { Text(if (isOfflineAvailable) "Re-télécharger" else "Télécharger hors-ligne") },
                                    leadingIcon = {
                                        Icon(
                                            if (isOfflineAvailable) Icons.Default.Refresh else Icons.Default.Download,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = { showMenu = false; onRedownload() }
                                )
                            }
                            HorizontalDivider()
                            if (!novel.isAiDerived) {
                                DropdownMenuItem(
                                    text = { Text("Supprimer les fichiers locaux") },
                                    leadingIcon = { Icon(Icons.Default.DeleteSweep, contentDescription = null) },
                                    onClick = { showMenu = false; onDeleteFilesOnly() }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Supprimer de la bibliothèque", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = {
                                    Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                },
                                onClick = { showMenu = false; onDeleteNovelAndFiles() }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                    modifier = Modifier.clickable { onChangeCategory() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Label,
                            contentDescription = null,
                            modifier = Modifier.size(10.dp),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = novel.category.ifBlank { "Général" },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = when {
                            novel.isAiTranslated -> "$downloadedCount/${novel.totalChapters} traduits"
                            novel.isAiPolished -> "$downloadedCount/${novel.totalChapters} lissés"
                            downloadedCount > 0 -> "$downloadedCount/${novel.totalChapters} hors-ligne"
                            else -> "${novel.totalChapters} chap."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun ContinueReadingBanner(
    novel: SavedNovelEntity,
    downloadedCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val progressRatio = if (novel.totalChapters > 0) {
        ((novel.lastReadChapterIndex + 1).toFloat() / novel.totalChapters.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("library_continue_reading_card")
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (novel.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = novel.coverUrl,
                    contentDescription = novel.title,
                    modifier = Modifier
                        .size(width = 50.dp, height = 70.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.size(width = 50.dp, height = 70.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Reprendre la lecture",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = novel.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Chapitre ${novel.lastReadChapterIndex + 1} / ${novel.totalChapters}" +
                        if (downloadedCount > 0) " • $downloadedCount hors-ligne" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
                LinearProgressIndicator(
                    progress = { progressRatio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
            }

            FilledTonalIconButton(onClick = onClick) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Reprendre la lecture")
            }
        }
    }
}

@Composable
fun NovelListRow(
    novel: SavedNovelEntity,
    downloadedCount: Int = 0,
    activeTask: DownloadTask?,
    onClick: () -> Unit,
    onFavoriteToggle: () -> Unit,
    onChangeCategory: () -> Unit,
    onExport: () -> Unit,
    onDeleteFilesOnly: () -> Unit,
    onDeleteNovelAndFiles: () -> Unit,
    onRedownload: () -> Unit,
    onTranslateAi: () -> Unit = {},
    onPolishAi: () -> Unit = {},
    onOpenGlossary: () -> Unit = {}
) {
    var showMenu by remember { mutableStateOf(false) }
    val progressRatio = if (novel.totalChapters > 0) {
        ((novel.lastReadChapterIndex + 1).toFloat() / novel.totalChapters.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val isDownloading = activeTask != null &&
        (activeTask.status == DownloadStatus.DOWNLOADING || activeTask.status == DownloadStatus.QUEUED)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("novel_row_${novel.originalUrl.hashCode()}")
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (novel.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = novel.coverUrl,
                    contentDescription = novel.title,
                    modifier = Modifier
                        .size(width = 52.dp, height = 72.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.size(width = 52.dp, height = 72.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Book, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = novel.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        if (novel.isAiTranslated) {
                            append(novel.sourceLanguage?.let { "$it→FR" } ?: "IA→FR")
                            append(" • ")
                        } else if (novel.isAiPolished) {
                            append("Lissé IA • ")
                        }
                        append("Ch. ${novel.lastReadChapterIndex + 1}/${novel.totalChapters}")
                        if (novel.isAiTranslated) {
                            append(" • $downloadedCount traduits")
                        } else if (novel.isAiPolished) {
                            append(" • $downloadedCount lissés")
                        } else if (downloadedCount > 0) {
                            append(" • $downloadedCount hors-ligne")
                        }
                        if (isDownloading) append(" • ${((activeTask?.progress ?: 0f) * 100).toInt()}%")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
                LinearProgressIndicator(
                    progress = { progressRatio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
            }

            IconButton(onClick = onFavoriteToggle) {
                Icon(
                    imageVector = if (novel.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = "Favori",
                    tint = if (novel.isFavorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Box {
                IconButton(onClick = { showMenu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Options du roman")
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Lire le roman") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                        onClick = { showMenu = false; onClick() }
                    )
                    if (!novel.isAiPolished) {
                        DropdownMenuItem(
                            text = { Text(if (novel.isAiTranslated) "Traduire la suite / Re-traduire…" else "Traduire par IA locale…") },
                            leadingIcon = { Icon(Icons.Default.Translate, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                            onClick = { showMenu = false; onTranslateAi() }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (novel.isAiPolished) "Lisser la suite / Re-lisser…" else "Lisser le texte FR (IA locale)…") },
                        leadingIcon = { Icon(Icons.Default.AutoFixHigh, contentDescription = null, tint = MaterialTheme.colorScheme.secondary) },
                        onClick = { showMenu = false; onPolishAi() }
                    )
                    DropdownMenuItem(
                        text = { Text("Bible / Glossaire du roman") },
                        leadingIcon = { Icon(Icons.Default.AutoStories, contentDescription = null) },
                        onClick = { showMenu = false; onOpenGlossary() }
                    )
                    DropdownMenuItem(
                        text = { Text("Changer de catégorie / Tag") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.Label, contentDescription = null) },
                        onClick = { showMenu = false; onChangeCategory() }
                    )
                    DropdownMenuItem(
                        text = { Text("Exporter (EPUB, PDF, ODT, TXT)...") },
                        leadingIcon = { Icon(Icons.Default.FileDownload, contentDescription = null) },
                        onClick = { showMenu = false; onExport() }
                    )
                    if (!novel.isAiDerived) {
                        DropdownMenuItem(
                            text = { Text("Télécharger / Reprendre hors-ligne") },
                            leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                            onClick = { showMenu = false; onRedownload() }
                        )
                    }
                    HorizontalDivider()
                    if (!novel.isAiDerived) {
                        DropdownMenuItem(
                            text = { Text("Supprimer les fichiers locaux") },
                            leadingIcon = { Icon(Icons.Default.DeleteSweep, contentDescription = null) },
                            onClick = { showMenu = false; onDeleteFilesOnly() }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Supprimer de la bibliothèque", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { showMenu = false; onDeleteNovelAndFiles() }
                    )
                }
            }
        }
    }
}
