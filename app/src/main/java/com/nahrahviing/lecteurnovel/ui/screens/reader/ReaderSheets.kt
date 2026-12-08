package com.nahrahviing.lecteurnovel.ui.screens.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.data.local.BookmarkEntity
import com.nahrahviing.lecteurnovel.data.local.ChapterSummary
import com.nahrahviing.lecteurnovel.ui.viewmodel.ReaderThemeMode
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderBookmarksSheet(
    bookmarks: List<BookmarkEntity>,
    surfaceColor: Color,
    textColor: Color,
    onSelectBookmark: (BookmarkEntity) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = surfaceColor) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                "${stringResource(R.string.reader_bookmarks)} (${bookmarks.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = textColor
            )
            Spacer(modifier = Modifier.height(8.dp))
            LazyColumn(modifier = Modifier.fillMaxHeight(0.6f)) {
                itemsIndexed(bookmarks) { _, bookmark ->
                    ListItem(
                        headlineContent = { Text(bookmark.chapterTitle, fontWeight = FontWeight.Bold, color = textColor) },
                        supportingContent = { Text(bookmark.snippet, color = textColor.copy(alpha = 0.7f), maxLines = 2) },
                        trailingContent = {
                            IconButton(onClick = { onDeleteBookmark(bookmark.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.action_delete), tint = MaterialTheme.colorScheme.error)
                            }
                        },
                        modifier = Modifier.clickable { onSelectBookmark(bookmark) }
                    )
                }
            }
        }
    }
}

@Composable
internal fun ReaderAddBookmarkDialog(
    snippet: String,
    surfaceColor: Color,
    textColor: Color,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ajouter un marque-page") },
        text = {
            Column {
                Text("Voulez-vous ajouter ce passage aux marque-pages ?")
                Spacer(modifier = Modifier.height(8.dp))
                Text(snippet, style = MaterialTheme.typography.bodySmall, color = textColor.copy(alpha = 0.7f))
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Ajouter") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        containerColor = surfaceColor,
        titleContentColor = textColor,
        textContentColor = textColor
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderTocSheet(
    chapters: List<ChapterSummary>,
    currentChapterIndex: Int,
    surfaceColor: Color,
    textColor: Color,
    onSelectChapter: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = surfaceColor) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                "${stringResource(R.string.reader_toc)} (${chapters.size} chapitres)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = textColor
            )
            Spacer(modifier = Modifier.height(8.dp))
            LazyColumn(modifier = Modifier.fillMaxHeight(0.6f)) {
                itemsIndexed(chapters, key = { _, chap -> chap.id }) { index, chap ->
                    val isCurrent = index == currentChapterIndex
                    ListItem(
                        headlineContent = {
                            Text(
                                chap.title,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else textColor,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        supportingContent = if (!chap.qualitySummary.isNullOrBlank()) {
                            {
                                Text(
                                    text = chap.qualitySummary,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = textColor.copy(alpha = 0.65f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            null
                        },
                        trailingContent = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                chap.qualityScore?.let { score ->
                                    val (badgeBg, badgeFg) = when {
                                        score >= 82 -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                                        score >= 70 -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                                        else -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = badgeBg,
                                        modifier = Modifier.testTag("toc_chapter_quality_${chap.chapterIndex}")
                                    ) {
                                        Text(
                                            text = "$score%",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = badgeFg,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                if (chap.isDownloaded) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = "Disponible hors-ligne",
                                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        modifier = Modifier.clickable { onSelectChapter(index) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderDisplaySettingsSheet(
    surfaceColor: Color,
    textColor: Color,
    fontSize: Float,
    lineHeight: Float,
    themeMode: ReaderThemeMode,
    isPagedMode: Boolean,
    onFontSizeChange: (Float) -> Unit,
    onLineHeightChange: (Float) -> Unit,
    onThemeModeChange: (ReaderThemeMode) -> Unit,
    onPagedModeChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = surfaceColor) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                stringResource(R.string.reader_display_settings),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = textColor
            )
            Spacer(modifier = Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Taille : ${fontSize.toInt()}sp", color = textColor, modifier = Modifier.width(100.dp))
                Slider(value = fontSize, onValueChange = onFontSizeChange, valueRange = 12f..32f, modifier = Modifier.weight(1f))
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Interligne : ${String.format(Locale.US, "%.1f", lineHeight)}",
                    color = textColor,
                    modifier = Modifier.width(100.dp)
                )
                Slider(value = lineHeight, onValueChange = onLineHeightChange, valueRange = 1.2f..2.5f, modifier = Modifier.weight(1f))
            }

            Text("Thème", fontWeight = FontWeight.Bold, color = textColor, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ReaderThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = themeMode == mode,
                        onClick = { onThemeModeChange(mode) },
                        label = {
                            val label = when (mode) {
                                ReaderThemeMode.SYSTEM -> "Système"
                                ReaderThemeMode.LIGHT -> "Clair"
                                ReaderThemeMode.SEPIA -> "Sépia"
                                ReaderThemeMode.DARK -> "Sombre"
                                ReaderThemeMode.OLED -> "OLED"
                                ReaderThemeMode.MINT -> "Menthe"
                                ReaderThemeMode.MIDNIGHT -> "Minuit"
                            }
                            Text(label)
                        }
                    )
                }
            }

            Text("Mode de lecture", fontWeight = FontWeight.Bold, color = textColor, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !isPagedMode,
                    onClick = { onPagedModeChange(false) },
                    leadingIcon = { Icon(Icons.Default.SwapVert, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Défilement continu") }
                )
                FilterChip(
                    selected = isPagedMode,
                    onClick = { onPagedModeChange(true) },
                    leadingIcon = { Icon(Icons.Default.AutoStories, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Tourner la page") }
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}
