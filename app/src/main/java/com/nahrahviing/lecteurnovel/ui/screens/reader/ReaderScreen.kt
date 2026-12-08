package com.nahrahviing.lecteurnovel.ui.screens.reader

import android.app.Activity
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.data.util.ReaderPaginationHelper
import com.nahrahviing.lecteurnovel.data.util.TranslatorCreditHelper
import com.nahrahviing.lecteurnovel.ui.components.NovelGlossaryDialog
import com.nahrahviing.lecteurnovel.ui.components.ParagraphActionDialog
import com.nahrahviing.lecteurnovel.ui.components.PolishNovelDialog
import com.nahrahviing.lecteurnovel.ui.components.TranslateNovelDialog
import com.nahrahviing.lecteurnovel.ui.components.TranslatorCreditCard
import com.nahrahviing.lecteurnovel.ui.theme.*
import com.nahrahviing.lecteurnovel.ui.viewmodel.ReaderFontMode
import com.nahrahviing.lecteurnovel.ui.viewmodel.ReaderThemeMode
import com.nahrahviing.lecteurnovel.ui.viewmodel.ReaderViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun ReaderScreen(
    viewModel: ReaderViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToSettings: () -> Unit = {}
) {
    val context = LocalContext.current
    val novel by viewModel.activeNovel.collectAsStateWithLifecycle()
    val chapters by viewModel.activeChapters.collectAsStateWithLifecycle()
    val currentChapterIndex by viewModel.currentChapterIndex.collectAsStateWithLifecycle()
    val paragraphs by viewModel.currentParagraphs.collectAsStateWithLifecycle()

    val fontSize by viewModel.fontSize.collectAsStateWithLifecycle()
    val lineHeight by viewModel.lineHeight.collectAsStateWithLifecycle()
    val horizPadding by viewModel.horizontalPadding.collectAsStateWithLifecycle()
    val vertPadding by viewModel.verticalPadding.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val fontMode by viewModel.fontMode.collectAsStateWithLifecycle()
    val isLoadingChapter by viewModel.isLoadingChapter.collectAsStateWithLifecycle()
    val chapterLoadError by viewModel.chapterLoadError.collectAsStateWithLifecycle()
    val userFeedbackMessage by viewModel.userFeedbackMessage.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val localModelsState by viewModel.localModelsState.collectAsStateWithLifecycle()

    val keepScreenOn by viewModel.keepScreenOn.collectAsStateWithLifecycle()
    val autoScrollSpeed by viewModel.autoScrollSpeed.collectAsStateWithLifecycle()
    val isPagedMode by viewModel.isPagedReadingMode.collectAsStateWithLifecycle()

    var showControls by remember { mutableStateOf(false) }
    var showTocSheet by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var showAddBookmarkDialog by remember { mutableStateOf(false) }
    var bookmarkSnippetText by remember { mutableStateOf("") }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showTranslateDialog by remember { mutableStateOf(false) }
    var showPolishDialog by remember { mutableStateOf(false) }
    var showGlossaryDialog by remember { mutableStateOf(false) }
    var isTwoColumnMode by remember { mutableStateOf(false) }
    var isAutoScrolling by remember { mutableStateOf(false) }

    var showParagraphActionDialog by remember { mutableStateOf(false) }
    var selectedParagraphText by remember { mutableStateOf("") }
    var selectedParagraphIndex by remember { mutableIntStateOf(0) }

    val currentChapter = chapters.getOrNull(currentChapterIndex)
    val listState = rememberLazyListState()
    val twoColScrollState = rememberScrollState()
    val coroutineScope = rememberCoroutineScope()
    var latestVisibleParagraphIndex by remember { mutableIntStateOf(0) }

    val navigationNonce by viewModel.navigationNonce.collectAsStateWithLifecycle()
    val latestParagraphs by rememberUpdatedState(paragraphs)

    // Restauration de la position sauvegardée par index de paragraphe
    LaunchedEffect(novel?.originalUrl, currentChapterIndex, paragraphs.size, navigationNonce) {
        if (paragraphs.isEmpty()) return@LaunchedEffect
        val currentNovel = novel
        val savedIndex = if (
            currentNovel != null &&
            viewModel.getCurrentSourceChapterOrdinal() == currentNovel.lastReadChapterIndex &&
            currentNovel.lastReadPosition in paragraphs.indices
        ) {
            // +1 pour l'item titre de chapitre en tête de LazyColumn
            currentNovel.lastReadPosition + 1
        } else {
            0
        }
        listState.scrollToItem(savedIndex)
    }

    // Sauvegarde automatique avec debounce (toutes les 1.5s après arrêt du scroll)
    LaunchedEffect(listState, currentChapterIndex, isPagedMode) {
        if (isPagedMode) return@LaunchedEffect
        snapshotFlow { (listState.firstVisibleItemIndex - 1).coerceAtLeast(0) }
            .distinctUntilChanged()
            .debounce(1500L)
            .collect { paragraphIdx ->
                if (latestParagraphs.isNotEmpty()) {
                    viewModel.updateProgress(paragraphIdx)
                }
            }
    }

    // Maintien de l'écran allumé + mode immersif plein écran
    val activity = context as? Activity
    DisposableEffect(keepScreenOn) {
        if (keepScreenOn) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    DisposableEffect(showControls) {
        val window = activity?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (showControls) {
                controller.show(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            val w = activity?.window
            if (w != null) {
                WindowCompat.getInsetsController(w, w.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    LaunchedEffect(isAutoScrolling, autoScrollSpeed, isTwoColumnMode) {
        while (isAutoScrolling) {
            val step = autoScrollSpeed.coerceIn(1, 10).toFloat() * 1.5f
            if (isTwoColumnMode) {
                twoColScrollState.scrollBy(step)
            } else {
                listState.scrollBy(step)
            }
            delay(40L)
        }
    }

    val translatorCredits = remember(currentChapter?.url, novel?.originalUrl, paragraphs, novel?.author) {
        TranslatorCreditHelper.resolveCredits(
            novelUrl = novel?.originalUrl,
            chapterUrl = currentChapter?.url,
            paragraphs = paragraphs,
            author = novel?.author
        )
    }

    LaunchedEffect(userFeedbackMessage) {
        userFeedbackMessage?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.clearFeedbackMessage()
        }
    }

    BackHandler {
        when {
            showPolishDialog -> showPolishDialog = false
            showTranslateDialog -> showTranslateDialog = false
            showParagraphActionDialog -> showParagraphActionDialog = false
            showBookmarksSheet -> showBookmarksSheet = false
            showTocSheet -> showTocSheet = false
            showSettingsSheet -> showSettingsSheet = false
            showAddBookmarkDialog -> showAddBookmarkDialog = false
            showControls -> showControls = false
            else -> {
                viewModel.updateProgress(latestVisibleParagraphIndex)
                onNavigateBack()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.commitCurrentSession()
            viewModel.updateProgress(latestVisibleParagraphIndex)
        }
    }

    val systemInDark = isSystemInDarkTheme()
    val resolvedTheme = if (themeMode == ReaderThemeMode.SYSTEM) {
        if (systemInDark) ReaderThemeMode.DARK else ReaderThemeMode.LIGHT
    } else themeMode

    val (backgroundColor, textColor, surfaceColor) = when (resolvedTheme) {
        ReaderThemeMode.LIGHT -> Triple(LightReaderBackground, LightReaderOnBackground, LightReaderSurface)
        ReaderThemeMode.SEPIA -> Triple(SepiaBackground, SepiaOnBackground, SepiaSurface)
        ReaderThemeMode.DARK -> Triple(DarkReaderBackground, DarkReaderOnBackground, DarkReaderSurface)
        ReaderThemeMode.OLED -> Triple(OledReaderBackground, OledReaderOnBackground, OledReaderSurface)
        ReaderThemeMode.MINT -> Triple(MintReaderBackground, MintReaderOnBackground, MintReaderSurface)
        ReaderThemeMode.MIDNIGHT -> Triple(MidnightReaderBackground, MidnightReaderOnBackground, MidnightReaderSurface)
        ReaderThemeMode.SYSTEM -> Triple(DarkReaderBackground, DarkReaderOnBackground, DarkReaderSurface)
    }

    val selectedFontFamily = remember(fontMode) {
        when (fontMode) {
            ReaderFontMode.LORA -> FontFamily(Font(R.font.lora, FontWeight.Normal))
            ReaderFontMode.MERRIWEATHER -> FontFamily(Font(R.font.merriweather, FontWeight.Normal))
            ReaderFontMode.ROBOTO_SERIF -> FontFamily(Font(R.font.roboto_serif, FontWeight.Normal))
            ReaderFontMode.CINZEL -> FontFamily(Font(R.font.cinzel, FontWeight.Normal))
            ReaderFontMode.SERIF, ReaderFontMode.GARAMOND, ReaderFontMode.BASKERVILLE, ReaderFontMode.PALATINO -> FontFamily.Serif
            ReaderFontMode.SANS_SERIF, ReaderFontMode.TREBUCHET -> FontFamily.SansSerif
            ReaderFontMode.MONOSPACE -> FontFamily.Monospace
            ReaderFontMode.CURSIVE -> FontFamily.Cursive
            else -> FontFamily.Default
        }
    }

    val toggleControlsAction = {
        if (isAutoScrolling) isAutoScrolling = false else showControls = !showControls
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundColor)
            .clickable { toggleControlsAction() }
    ) {
        val isTablet = maxWidth >= 760.dp
        val is14InchTablet = maxWidth >= 1100.dp
        val horizontalScreenPadding = if (is14InchTablet) (horizPadding + 32).dp else if (isTablet) (horizPadding + 16).dp else horizPadding.dp
        val maxContentWidth = if (isTwoColumnMode && isTablet) 1500.dp else if (is14InchTablet) 920.dp else if (isTablet) 820.dp else Dp.Unspecified

        // Pagination dynamique adaptée à l'écran, à la police et à l'interligne
        val viewportWidthDp = (minOf(maxWidth.value, 850f) - horizontalScreenPadding.value * 2f).coerceAtLeast(200f)
        val viewportHeightDp = (maxHeight.value - (vertPadding * 2f + 130f)).coerceAtLeast(280f)
        val pages = remember(paragraphs, viewportWidthDp, viewportHeightDp, fontSize, lineHeight) {
            ReaderPaginationHelper.paginateParagraphs(
                paragraphs = paragraphs,
                viewportWidthDp = viewportWidthDp,
                viewportHeightDp = viewportHeightDp,
                fontSizeSp = fontSize,
                lineHeightMultiplier = lineHeight
            )
        }
        val pagerState = rememberPagerState(pageCount = { maxOf(1, pages.size) })
        LaunchedEffect(novel?.originalUrl, currentChapterIndex, pages.size, isPagedMode, navigationNonce) {
            if (!isPagedMode || pages.isEmpty()) return@LaunchedEffect
            val currentNovel = novel
            val targetPage = if (
                currentNovel != null &&
                currentChapterIndex == currentNovel.lastReadChapterIndex &&
                currentNovel.lastReadPosition > 0
            ) {
                val found = pages.indexOfFirst { page ->
                    page.any { it.first >= currentNovel.lastReadPosition }
                }
                if (found >= 0) found else 0
            } else {
                0
            }
            runCatching { pagerState.scrollToPage(targetPage.coerceIn(0, maxOf(0, pages.size - 1))) }
        }

        val currentVisibleParagraphIndex by remember(isPagedMode, pages, pagerState, listState) {
            derivedStateOf {
                if (isPagedMode) {
                    pages.getOrNull(pagerState.currentPage)?.firstOrNull()?.first ?: 0
                } else {
                    (listState.firstVisibleItemIndex - 1).coerceAtLeast(0)
                }
            }
        }

        SideEffect {
            latestVisibleParagraphIndex = currentVisibleParagraphIndex
        }

        LaunchedEffect(isPagedMode, pagerState, pages, currentChapterIndex) {
            if (!isPagedMode) return@LaunchedEffect
            snapshotFlow { pages.getOrNull(pagerState.currentPage)?.firstOrNull()?.first ?: 0 }
                .distinctUntilChanged()
                .debounce(1500L)
                .collect { paragraphIdx ->
                    if (latestParagraphs.isNotEmpty()) {
                        viewModel.updateProgress(paragraphIdx)
                    }
                }
        }

        val progressPercent by remember(paragraphs.size, currentVisibleParagraphIndex, isPagedMode, pages.size, pagerState) {
            derivedStateOf {
                if (isPagedMode && pages.isNotEmpty()) {
                    (((pagerState.currentPage + 1).toFloat() / pages.size.toFloat()) * 100f).toInt().coerceIn(0, 100)
                } else if (paragraphs.isNotEmpty()) {
                    (((currentVisibleParagraphIndex + 1).toFloat() / paragraphs.size.toFloat()) * 100f).toInt().coerceIn(0, 100)
                } else 0
            }
        }

        val remainingMinutes = remember(paragraphs, currentVisibleParagraphIndex) {
            ReaderPaginationHelper.estimateRemainingMinutes(paragraphs, currentVisibleParagraphIndex)
        }

        if (!isPagedMode) {
            if (currentChapter == null) {
                Box(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                    if (isLoadingChapter) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(stringResource(R.string.reader_loading_chapter), color = textColor)
                        }
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(chapterLoadError ?: stringResource(R.string.reader_no_chapter), color = textColor)
                            if (novel != null) {
                                Spacer(modifier = Modifier.height(16.dp))
                                Button(onClick = { viewModel.ensureChapterLoaded(currentChapterIndex) }) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Réessayer")
                                }
                            }
                        }
                    }
                }
            } else if (isTablet && isTwoColumnMode && !isLoadingChapter && paragraphs.isNotEmpty()) {
                // Mode 2 colonnes sur tablette
                Box(
                    modifier = Modifier.fillMaxSize().verticalScroll(twoColScrollState),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = maxContentWidth)
                            .padding(horizontal = horizontalScreenPadding, vertical = vertPadding.dp + 56.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = currentChapter.title,
                            fontSize = (fontSize + 4).sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = selectedFontFamily,
                            color = textColor,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp)
                        )
                        val mid = (paragraphs.size + 1) / 2
                        val leftList = paragraphs.subList(0, mid)
                        val rightList = paragraphs.subList(mid, paragraphs.size)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                            Column(modifier = Modifier.weight(1f)) {
                                leftList.forEachIndexed { idx, paraText ->
                                    ParagraphItem(
                                        paraText = paraText,
                                        fontSize = fontSize,
                                        lineHeight = lineHeight,
                                        selectedFontFamily = selectedFontFamily,
                                        textColor = textColor,
                                        onParagraphClick = toggleControlsAction,
                                        onParagraphLongClick = {
                                            selectedParagraphText = paraText
                                            selectedParagraphIndex = idx
                                            showParagraphActionDialog = true
                                        }
                                    )
                                }
                            }
                            Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(textColor.copy(alpha = 0.12f)))
                            Column(modifier = Modifier.weight(1f)) {
                                rightList.forEachIndexed { idx, paraText ->
                                    val realIdx = mid + idx
                                    ParagraphItem(
                                        paraText = paraText,
                                        fontSize = fontSize,
                                        lineHeight = lineHeight,
                                        selectedFontFamily = selectedFontFamily,
                                        textColor = textColor,
                                        onParagraphClick = toggleControlsAction,
                                        onParagraphLongClick = {
                                            selectedParagraphText = paraText
                                            selectedParagraphIndex = realIdx
                                            showParagraphActionDialog = true
                                        }
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(36.dp))
                        ChapterNavigationRow(
                            currentChapterIndex = currentChapterIndex,
                            totalChapters = chapters.size,
                            onPrev = { viewModel.setChapterIndex(currentChapterIndex - 1) },
                            onNext = { viewModel.setChapterIndex(currentChapterIndex + 1) }
                        )
                        Spacer(modifier = Modifier.height(48.dp))
                    }
                }
            } else {
                // LazyColumn haute performance (rendu paresseux des paragraphes)
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = maxContentWidth),
                        contentPadding = PaddingValues(
                            start = horizontalScreenPadding,
                            end = horizontalScreenPadding,
                            top = vertPadding.dp + 56.dp,
                            bottom = vertPadding.dp + 72.dp
                        )
                    ) {
                        item(key = "chapter_title") {
                            Text(
                                text = currentChapter.title,
                                fontSize = (fontSize + 4).sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = selectedFontFamily,
                                color = textColor,
                                modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp)
                            )
                        }

                        if (isLoadingChapter) {
                            item(key = "loading") {
                                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                        Spacer(modifier = Modifier.height(16.dp))
                                        Text(stringResource(R.string.reader_loading_chapter), style = MaterialTheme.typography.bodyMedium, color = textColor.copy(alpha = 0.8f))
                                    }
                                }
                            }
                        } else if (paragraphs.isEmpty()) {
                            item(key = "empty_error") {
                                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp), contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = chapterLoadError ?: "Ce chapitre n'a pas encore été téléchargé.",
                                            fontSize = fontSize.sp,
                                            color = textColor,
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            fontWeight = FontWeight.Medium
                                        )
                                        Spacer(modifier = Modifier.height(16.dp))
                                        if (novel?.isAiDerived == true) {
                                            Button(onClick = {
                                                if (novel?.isAiPolished == true) showPolishDialog = true else showTranslateDialog = true
                                            }) {
                                                Text(if (novel?.isAiPolished == true) "Lisser ce chapitre par IA" else "Traduire ce chapitre par IA")
                                            }
                                        } else {
                                            Button(onClick = { viewModel.ensureChapterLoaded(currentChapterIndex) }) {
                                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text("Charger le chapitre en ligne")
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            itemsIndexed(paragraphs, key = { idx, _ -> "p_$idx" }) { pIndex, paraText ->
                                ParagraphItem(
                                    paraText = paraText,
                                    fontSize = fontSize,
                                    lineHeight = lineHeight,
                                    selectedFontFamily = selectedFontFamily,
                                    textColor = textColor,
                                    onParagraphClick = toggleControlsAction,
                                    onParagraphLongClick = {
                                        selectedParagraphText = paraText
                                        selectedParagraphIndex = pIndex
                                        showParagraphActionDialog = true
                                    }
                                )
                            }

                            if (translatorCredits.hasSupportOptions || translatorCredits.detectedNotes.isNotEmpty()) {
                                item(key = "translator_credits") {
                                    Spacer(modifier = Modifier.height(24.dp))
                                    TranslatorCreditCard(
                                        credits = translatorCredits,
                                        cardBackgroundColor = surfaceColor,
                                        textColor = textColor
                                    )
                                }
                            }
                        }

                        item(key = "chapter_nav") {
                            Spacer(modifier = Modifier.height(32.dp))
                            ChapterNavigationRow(
                                currentChapterIndex = currentChapterIndex,
                                totalChapters = chapters.size,
                                onPrev = { viewModel.setChapterIndex(currentChapterIndex - 1) },
                                onNext = { viewModel.setChapterIndex(currentChapterIndex + 1) }
                            )
                        }
                    }
                }
            }
        } else {
            // Mode Tourner la page avec pagination dynamique
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = horizontalScreenPadding, vertical = vertPadding.dp + 48.dp),
                contentAlignment = Alignment.Center
            ) {
                if (currentChapter != null && pages.isNotEmpty()) {
                    HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { pageIdx ->
                        val pageParagraphs = pages.getOrNull(pageIdx) ?: emptyList()
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = if (isTablet) 850.dp else Dp.Unspecified),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = currentChapter.title,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = textColor.copy(alpha = 0.6f),
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Page ${pageIdx + 1} / ${pages.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = textColor.copy(alpha = 0.7f)
                                )
                            }

                            Column(
                                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (pageIdx == 0) {
                                    Text(
                                        text = currentChapter.title,
                                        fontSize = (fontSize + 3).sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = selectedFontFamily,
                                        color = textColor,
                                        modifier = Modifier.padding(bottom = 12.dp)
                                    )
                                }
                                pageParagraphs.forEach { (index, paraText) ->
                                    ParagraphItem(
                                        paraText = paraText,
                                        fontSize = fontSize,
                                        lineHeight = lineHeight,
                                        selectedFontFamily = selectedFontFamily,
                                        textColor = textColor,
                                        onParagraphClick = toggleControlsAction,
                                        onParagraphLongClick = {
                                            selectedParagraphText = paraText
                                            selectedParagraphIndex = index
                                            showParagraphActionDialog = true
                                        }
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = {
                                        coroutineScope.launch {
                                            if (pagerState.currentPage > 0) pagerState.animateScrollToPage(pagerState.currentPage - 1)
                                            else if (currentChapterIndex > 0) viewModel.setChapterIndex(currentChapterIndex - 1)
                                        }
                                    },
                                    enabled = pagerState.currentPage > 0 || currentChapterIndex > 0
                                ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Page précédente", tint = textColor) }

                                LinearProgressIndicator(
                                    progress = { (pageIdx + 1).toFloat() / pages.size.toFloat() },
                                    modifier = Modifier.weight(1f).padding(horizontal = 16.dp).height(4.dp),
                                    color = RubyAccentColor,
                                    trackColor = textColor.copy(alpha = 0.2f)
                                )

                                IconButton(
                                    onClick = {
                                        coroutineScope.launch {
                                            if (pagerState.currentPage < pages.size - 1) pagerState.animateScrollToPage(pagerState.currentPage + 1)
                                            else if (currentChapterIndex < chapters.size - 1) viewModel.setChapterIndex(currentChapterIndex + 1)
                                        }
                                    },
                                    enabled = pagerState.currentPage < pages.size - 1 || currentChapterIndex < chapters.size - 1
                                ) { Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Page suivante", tint = textColor) }
                            }
                        }
                    }
                } else if (isLoadingChapter) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = RubyAccentColor)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(stringResource(R.string.reader_loading_chapter), color = textColor)
                        }
                    }
                } else if (currentChapter == null) {
                    Box(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(chapterLoadError ?: stringResource(R.string.reader_no_chapter), color = textColor)
                            if (novel != null) {
                                Spacer(modifier = Modifier.height(16.dp))
                                Button(onClick = { viewModel.ensureChapterLoaded(currentChapterIndex) }) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Réessayer")
                                }
                            }
                        }
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(horizontal = 20.dp)
                        ) {
                            Text(
                                text = currentChapter.title,
                                fontSize = (fontSize + 2).sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = selectedFontFamily,
                                color = textColor,
                                modifier = Modifier.padding(bottom = 16.dp)
                            )
                            Text(
                                text = chapterLoadError ?: "Ce chapitre n'a pas encore été téléchargé.",
                                fontSize = fontSize.sp,
                                color = textColor,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            if (novel?.isAiDerived == true) {
                                Button(onClick = {
                                    if (novel?.isAiPolished == true) showPolishDialog = true else showTranslateDialog = true
                                }) {
                                    Text(if (novel?.isAiPolished == true) "Lisser ce chapitre par IA" else "Traduire ce chapitre par IA")
                                }
                            } else {
                                Button(onClick = { viewModel.ensureChapterLoaded(currentChapterIndex) }) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Charger le chapitre en ligne")
                                }
                            }
                            Spacer(modifier = Modifier.height(24.dp))
                            ChapterNavigationRow(
                                currentChapterIndex = currentChapterIndex,
                                totalChapters = chapters.size,
                                onPrev = { viewModel.setChapterIndex(currentChapterIndex - 1) },
                                onNext = { viewModel.setChapterIndex(currentChapterIndex + 1) }
                            )
                        }
                    }
                }
            }
        }

        if (currentChapter != null && !isPagedMode) {
            ReaderBottomStatusFooter(
                currentChapterNumber = currentChapterIndex + 1,
                totalChapters = chapters.size,
                chapterProgressPercent = progressPercent,
                remainingMinutes = remainingMinutes,
                textColor = textColor,
                backgroundColor = backgroundColor,
                modifier = Modifier.align(Alignment.BottomCenter).zIndex(2f)
            )
        }

        if (showControls) {
            ReaderTopOverlayBar(
                novelTitle = novel?.title ?: stringResource(R.string.reader_title_default),
                chapterTitle = currentChapter?.title ?: "",
                surfaceColor = surfaceColor,
                textColor = textColor,
                isTablet = isTablet,
                isTwoColumnMode = isTwoColumnMode,
                isAutoScrolling = isAutoScrolling,
                isPagedMode = isPagedMode,
                onNavigateBack = onNavigateBack,
                onToggleTwoColumn = { isTwoColumnMode = !isTwoColumnMode },
                onShowBookmarks = { showBookmarksSheet = true },
                onToggleAutoScroll = { isAutoScrolling = !isAutoScrolling },
                onTogglePagedMode = { viewModel.togglePagedReadingMode() },
                showTranslateOption = !(novel?.isAiPolished == true),
                onTranslateAi = { showTranslateDialog = true },
                onPolishAi = { showPolishDialog = true },
                onOpenGlossary = { showGlossaryDialog = true },
                onShowToc = { showTocSheet = true },
                onShowSettings = { showSettingsSheet = true },
                modifier = Modifier.align(Alignment.TopCenter).zIndex(5f)
            )
        }

        if (showBookmarksSheet) {
            ReaderBookmarksSheet(
                bookmarks = bookmarks,
                surfaceColor = surfaceColor,
                textColor = textColor,
                onSelectBookmark = { bookmark ->
                    viewModel.jumpToBookmark(bookmark.chapterIndex, bookmark.scrollPosition)
                    showBookmarksSheet = false
                },
                onDeleteBookmark = { viewModel.deleteBookmark(it) },
                onDismiss = { showBookmarksSheet = false }
            )
        }

        if (showAddBookmarkDialog) {
            ReaderAddBookmarkDialog(
                snippet = bookmarkSnippetText,
                surfaceColor = surfaceColor,
                textColor = textColor,
                onConfirm = {
                    viewModel.addBookmark(bookmarkSnippetText, selectedParagraphIndex)
                    showAddBookmarkDialog = false
                },
                onDismiss = { showAddBookmarkDialog = false }
            )
        }

        if (showTocSheet) {
            ReaderTocSheet(
                chapters = chapters,
                currentChapterIndex = currentChapterIndex,
                surfaceColor = surfaceColor,
                textColor = textColor,
                onSelectChapter = { index -> viewModel.setChapterIndex(index); showTocSheet = false },
                onDismiss = { showTocSheet = false }
            )
        }

        if (showSettingsSheet) {
            ReaderDisplaySettingsSheet(
                surfaceColor = surfaceColor,
                textColor = textColor,
                fontSize = fontSize,
                lineHeight = lineHeight,
                themeMode = themeMode,
                isPagedMode = isPagedMode,
                onFontSizeChange = { viewModel.setFontSize(it) },
                onLineHeightChange = { viewModel.setLineHeight(it) },
                onThemeModeChange = { viewModel.setThemeMode(it) },
                onPagedModeChange = { viewModel.setPagedReadingMode(it) },
                onDismiss = { showSettingsSheet = false }
            )
        }

        ParagraphActionDialog(
            isOpen = showParagraphActionDialog,
            paragraphText = selectedParagraphText,
            paragraphIndex = selectedParagraphIndex,
            onAddBookmark = {
                bookmarkSnippetText = selectedParagraphText.take(100) + "..."
                showAddBookmarkDialog = true
            },
            onDismiss = { showParagraphActionDialog = false }
        )

        val currentNovel = novel
        val currentSourceOrdinal = remember(currentNovel?.originalUrl, currentChapterIndex, chapters.size) {
            viewModel.getCurrentSourceChapterOrdinal()
        }
        if (showTranslateDialog && currentNovel != null) {
            val detectedLang = remember(currentNovel.originalUrl, currentChapterIndex, paragraphs.size) {
                viewModel.detectActiveNovelLanguage()
            }
            TranslateNovelDialog(
                novel = currentNovel,
                totalChapters = maxOf(currentNovel.totalChapters, chapters.size),
                downloadedOriginalsCount = chapters.count { it.isDownloaded },
                initialLanguage = detectedLang,
                initialChapterIndex = currentSourceOrdinal,
                modelsState = localModelsState,
                onGoToModelSettings = {
                    showTranslateDialog = false
                    onNavigateToSettings()
                },
                onStartTranslation = { startIdx, endIdx, lang, skipExisting ->
                    viewModel.startTranslationFromReader(
                        startIndex = startIdx,
                        endIndex = endIdx,
                        language = lang,
                        skipAlreadyTranslated = skipExisting
                    )
                },
                onDismiss = { showTranslateDialog = false }
            )
        }

        if (showPolishDialog && currentNovel != null) {
            PolishNovelDialog(
                novel = currentNovel,
                totalChapters = maxOf(currentNovel.totalChapters, chapters.size),
                downloadedSourceCount = chapters.count { it.isDownloaded },
                initialChapterIndex = currentSourceOrdinal,
                modelsState = localModelsState,
                onGoToModelSettings = {
                    showPolishDialog = false
                    onNavigateToSettings()
                },
                onStartPolish = { startIdx, endIdx, skipExisting ->
                    viewModel.startPolishFromReader(
                        startIndex = startIdx,
                        endIndex = endIdx,
                        skipAlreadyPolished = skipExisting
                    )
                },
                onDismiss = { showPolishDialog = false }
            )
        }

        if (showGlossaryDialog && currentNovel != null) {
            val glossaryEntries by remember(currentNovel.originalUrl) {
                viewModel.getGlossaryForNovel(currentNovel)
            }.collectAsStateWithLifecycle(initialValue = emptyList())
            NovelGlossaryDialog(
                novelTitle = currentNovel.title,
                entries = glossaryEntries,
                isPolishedMode = currentNovel.isAiPolished,
                onAddOrUpdateEntry = { sourceTerm, targetTerm, isDoNotTranslate, note ->
                    viewModel.addOrUpdateGlossaryEntry(
                        novel = currentNovel,
                        sourceTerm = sourceTerm,
                        targetTerm = targetTerm,
                        isDoNotTranslate = isDoNotTranslate,
                        note = note
                    )
                },
                onToggleLock = { entry -> viewModel.toggleGlossaryLock(entry) },
                onDeleteEntry = { entryId -> viewModel.deleteGlossaryEntry(entryId) },
                onDismiss = { showGlossaryDialog = false }
            )
        }
    }
}

@Composable
private fun ChapterNavigationRow(
    currentChapterIndex: Int,
    totalChapters: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Button(
            modifier = Modifier.testTag("reader_prev_chapter_button"),
            onClick = onPrev,
            enabled = currentChapterIndex > 0
        ) { Text(stringResource(R.string.action_previous)) }

        Button(
            modifier = Modifier.testTag("reader_next_chapter_button"),
            onClick = onNext,
            enabled = currentChapterIndex < totalChapters - 1
        ) { Text(stringResource(R.string.action_next)) }
    }
}
