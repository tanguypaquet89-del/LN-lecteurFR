package com.nahrahviing.lecteurnovel.ui.screens.library

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nahrahviing.lecteurnovel.R
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.data.translation.LocalAiTaskMode
import com.nahrahviing.lecteurnovel.data.translation.SourceLanguage
import com.nahrahviing.lecteurnovel.ui.components.DownloadQueueDialog
import com.nahrahviing.lecteurnovel.ui.components.ExportNovelDialog
import com.nahrahviing.lecteurnovel.ui.components.NovelGlossaryDialog
import com.nahrahviing.lecteurnovel.ui.components.PolishNovelDialog
import com.nahrahviing.lecteurnovel.ui.components.TranslateNovelDialog
import com.nahrahviing.lecteurnovel.ui.viewmodel.LibrarySection
import com.nahrahviing.lecteurnovel.ui.viewmodel.LibrarySortType
import com.nahrahviing.lecteurnovel.ui.viewmodel.LibraryViewModel
import com.nahrahviing.lecteurnovel.ui.viewmodel.ReadingStatusFilter
import com.nahrahviing.lecteurnovel.util.DownloadStatus
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onNavigateToBrowser: () -> Unit,
    onOpenReader: (SavedNovelEntity) -> Unit,
    onNavigateToSettings: () -> Unit = {}
) {
    val savedNovels by viewModel.savedNovels.collectAsStateWithLifecycle()
    val selectedSection by viewModel.selectedSection.collectAsStateWithLifecycle()
    val localModelsState by viewModel.localModelsState.collectAsStateWithLifecycle()
    val activeTranslation by viewModel.activeTranslation.collectAsStateWithLifecycle()
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    val customCategories by viewModel.customCategories.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val sortType by viewModel.sortType.collectAsStateWithLifecycle()
    val sortAscending by viewModel.sortAscending.collectAsStateWithLifecycle()
    val statusFilter by viewModel.statusFilter.collectAsStateWithLifecycle()
    val queueTasks by viewModel.queueTasks.collectAsStateWithLifecycle()
    val activeDownloadsCount by viewModel.activeDownloadsCount.collectAsStateWithLifecycle()
    val downloadedCounts by viewModel.downloadedCounts.collectAsStateWithLifecycle()
    val isListView by viewModel.isListView.collectAsStateWithLifecycle()
    val isImportingLocalEpub by viewModel.isImportingLocalEpub.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var pendingLocalEpubUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val epubFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (uris.size == 1) {
            viewModel.importLocalEpubUris(
                uris = uris,
                grouping = com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping.SEPARATE_NOVEL_PER_VOLUME
            ) { msg ->
                coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
            }
        } else {
            pendingLocalEpubUris = uris
        }
    }

    var isSearchActive by remember { mutableStateOf(false) }
    var showQueueDialog by remember { mutableStateOf(false) }
    var showSortSheet by remember { mutableStateOf(false) }
    var showAddCategoryDialog by remember { mutableStateOf(false) }
    var categoryToDelete by remember { mutableStateOf<String?>(null) }
    var novelToEditCategory by remember { mutableStateOf<SavedNovelEntity?>(null) }
    var novelToExport by remember { mutableStateOf<SavedNovelEntity?>(null) }
    var novelToDeleteFiles by remember { mutableStateOf<SavedNovelEntity?>(null) }
    var novelToDeleteAll by remember { mutableStateOf<SavedNovelEntity?>(null) }
    var novelToTranslate by remember { mutableStateOf<SavedNovelEntity?>(null) }
    var novelToPolish by remember { mutableStateOf<SavedNovelEntity?>(null) }
    var detectedLangForDialog by remember { mutableStateOf(SourceLanguage.EN) }
    var novelForGlossary by remember { mutableStateOf<SavedNovelEntity?>(null) }

    val originalNovels = remember(savedNovels) { savedNovels.filter { !it.isAiDerived } }
    val aiTranslatedNovels = remember(savedNovels) { savedNovels.filter { it.isAiTranslated } }
    val aiPolishedNovels = remember(savedNovels) { savedNovels.filter { it.isAiPolished } }
    val sectionNovels = remember(selectedSection, originalNovels, aiTranslatedNovels, aiPolishedNovels) {
        when (selectedSection) {
            LibrarySection.ORIGINALS -> originalNovels
            LibrarySection.AI_TRANSLATED -> aiTranslatedNovels
            LibrarySection.AI_POLISHED -> aiPolishedNovels
        }
    }

    val allCategories = remember(sectionNovels, customCategories) {
        val novelCategories = sectionNovels.map { it.category }.filter { it.isNotBlank() && it != "Tous" }
        (listOf("Tous") + customCategories + novelCategories).distinct()
    }

    val filteredNovels = remember(sectionNovels, selectedCategory, searchQuery, sortType, sortAscending, statusFilter) {
        var list = sectionNovels
        if (searchQuery.isNotBlank()) {
            val q = searchQuery.trim().lowercase(Locale.getDefault())
            list = list.filter {
                it.title.lowercase(Locale.getDefault()).contains(q) ||
                    it.author.lowercase(Locale.getDefault()).contains(q) ||
                    it.genres.lowercase(Locale.getDefault()).contains(q)
            }
        }
        if (selectedCategory != "Tous") {
            list = list.filter { it.category.equals(selectedCategory, ignoreCase = true) }
        }
        list = when (statusFilter) {
            ReadingStatusFilter.ALL -> list
            ReadingStatusFilter.IN_PROGRESS -> list.filter { it.lastReadChapterIndex > 0 && it.lastReadChapterIndex < it.totalChapters - 1 }
            ReadingStatusFilter.UNREAD -> list.filter { it.lastReadChapterIndex == 0 }
            ReadingStatusFilter.COMPLETED -> list.filter { it.totalChapters > 0 && it.lastReadChapterIndex >= it.totalChapters - 1 }
            ReadingStatusFilter.FAVORITES -> list.filter { it.isFavorite }
        }
        when (sortType) {
            LibrarySortType.LAST_READ -> if (sortAscending) list.sortedBy { it.lastReadAt } else list.sortedByDescending { it.lastReadAt }
            LibrarySortType.DATE_ADDED -> if (sortAscending) list.sortedBy { it.addedAt } else list.sortedByDescending { it.addedAt }
            LibrarySortType.ALPHABETICAL -> if (sortAscending) list.sortedBy { it.title.lowercase(Locale.getDefault()) } else list.sortedByDescending { it.title.lowercase(Locale.getDefault()) }
            LibrarySortType.TOTAL_CHAPTERS -> if (sortAscending) list.sortedBy { it.totalChapters } else list.sortedByDescending { it.totalChapters }
        }
    }

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f Mo", bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> String.format(Locale.US, "%.1f Ko", bytes / 1024.0)
        else -> "$bytes octets"
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
                if (isSearchActive) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { isSearchActive = false; viewModel.setSearchQuery("") }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Fermer recherche")
                        }
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { viewModel.setSearchQuery(it) },
                            placeholder = { Text(stringResource(R.string.library_search_placeholder)) },
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp)
                                .testTag("library_search_input"),
                            singleLine = true,
                            shape = RoundedCornerShape(24.dp),
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { viewModel.setSearchQuery("") }) {
                                        Icon(Icons.Default.Close, contentDescription = "Effacer")
                                    }
                                }
                            }
                        )
                    }
                } else {
                    TopAppBar(
                        title = {
                            Column {
                                Text(
                                    stringResource(R.string.library_title),
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.titleLarge
                                )
                                Text(
                                    "${filteredNovels.size} roman(s)" +
                                        if (filteredNovels.size != sectionNovels.size) " sur ${sectionNovels.size}" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        actions = {
                            IconButton(
                                modifier = Modifier.testTag("library_import_epub_button"),
                                enabled = !isImportingLocalEpub,
                                onClick = {
                                    epubFilePickerLauncher.launch(
                                        arrayOf("application/epub+zip", "application/octet-stream")
                                    )
                                }
                            ) {
                                if (isImportingLocalEpub) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(Icons.Default.UploadFile, contentDescription = "Importer un EPUB local")
                                }
                            }
                            IconButton(
                                modifier = Modifier.testTag("library_search_button"),
                                onClick = { isSearchActive = true }
                            ) {
                                Icon(Icons.Default.Search, contentDescription = "Rechercher")
                            }
                            IconButton(
                                modifier = Modifier.testTag("library_view_mode_button"),
                                onClick = { viewModel.toggleListView() }
                            ) {
                                Icon(
                                    imageVector = if (isListView) Icons.Default.GridView else Icons.Default.ViewAgenda,
                                    contentDescription = if (isListView) "Vue grille" else "Vue liste"
                                )
                            }
                            IconButton(
                                modifier = Modifier.testTag("library_sort_button"),
                                onClick = { showSortSheet = true }
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Trier et filtrer")
                            }
                            IconButton(
                                modifier = Modifier.testTag("library_queue_button"),
                                onClick = { showQueueDialog = true }
                            ) {
                                BadgedBox(
                                    badge = {
                                        if (activeDownloadsCount > 0) {
                                            Badge { Text("$activeDownloadsCount") }
                                        }
                                    }
                                ) {
                                    Icon(
                                        Icons.Default.CloudDownload,
                                        contentDescription = "File de téléchargement",
                                        tint = if (activeDownloadsCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
                    )
                }

                // Sélecteur de section : Originaux / Traduits par IA / Lissés par IA
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    val sections = LibrarySection.entries
                    sections.forEachIndexed { idx, section ->
                        val count = when (section) {
                            LibrarySection.ORIGINALS -> originalNovels.size
                            LibrarySection.AI_TRANSLATED -> aiTranslatedNovels.size
                            LibrarySection.AI_POLISHED -> aiPolishedNovels.size
                        }
                        val labelText = when (section) {
                            LibrarySection.ORIGINALS -> "${stringResource(R.string.library_tab_originals)} ($count)"
                            LibrarySection.AI_TRANSLATED -> "${stringResource(R.string.library_tab_ai_translated)} ($count)"
                            LibrarySection.AI_POLISHED -> "${stringResource(R.string.library_tab_ai_polished)} ($count)"
                        }
                        val tabIcon = when (section) {
                            LibrarySection.ORIGINALS -> Icons.AutoMirrored.Filled.MenuBook
                            LibrarySection.AI_TRANSLATED -> Icons.Default.Translate
                            LibrarySection.AI_POLISHED -> Icons.Default.AutoFixHigh
                        }
                        val tabTag = when (section) {
                            LibrarySection.ORIGINALS -> "library_tab_originals"
                            LibrarySection.AI_TRANSLATED -> "library_tab_ai_translated"
                            LibrarySection.AI_POLISHED -> "library_tab_ai_polished"
                        }
                        SegmentedButton(
                            selected = selectedSection == section,
                            onClick = { viewModel.setSelectedSection(section) },
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = sections.size),
                            modifier = Modifier.testTag(tabTag),
                            icon = {
                                Icon(
                                    imageVector = tabIcon,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        ) {
                            Text(labelText, maxLines = 1, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                // Bannière de progression en direct (Traduction locale IA ou Lissage FR IA)
                activeTranslation?.let { tx ->
                    val isPolishTask = tx.mode == LocalAiTaskMode.POLISH_FR_ONLY
                    Surface(
                        color = when {
                            tx.errorMessage != null -> MaterialTheme.colorScheme.errorContainer
                            isPolishTask -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.88f)
                            else -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f)
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .testTag("library_active_translation_banner")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = when {
                                            tx.errorMessage != null -> Icons.Default.ErrorOutline
                                            isPolishTask -> Icons.Default.AutoFixHigh
                                            else -> Icons.Default.Translate
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "${tx.novelTitle} — ${tx.passLabel}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                                if (tx.isRunning) {
                                    TextButton(
                                        onClick = { viewModel.cancelActiveTranslation() },
                                        enabled = !tx.isStopping,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("library_cancel_translation_button")
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (tx.isStopping) R.string.ai_action_stopping else R.string.ai_action_stop
                                            ),
                                            fontSize = 12.sp
                                        )
                                    }
                                } else {
                                    IconButton(
                                        onClick = { viewModel.dismissTranslationError() },
                                        modifier = Modifier.testTag("library_dismiss_translation_error_button")
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = stringResource(R.string.action_close),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                            if (tx.detailText.isNotBlank()) {
                                Text(
                                    text = tx.detailText,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2
                                )
                            }
                            if (tx.isRunning) {
                                LinearProgressIndicator(
                                    progress = { tx.progressRatio.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().height(4.dp)
                                )
                            }
                        }
                    }
                }

                if (sectionNovels.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        allCategories.forEach { category ->
                            val isSelected = category == selectedCategory
                            FilterChip(
                                selected = isSelected,
                                onClick = { viewModel.setSelectedCategory(category) },
                                label = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            category,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                            fontSize = 12.sp
                                        )
                                        if (category != "Tous" && customCategories.contains(category)) {
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = "Supprimer la catégorie",
                                                modifier = Modifier
                                                    .size(14.dp)
                                                    .clickable { categoryToDelete = category }
                                            )
                                        }
                                    }
                                },
                                leadingIcon = if (isSelected) {
                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                } else null
                            )
                        }

                        AssistChip(
                            onClick = { showAddCategoryDialog = true },
                            label = { Text("+ Nouvelle", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                            leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ReadingStatusFilter.entries.forEach { filter ->
                            val isSelected = statusFilter == filter
                            FilterChip(
                                selected = isSelected,
                                onClick = { viewModel.setStatusFilter(filter) },
                                label = { Text(filter.label, fontSize = 11.sp) },
                                leadingIcon = {
                                    val icon = when (filter) {
                                        ReadingStatusFilter.ALL -> Icons.Default.AllInclusive
                                        ReadingStatusFilter.IN_PROGRESS -> Icons.AutoMirrored.Filled.MenuBook
                                        ReadingStatusFilter.UNREAD -> Icons.Default.BookmarkBorder
                                        ReadingStatusFilter.COMPLETED -> Icons.Default.CheckCircle
                                        ReadingStatusFilter.FAVORITES -> Icons.Default.Favorite
                                    }
                                    Icon(
                                        icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(13.dp),
                                        tint = if (filter == ReadingStatusFilter.FAVORITES && isSelected) MaterialTheme.colorScheme.error else LocalContentColor.current
                                    )
                                }
                            )
                        }

                        AssistChip(
                            onClick = { showSortSheet = true },
                            label = {
                                Text(
                                    "${sortType.label} ${if (sortAscending) "↑" else "↓"}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            },
                            leadingIcon = {
                                Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, modifier = Modifier.size(13.dp))
                            }
                        )
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(top = 2.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )
                }
            }
        }
    ) { paddingValues ->
        if (sectionNovels.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                if (selectedSection == LibrarySection.AI_TRANSLATED) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        Icon(
                            Icons.Default.Translate,
                            contentDescription = null,
                            modifier = Modifier.size(68.dp),
                            tint = MaterialTheme.colorScheme.tertiary
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            stringResource(R.string.library_ai_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.library_ai_empty_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        FilledTonalButton(
                            modifier = Modifier.testTag("library_ai_go_originals_button"),
                            onClick = { viewModel.setSelectedSection(LibrarySection.ORIGINALS) }
                        ) {
                            Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.library_go_to_originals))
                        }
                    }
                } else if (selectedSection == LibrarySection.AI_POLISHED) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        Icon(
                            Icons.Default.AutoFixHigh,
                            contentDescription = null,
                            modifier = Modifier.size(68.dp),
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            stringResource(R.string.library_polished_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.library_polished_empty_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        FilledTonalButton(
                            modifier = Modifier.testTag("library_polished_go_originals_button"),
                            onClick = { viewModel.setSelectedSection(LibrarySection.ORIGINALS) }
                        ) {
                            Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.library_go_to_originals))
                        }
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(68.dp), tint = MaterialTheme.colorScheme.outline)
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(stringResource(R.string.library_empty_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "Parcourez vos sites favoris dans le navigateur pour ajouter des romans ou les télécharger hors-ligne.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Button(
                            modifier = Modifier.testTag("library_open_browser_button"),
                            onClick = onNavigateToBrowser
                        ) {
                            Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.library_open_browser))
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        FilledTonalButton(
                            modifier = Modifier.testTag("library_empty_import_epub_button"),
                            enabled = !isImportingLocalEpub,
                            onClick = {
                                epubFilePickerLauncher.launch(
                                    arrayOf("application/epub+zip", "application/octet-stream")
                                )
                            }
                        ) {
                            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Importer un fichier EPUB")
                        }
                    }
                }
            }
        } else if (filteredNovels.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    Icon(Icons.Default.FilterAltOff, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.outline)
                    Spacer(modifier = Modifier.height(14.dp))
                    Text("Aucun roman ne correspond à vos filtres", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Essayez de modifier votre recherche ou de réinitialiser les filtres.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    OutlinedButton(onClick = {
                        viewModel.setSearchQuery("")
                        viewModel.setSelectedCategory("Tous")
                        viewModel.setStatusFilter(ReadingStatusFilter.ALL)
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Réinitialiser les filtres")
                    }
                }
            }
        } else {
            val showContinueBanner = searchQuery.isBlank() && selectedCategory == "Tous" && statusFilter == ReadingStatusFilter.ALL
            val lastReadNovel = remember(sectionNovels) {
                sectionNovels.maxByOrNull { it.lastReadAt }
            }

            BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
                val isTablet = maxWidth >= 720.dp
                val is14InchTablet = maxWidth >= 1100.dp
                val minCellSize = when {
                    is14InchTablet -> 210.dp
                    isTablet -> 180.dp
                    else -> 150.dp
                }
                val paddingHorizontal = when {
                    is14InchTablet -> 32.dp
                    isTablet -> 24.dp
                    else -> 16.dp
                }
                val spacing = if (is14InchTablet) 20.dp else 14.dp

                if (isListView) {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = paddingHorizontal, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (showContinueBanner && lastReadNovel != null) {
                            item(key = "continue_reading_banner") {
                                ContinueReadingBanner(
                                    novel = lastReadNovel,
                                    downloadedCount = downloadedCounts[lastReadNovel.originalUrl] ?: 0,
                                    onClick = { onOpenReader(lastReadNovel) }
                                )
                            }
                        }
                        items(filteredNovels, key = { it.originalUrl }) { novel ->
                            val activeTask = remember(queueTasks, novel.originalUrl) {
                                queueTasks.find {
                                    it.novelUrl == novel.originalUrl &&
                                        (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED)
                                }
                            }
                            NovelListRow(
                                novel = novel,
                                downloadedCount = downloadedCounts[novel.originalUrl] ?: 0,
                                activeTask = activeTask,
                                onClick = { onOpenReader(novel) },
                                onFavoriteToggle = { viewModel.toggleFavorite(novel) },
                                onChangeCategory = { novelToEditCategory = novel },
                                onExport = { novelToExport = novel },
                                onDeleteFilesOnly = { novelToDeleteFiles = novel },
                                onDeleteNovelAndFiles = { novelToDeleteAll = novel },
                                onRedownload = { viewModel.redownloadNovel(novel) },
                                onTranslateAi = {
                                    coroutineScope.launch {
                                        detectedLangForDialog = viewModel.detectNovelSourceLanguage(novel)
                                        novelToTranslate = novel
                                    }
                                },
                                onPolishAi = { novelToPolish = novel },
                                onOpenGlossary = { novelForGlossary = novel }
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = minCellSize),
                        contentPadding = PaddingValues(horizontal = paddingHorizontal, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(spacing),
                        horizontalArrangement = Arrangement.spacedBy(spacing),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (showContinueBanner && lastReadNovel != null) {
                            item(key = "continue_reading_banner", span = { GridItemSpan(maxLineSpan) }) {
                                ContinueReadingBanner(
                                    novel = lastReadNovel,
                                    downloadedCount = downloadedCounts[lastReadNovel.originalUrl] ?: 0,
                                    onClick = { onOpenReader(lastReadNovel) }
                                )
                            }
                        }
                        items(filteredNovels, key = { it.originalUrl }) { novel ->
                            val activeTask = remember(queueTasks, novel.originalUrl) {
                                queueTasks.find {
                                    it.novelUrl == novel.originalUrl &&
                                        (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED)
                                }
                            }
                            NovelCard(
                                novel = novel,
                                downloadedCount = downloadedCounts[novel.originalUrl] ?: 0,
                                activeTask = activeTask,
                                onClick = { onOpenReader(novel) },
                                onFavoriteToggle = { viewModel.toggleFavorite(novel) },
                                onChangeCategory = { novelToEditCategory = novel },
                                onExport = { novelToExport = novel },
                                onDeleteFilesOnly = { novelToDeleteFiles = novel },
                                onDeleteNovelAndFiles = { novelToDeleteAll = novel },
                                onRedownload = { viewModel.redownloadNovel(novel) },
                                onTranslateAi = {
                                    coroutineScope.launch {
                                        detectedLangForDialog = viewModel.detectNovelSourceLanguage(novel)
                                        novelToTranslate = novel
                                    }
                                },
                                onPolishAi = { novelToPolish = novel },
                                onOpenGlossary = { novelForGlossary = novel }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddCategoryDialog) {
        AddCategoryDialog(
            onDismiss = { showAddCategoryDialog = false },
            onCreate = { name -> viewModel.addCustomCategory(name); showAddCategoryDialog = false }
        )
    }

    categoryToDelete?.let { cat ->
        AlertDialog(
            onDismissRequest = { categoryToDelete = null },
            icon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Supprimer la catégorie « $cat » ?") },
            text = { Text("Cette catégorie sera retirée de vos filtres.") },
            confirmButton = {
                Button(
                    onClick = { viewModel.removeCustomCategory(cat); categoryToDelete = null },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { categoryToDelete = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    novelToEditCategory?.let { novel ->
        EditNovelCategoryDialog(
            novel = novel,
            allCategories = allCategories,
            onDismiss = { novelToEditCategory = null },
            onSave = { finalCat, isCustom ->
                viewModel.updateNovelCategory(novel, finalCat)
                if (isCustom) viewModel.addCustomCategory(finalCat)
                coroutineScope.launch { snackbarHostState.showSnackbar("✓ Catégorie mise à jour : $finalCat") }
                novelToEditCategory = null
            }
        )
    }

    if (showQueueDialog) {
        DownloadQueueDialog(onDismiss = { showQueueDialog = false })
    }

    if (showSortSheet) {
        LibrarySortBottomSheet(
            sortType = sortType,
            sortAscending = sortAscending,
            onToggleDirection = { viewModel.toggleSortDirection() },
            onSelectSort = { viewModel.setSortType(it); showSortSheet = false },
            onDismiss = { showSortSheet = false }
        )
    }

    novelToExport?.let { novel ->
        ExportNovelDialog(
            novel = novel,
            repository = viewModel.repository,
            onDismiss = { novelToExport = null },
            onMessage = { msg -> coroutineScope.launch { snackbarHostState.showSnackbar(msg) } }
        )
    }

    novelToDeleteFiles?.let { novel ->
        DeleteFilesConfirmDialog(
            novel = novel,
            onDismiss = { novelToDeleteFiles = null },
            onConfirm = {
                novelToDeleteFiles = null
                viewModel.deleteOnlyNovelFiles(novel) { freed ->
                    coroutineScope.launch { snackbarHostState.showSnackbar("✓ Fichiers supprimés (${formatBytes(freed)} libérés)") }
                }
            }
        )
    }

    novelToDeleteAll?.let { novel ->
        DeleteNovelConfirmDialog(
            novel = novel,
            onDismiss = { novelToDeleteAll = null },
            onConfirm = {
                novelToDeleteAll = null
                viewModel.deleteNovelAndFiles(novel) { freed ->
                    coroutineScope.launch { snackbarHostState.showSnackbar("✓ Roman et fichiers supprimés (${formatBytes(freed)} libérés)") }
                }
            }
        )
    }

    novelToTranslate?.let { novel ->
        val sourceUrl = novel.sourceNovelUrl ?: SavedNovelEntity.extractSourceUrl(novel.originalUrl)
        val originalDownloadedCount = downloadedCounts[sourceUrl] ?: 0
        TranslateNovelDialog(
            novel = novel,
            totalChapters = novel.totalChapters,
            downloadedOriginalsCount = originalDownloadedCount,
            initialLanguage = detectedLangForDialog,
            modelsState = localModelsState,
            onGoToModelSettings = onNavigateToSettings,
            onStartTranslation = { startIdx, endIdx, lang, skipExisting ->
                viewModel.startNovelTranslation(novel, startIdx, endIdx, lang, skipExisting)
                coroutineScope.launch {
                    snackbarHostState.showSnackbar(
                        "Traduction locale lancée (${lang.code} → FR). Les chapitres apparaîtront dans « Traduits »."
                    )
                }
            },
            onDismiss = { novelToTranslate = null }
        )
    }

    novelToPolish?.let { novel ->
        val sourceUrl = if (novel.isAiPolished) {
            novel.sourceNovelUrl ?: novel.originalUrl.removePrefix(SavedNovelEntity.AI_POLISHED_URL_PREFIX)
        } else {
            novel.originalUrl
        }
        val sourceDownloadedCount = downloadedCounts[sourceUrl] ?: 0
        PolishNovelDialog(
            novel = novel,
            totalChapters = novel.totalChapters,
            downloadedSourceCount = sourceDownloadedCount,
            modelsState = localModelsState,
            onGoToModelSettings = onNavigateToSettings,
            onStartPolish = { startIdx, endIdx, skipExisting ->
                viewModel.startNovelPolish(novel, startIdx, endIdx, skipExisting)
                coroutineScope.launch {
                    snackbarHostState.showSnackbar(
                        "Lissage local lancé (LFM2.5). Les chapitres apparaîtront dans « Lissés »."
                    )
                }
            },
            onDismiss = { novelToPolish = null }
        )
    }

    novelForGlossary?.let { novel ->
        val glossaryFlow = remember(novel.originalUrl) { viewModel.getGlossaryForNovel(novel) }
        val glossaryEntries by glossaryFlow.collectAsStateWithLifecycle(initialValue = emptyList())
        NovelGlossaryDialog(
            novelTitle = novel.title,
            entries = glossaryEntries,
            isPolishedMode = novel.isAiPolished,
            onAddOrUpdateEntry = { src, tgt, dnt, note ->
                viewModel.addOrUpdateGlossaryEntry(novel, src, tgt, dnt, note)
            },
            onToggleLock = { viewModel.toggleGlossaryLock(it) },
            onDeleteEntry = { viewModel.deleteGlossaryEntry(it) },
            onDismiss = { novelForGlossary = null }
        )
    }

    if (pendingLocalEpubUris.isNotEmpty()) {
        val count = pendingLocalEpubUris.size
        AlertDialog(
            onDismissRequest = { pendingLocalEpubUris = emptyList() },
            icon = { Icon(Icons.AutoMirrored.Filled.LibraryBooks, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("Importer $count fichiers EPUB") },
            text = {
                Text("Souhaitez-vous regrouper ces $count volumes dans un seul roman ou créer un roman séparé pour chaque fichier ?")
            },
            confirmButton = {
                Button(
                    onClick = {
                        val uris = pendingLocalEpubUris
                        pendingLocalEpubUris = emptyList()
                        viewModel.importLocalEpubUris(
                            uris = uris,
                            grouping = com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping.MERGE_INTO_ONE_NOVEL
                        ) { msg ->
                            coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                        }
                    }
                ) {
                    Text("Regrouper en 1 série")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            val uris = pendingLocalEpubUris
                            pendingLocalEpubUris = emptyList()
                            viewModel.importLocalEpubUris(
                                uris = uris,
                                grouping = com.nahrahviing.lecteurnovel.data.epub.EpubImportGrouping.SEPARATE_NOVEL_PER_VOLUME
                            ) { msg ->
                                coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                            }
                        }
                    ) {
                        Text("Séparés")
                    }
                    TextButton(onClick = { pendingLocalEpubUris = emptyList() }) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            }
        )
    }
}
