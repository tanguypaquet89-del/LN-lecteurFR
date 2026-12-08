package com.nahrahviing.lecteurnovel.ui.screens.reader

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.ui.theme.RubyAccentColor

@Composable
internal fun ReaderTopOverlayBar(
    novelTitle: String,
    chapterTitle: String,
    surfaceColor: Color,
    textColor: Color,
    isTablet: Boolean,
    isTwoColumnMode: Boolean,
    isAutoScrolling: Boolean,
    isPagedMode: Boolean,
    onNavigateBack: () -> Unit,
    onToggleTwoColumn: () -> Unit,
    onShowBookmarks: () -> Unit,
    onToggleAutoScroll: () -> Unit,
    onTogglePagedMode: () -> Unit,
    showTranslateOption: Boolean = true,
    onTranslateAi: () -> Unit = {},
    onPolishAi: () -> Unit = {},
    onOpenGlossary: () -> Unit = {},
    onShowToc: () -> Unit,
    onShowSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showAiMenu by remember { mutableStateOf(false) }
    Surface(
        color = surfaceColor.copy(alpha = 0.95f),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                modifier = Modifier.testTag("reader_back_button"),
                onClick = onNavigateBack
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = textColor)
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = novelTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = textColor,
                    maxLines = 1
                )
                Text(
                    text = chapterTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = textColor.copy(alpha = 0.7f),
                    maxLines = 1
                )
            }

            if (isTablet) {
                IconButton(
                    modifier = Modifier.testTag("reader_two_column_button"),
                    onClick = onToggleTwoColumn
                ) {
                    Icon(
                        imageVector = if (isTwoColumnMode) Icons.Default.ViewAgenda else Icons.Default.VerticalSplit,
                        contentDescription = if (isTwoColumnMode) "Mode 1 colonne" else "Mode 2 colonnes",
                        tint = if (isTwoColumnMode) RubyAccentColor else textColor
                    )
                }
            }

            IconButton(
                modifier = Modifier.testTag("reader_bookmarks_button"),
                onClick = onShowBookmarks
            ) {
                Icon(Icons.Default.Bookmarks, contentDescription = stringResource(R.string.reader_bookmarks), tint = textColor)
            }

            IconButton(
                modifier = Modifier.testTag("reader_autoscroll_button"),
                onClick = onToggleAutoScroll
            ) {
                Icon(
                    imageVector = if (isAutoScrolling) Icons.Default.PauseCircle else Icons.Default.PlayCircle,
                    contentDescription = if (isAutoScrolling) "Arrêter le défilement auto" else "Démarrer le défilement auto",
                    tint = if (isAutoScrolling) RubyAccentColor else textColor
                )
            }

            IconButton(
                modifier = Modifier.testTag("reader_paged_mode_button"),
                onClick = onTogglePagedMode
            ) {
                Icon(
                    imageVector = if (isPagedMode) Icons.Default.AutoStories else Icons.Default.SwapVert,
                    contentDescription = if (isPagedMode) "Mode Tourner la page" else "Mode Défilement continu",
                    tint = if (isPagedMode) RubyAccentColor else textColor
                )
            }

            Box {
                IconButton(
                    modifier = Modifier.testTag("reader_translate_ai_button"),
                    onClick = { showAiMenu = true }
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoFixHigh,
                        contentDescription = "IA locale (Traduire / Lisser)",
                        tint = textColor
                    )
                }
                DropdownMenu(
                    expanded = showAiMenu,
                    onDismissRequest = { showAiMenu = false }
                ) {
                    if (showTranslateOption) {
                        DropdownMenuItem(
                            modifier = Modifier.testTag("reader_ai_menu_translate"),
                            text = { Text(stringResource(R.string.ai_menu_translate)) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Translate,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            },
                            onClick = {
                                showAiMenu = false
                                onTranslateAi()
                            }
                        )
                    }
                    DropdownMenuItem(
                        modifier = Modifier.testTag("reader_ai_menu_polish"),
                        text = { Text(stringResource(R.string.ai_menu_polish)) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.AutoFixHigh,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        },
                        onClick = {
                            showAiMenu = false
                            onPolishAi()
                        }
                    )
                    DropdownMenuItem(
                        modifier = Modifier.testTag("reader_ai_menu_glossary"),
                        text = { Text(stringResource(R.string.ai_menu_glossary)) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.AutoStories,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary
                            )
                        },
                        onClick = {
                            showAiMenu = false
                            onOpenGlossary()
                        }
                    )
                }
            }

            IconButton(
                modifier = Modifier.testTag("reader_toc_button"),
                onClick = onShowToc
            ) {
                Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = stringResource(R.string.reader_toc), tint = textColor)
            }

            IconButton(
                modifier = Modifier.testTag("reader_settings_button"),
                onClick = onShowSettings
            ) {
                Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.reader_display_settings), tint = textColor)
            }
        }
    }
}

@Composable
internal fun ReaderBottomStatusFooter(
    currentChapterNumber: Int,
    totalChapters: Int,
    chapterProgressPercent: Int,
    remainingMinutes: Int,
    textColor: Color,
    backgroundColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = backgroundColor.copy(alpha = 0.9f),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Ch. $currentChapterNumber / $totalChapters",
                style = MaterialTheme.typography.labelSmall,
                color = textColor.copy(alpha = 0.6f)
            )
            Text(
                text = if (remainingMinutes > 0) "$chapterProgressPercent% • ~$remainingMinutes min" else "$chapterProgressPercent%",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = textColor.copy(alpha = 0.65f)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ParagraphItem(
    paraText: String,
    fontSize: Float,
    lineHeight: Float,
    selectedFontFamily: FontFamily,
    textColor: Color,
    onParagraphClick: () -> Unit,
    onParagraphLongClick: () -> Unit
) {
    Surface(
        color = Color.Transparent,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .combinedClickable(
                onClick = onParagraphClick,
                onLongClick = onParagraphLongClick
            )
    ) {
        Text(
            text = paraText,
            fontSize = fontSize.sp,
            lineHeight = (fontSize * lineHeight).sp,
            fontFamily = selectedFontFamily,
            color = textColor,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
        )
    }
}
