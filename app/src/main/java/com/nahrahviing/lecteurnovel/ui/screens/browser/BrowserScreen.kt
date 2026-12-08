package com.nahrahviing.lecteurnovel.ui.screens.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nahrahviing.lecteurnovel.data.epub.EpubSiteDetector
import com.nahrahviing.lecteurnovel.data.network.parsers.ParserManager
import com.nahrahviing.lecteurnovel.data.search.SupportedPlatforms
import com.nahrahviing.lecteurnovel.ui.components.DownloadQueueDialog
import com.nahrahviing.lecteurnovel.ui.viewmodel.BrowserViewModel
import com.nahrahviing.lecteurnovel.util.AppPreferences
import com.nahrahviing.lecteurnovel.util.DownloadStatus
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import java.io.ByteArrayInputStream

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    onNavigateToLibrary: () -> Unit,
    onOpenReader: (String, Int) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val systemInDark = isSystemInDarkTheme()
    val prefs = remember { AppPreferences(context) }
    var readerThemeMode by remember { mutableStateOf(prefs.readerThemeMode) }
    DisposableEffect(context) {
        val sp = context.getSharedPreferences("chireads_app_prefs", android.content.Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "reader_theme_mode") {
                readerThemeMode = prefs.readerThemeMode
            }
        }
        sp.registerOnSharedPreferenceChangeListener(listener)
        onDispose { sp.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val isDarkOrAmoled = remember(systemInDark, readerThemeMode) {
        readerThemeMode == "DARK" || readerThemeMode == "OLED" || readerThemeMode == "MIDNIGHT" ||
            (readerThemeMode == "SYSTEM" && systemInDark)
    }

    var webViewInstance by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf(SupportedPlatforms.list.first().homeUrl) }
    var inputUrl by remember { mutableStateOf(currentUrl) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var showDownloadSheet by remember { mutableStateOf(false) }
    var showEpubImportDialog by remember { mutableStateOf(false) }
    var showQueueDialog by remember { mutableStateOf(false) }
    var lastBackPressTime by remember { mutableLongStateOf(0L) }

    val detectedNovel by viewModel.detectedNovel.collectAsStateWithLifecycle()
    val detectedEpubCollection by viewModel.detectedEpubCollection.collectAsStateWithLifecycle()
    val pendingDirectEpub by viewModel.pendingDirectEpub.collectAsStateWithLifecycle()
    val isDownloading by viewModel.isDownloading.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()
    val downloadStatus by viewModel.downloadStatus.collectAsStateWithLifecycle()
    val debugMessage by viewModel.debugMessage.collectAsStateWithLifecycle()
    val activeDownloadsCount by viewModel.activeDownloadsCount.collectAsStateWithLifecycle()
    val queueTasks by viewModel.queueTasks.collectAsStateWithLifecycle()
    val downloadToastMessage by viewModel.downloadToastMessage.collectAsStateWithLifecycle()

    DisposableEffect(Unit) {
        onDispose {
            webViewInstance?.apply {
                stopLoading()
                webChromeClient = null
                webViewClient = WebViewClient()
                clearHistory()
                removeAllViews()
                destroy()
            }
            webViewInstance = null
        }
    }

    BackHandler(enabled = true) {
        when {
            showDownloadSheet -> showDownloadSheet = false
            showEpubImportDialog -> showEpubImportDialog = false
            pendingDirectEpub != null -> viewModel.dismissPendingDirectEpub()
            showQueueDialog -> showQueueDialog = false
            webViewInstance?.canGoBack() == true -> {
                webViewInstance?.goBack()
                canGoBack = webViewInstance?.canGoBack() ?: false
                canGoForward = webViewInstance?.canGoForward() ?: false
            }
            canGoBack -> webViewInstance?.goBack()
            else -> {
                val currentTime = System.currentTimeMillis()
                if (currentTime - lastBackPressTime < 2000L) {
                    (context as? Activity)?.finish()
                } else {
                    lastBackPressTime = currentTime
                    Toast.makeText(context, "Appuyez à nouveau pour quitter", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    LaunchedEffect(downloadToastMessage) {
        downloadToastMessage?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            viewModel.clearDownloadToastMessage()
        }
    }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surface)
                    .statusBarsPadding()
            ) {
                if (debugMessage.isNotEmpty()) {
                    Text(
                        text = debugMessage,
                        color = if (debugMessage.startsWith("✓")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        modifier = Modifier.testTag("browser_back_button"),
                        onClick = { webViewInstance?.goBack() },
                        enabled = canGoBack
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Précédent")
                    }

                    IconButton(
                        modifier = Modifier.testTag("browser_forward_button"),
                        onClick = { webViewInstance?.goForward() },
                        enabled = canGoForward
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Suivant")
                    }

                    IconButton(
                        modifier = Modifier.testTag("browser_refresh_button"),
                        onClick = { webViewInstance?.reload() }
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Actualiser")
                    }

                    OutlinedTextField(
                        value = inputUrl,
                        onValueChange = { inputUrl = it },
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .testTag("browser_url_input"),
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp),
                        textStyle = MaterialTheme.typography.bodySmall,
                        trailingIcon = {
                            IconButton(
                                modifier = Modifier.testTag("browser_go_button"),
                                onClick = {
                                    var target = inputUrl.trim()
                                    if (!target.startsWith("http://") && !target.startsWith("https://")) {
                                        target = "https://$target"
                                    }
                                    inputUrl = target
                                    webViewInstance?.loadUrl(target)
                                }
                            ) {
                                Icon(Icons.Default.Home, contentDescription = "Aller", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    )

                    IconButton(
                        modifier = Modifier.testTag("browser_queue_button"),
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
                                tint = if (activeDownloadsCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SupportedPlatforms.list.forEach { platform ->
                        val platformHost = platform.homeUrl
                            .removePrefix("https://")
                            .removePrefix("http://")
                            .substringBefore("/")
                            .removePrefix("www.")
                        val lowerCurrent = currentUrl.lowercase()
                        val isSelected = lowerCurrent.contains(platform.id.lowercase()) ||
                            lowerCurrent.contains(platformHost.lowercase())

                        FilterChip(
                            modifier = Modifier.testTag("browser_platform_${platform.id}"),
                            selected = isSelected,
                            onClick = {
                                inputUrl = platform.homeUrl
                                webViewInstance?.loadUrl(platform.homeUrl)
                            },
                            label = {
                                Text(
                                    platform.name,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 12.sp
                                )
                            },
                            leadingIcon = { Text(platform.flag, fontSize = 13.sp) }
                        )
                    }
                }
            }
        },
        bottomBar = {
            if (detectedNovel != null) {
                val novel = detectedNovel!!
                val activeNovelTask = remember(queueTasks, novel.originalUrl) {
                    queueTasks.find {
                        it.novelUrl == novel.originalUrl &&
                            (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED)
                    }
                }
                DetectedNovelBottomBar(
                    novel = novel,
                    activeNovelTask = activeNovelTask,
                    onAddToLibrary = {
                        viewModel.addNovelToLibrary(novel) {
                            Toast.makeText(context, "✓ « ${novel.title} » ajouté à la bibliothèque !", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onOpenReader = { onOpenReader(novel.originalUrl, 0) },
                    onShowDownloadSheet = { showDownloadSheet = true }
                )
            } else if (detectedEpubCollection != null) {
                val collection = detectedEpubCollection!!
                val activeEpubTask = remember(queueTasks, collection.sourceUrl) {
                    queueTasks.find {
                        it.novelUrl == collection.sourceUrl &&
                            (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED)
                    }
                }
                DetectedEpubBottomBar(
                    collection = collection,
                    activeTask = activeEpubTask,
                    onShowImportDialog = { showEpubImportDialog = true }
                )
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(this, true)

                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        settings.allowContentAccess = false
                        settings.allowFileAccess = false
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.userAgentString = com.nahrahviing.lecteurnovel.util.NetworkUtils.DEFAULT_USER_AGENT

                        val darkCssJs = if (isDarkOrAmoled) DARK_MODE_CSS_JS else ""

                        fun triggerDomInspection(targetView: WebView?, targetUrl: String) {
                            if (!ParserManager.isNovelPage(targetUrl) && !EpubSiteDetector.shouldInspectPage(targetUrl)) {
                                return
                            }
                            fun extractDomHtml(v: WebView?, u: String) {
                                v?.evaluateJavascript("document.documentElement ? document.documentElement.outerHTML : ''") { raw ->
                                    if (!raw.isNullOrBlank() && raw != "null") {
                                        val decoded = runCatching {
                                            org.json.JSONTokener(raw).nextValue() as? String
                                        }.getOrNull()
                                        if (!decoded.isNullOrBlank()) {
                                            viewModel.onHtmlLoaded(u, decoded)
                                        }
                                    }
                                }
                            }
                            extractDomHtml(targetView, targetUrl)
                            // Re-vérifier après 1.5s et 3.5s pour le rendu asynchrone (h5ai, Next.js Ranobe, Cloudflare/Anubis)
                            listOf(1500L, 3500L).forEach { delayMs ->
                                targetView?.postDelayed({
                                    if (targetView.url == targetUrl &&
                                        viewModel.detectedNovel.value?.originalUrl != targetUrl &&
                                        viewModel.detectedEpubCollection.value == null
                                    ) {
                                        extractDomHtml(targetView, targetUrl)
                                    }
                                }, delayMs)
                            }
                        }

                        // Intercepter tout téléchargement direct de fichier .epub depuis la WebView
                        setDownloadListener { downloadUrl, _, contentDisposition, mimeType, _ ->
                            val isEpubDownload = EpubSiteDetector.isDirectEpubUrl(downloadUrl) ||
                                mimeType.equals("application/epub+zip", ignoreCase = true) ||
                                contentDisposition.contains(".epub", ignoreCase = true)
                            if (isEpubDownload) {
                                val guessedName = runCatching {
                                    URLUtil.guessFileName(downloadUrl, contentDisposition, mimeType)
                                }.getOrNull()
                                post {
                                    viewModel.onDirectEpubLinkClicked(
                                        epubUrl = downloadUrl,
                                        refererUrl = currentUrl,
                                        suggestedFileName = guessedName
                                    )
                                }
                            }
                        }

                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val reqUrl = request?.url?.toString() ?: return null
                                val lower = reqUrl.lowercase()
                                if (BLOCKED_TRACKERS.any { lower.contains(it) }) {
                                    return WebResourceResponse(
                                        "text/javascript",
                                        "UTF-8",
                                        200,
                                        "OK",
                                        emptyMap(),
                                        ByteArrayInputStream(ByteArray(0))
                                    )
                                }
                                // Détection passive de l'URL EPUB chargée par epub.js (Ranobe / Cyrisia)
                                val activePage = currentUrl
                                if (WebViewHtmlFetcher.isLikelyEpubAssetUrl(reqUrl, activePage)) {
                                    view?.post {
                                        viewModel.onEpubAssetSniffed(activePage, reqUrl)
                                    }
                                }
                                return super.shouldInterceptRequest(view, request)
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val target = request?.url?.toString() ?: return true
                                val scheme = request.url?.scheme?.lowercase() ?: return true
                                if (scheme != "http" && scheme != "https") return true

                                // Intercepter un clic direct sur un fichier .epub (ex: server.elscione.com)
                                if (EpubSiteDetector.isDirectEpubUrl(target)) {
                                    view?.post {
                                        viewModel.onDirectEpubLinkClicked(
                                            epubUrl = target,
                                            refererUrl = currentUrl
                                        )
                                    }
                                    return true
                                }
                                return false
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                if (darkCssJs.isNotBlank() && !isNativeDarkSite(url)) {
                                    view?.evaluateJavascript(darkCssJs, null)
                                }
                                url?.let {
                                    currentUrl = it
                                    inputUrl = it
                                    viewModel.setBrowserUrl(it)
                                    canGoBack = view?.canGoBack() ?: false
                                    canGoForward = view?.canGoForward() ?: false
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (darkCssJs.isNotBlank() && !isNativeDarkSite(url)) {
                                    view?.evaluateJavascript(darkCssJs, null)
                                }
                                runCatching { CookieManager.getInstance().flush() }
                                url?.let {
                                    currentUrl = it
                                    inputUrl = it
                                    canGoBack = view?.canGoBack() ?: false
                                    canGoForward = view?.canGoForward() ?: false
                                    viewModel.setBrowserUrl(it)
                                    triggerDomInspection(view, it)
                                }
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                if (darkCssJs.isNotBlank() && !isNativeDarkSite(url)) {
                                    view?.evaluateJavascript(darkCssJs, null)
                                }
                                url?.let {
                                    currentUrl = it
                                    inputUrl = it
                                    viewModel.setBrowserUrl(it)
                                    canGoBack = view?.canGoBack() ?: false
                                    canGoForward = view?.canGoForward() ?: false
                                    triggerDomInspection(view, it)
                                }
                            }
                        }

                        loadUrl(SupportedPlatforms.list.first().homeUrl)
                        webViewInstance = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            if (isDownloading) {
                BrowserDownloadProgressCard(
                    downloadStatus = downloadStatus,
                    downloadProgress = downloadProgress,
                    activeDownloadsCount = activeDownloadsCount,
                    onOpenQueue = { showQueueDialog = true },
                    onCancelDownload = { viewModel.cancelCurrentDownload() },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }

        if (showDownloadSheet && detectedNovel != null) {
            val novel = detectedNovel!!
            DownloadDialog(
                novel = novel,
                onDismiss = { showDownloadSheet = false },
                onDownload = { format, exportMode, start, end ->
                    showDownloadSheet = false
                    viewModel.downloadNovelAdvanced(novel, format, exportMode, start, end)
                },
                onRelaunch = { format, exportMode, start, end ->
                    showDownloadSheet = false
                    viewModel.relaunchNovelDownload(novel, format, exportMode, start, end)
                },
                onAddToLibraryWithoutDownload = {
                    showDownloadSheet = false
                    viewModel.addNovelToLibrary(novel) {
                        Toast.makeText(
                            context,
                            "✓ « ${novel.title} » ajouté à la bibliothèque (Streaming direct) !",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        }

        val activeEpubDialogCollection = pendingDirectEpub ?: if (showEpubImportDialog) detectedEpubCollection else null
        if (activeEpubDialogCollection != null) {
            EpubImportDialog(
                collection = activeEpubDialogCollection,
                onDismiss = {
                    showEpubImportDialog = false
                    viewModel.dismissPendingDirectEpub()
                },
                onConfirmImport = { selectedVolumes, grouping ->
                    showEpubImportDialog = false
                    viewModel.importEpubVolumes(activeEpubDialogCollection, selectedVolumes, grouping)
                }
            )
        }

        if (showQueueDialog) {
            DownloadQueueDialog(onDismiss = { showQueueDialog = false })
        }
    }
}

private val BLOCKED_TRACKERS = listOf(
    "googlesyndication.com",
    "adsbygoogle",
    "adservice.google",
    "pagead2",
    "analytics.ahrefs.com",
    "googletagmanager.com/gtag/js"
)

private fun isNativeDarkSite(targetUrl: String?): Boolean {
    if (targetUrl == null) return false
    val lower = targetUrl.lowercase()
    return lower.contains("novelfrance.fr") ||
        lower.contains("purrfiction.io") ||
        lower.contains("cyrisia.com") ||
        lower.contains("ranobe.app")
}

private val DARK_MODE_CSS_JS = """
    (function() {
        var existingStyle = document.getElementById('night-mode-css');
        if (!existingStyle) {
            var style = document.createElement('style');
            style.id = 'night-mode-css';
            style.type = 'text/css';
            style.innerHTML = `
                html, body { background-color: #121212 !important; color: #E0E0E0 !important; }
                p, article, section { color: #CCCCCC !important; }
                h1, h2, h3, h4, h5, h6 { color: #FFFFFF !important; }
                a, a:visited { color: #8AB4F8 !important; }
                img, picture, video { opacity: 0.88 !important; filter: brightness(0.9) contrast(1.05) !important; }
            `;
            (document.head || document.documentElement).appendChild(style);
        }
    })();
""".trimIndent()
