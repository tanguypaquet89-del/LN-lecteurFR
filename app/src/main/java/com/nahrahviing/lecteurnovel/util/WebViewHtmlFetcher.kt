package com.nahrahviing.lecteurnovel.util

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener

/**
 * Récupère le HTML rendu par une WebView Android (avec exécution JS et cookies Cloudflare/session)
 * lorsque le client HTTP direct (Jsoup) est bloqué par une protection anti-bot (403/503/JS challenge).
 *
 * Sans effet (retourne null) dans les tests unitaires JVM où [init] n'a pas été appelé.
 */
object WebViewHtmlFetcher {

    @Volatile
    private var appContext: Context? = null

    private val mutex = Mutex()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun looksLikeBotChallenge(html: String?): Boolean {
        if (html.isNullOrBlank()) return false
        val lower = html.lowercase()
        return lower.contains("<title>just a moment") ||
            lower.contains("cf-browser-verification") ||
            lower.contains("attention required! | cloudflare") ||
            lower.contains("_cf_chl_opt") ||
            lower.contains("enable javascript and cookies to continue") ||
            lower.contains("challenge-platform/h/") ||
            lower.contains("anubis_challenge") ||
            lower.contains("<title>403 access denied") ||
            (html.length < 8192 && (lower.contains("<title>access denied") || lower.contains("<title>403 forbidden")))
    }

    private fun isAllowedHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.trim().lowercase()
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetchHtml(url: String, timeoutMs: Long = 20000L): String? {
        val ctx = appContext ?: return null
        if (!isAllowedHttpUrl(url)) return null
        return mutex.withLock {
            withTimeoutOrNull(timeoutMs) {
                var webView: WebView? = null
                try {
                    val pageReady = CompletableDeferred<Unit>()
                    withContext(Dispatchers.Main) {
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)

                        val wv = WebView(ctx)
                        webView = wv
                        cm.setAcceptThirdPartyCookies(wv, true)
                        wv.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            javaScriptCanOpenWindowsAutomatically = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            allowContentAccess = false
                            allowFileAccess = false
                            userAgentString = NetworkUtils.DEFAULT_USER_AGENT
                        }
                        wv.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: android.webkit.WebResourceRequest?
                            ): Boolean {
                                val scheme = request?.url?.scheme?.lowercase()
                                return scheme != "https" && scheme != "http"
                            }

                            override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                                if (!pageReady.isCompleted) {
                                    pageReady.complete(Unit)
                                }
                            }
                        }
                        wv.loadUrl(url)
                    }

                    pageReady.await()

                    // Laisser un court délai au JS / éventuelle redirection Cloudflare pour se résoudre
                    var bestHtml: String? = null
                    val maxPolls = 9
                    for (attempt in 0 until maxPolls) {
                        delay(if (attempt == 0) 400L else 1200L)
                        val html = readHtmlFromWebView(webView)
                        if (!html.isNullOrBlank()) {
                            bestHtml = html
                            if (!looksLikeBotChallenge(html)) {
                                break
                            }
                        }
                    }

                    runCatching { CookieManager.getInstance().flush() }
                    bestHtml
                } catch (_: Exception) {
                    null
                } finally {
                    withContext(Dispatchers.Main) {
                        webView?.apply {
                            stopLoading()
                            webViewClient = WebViewClient()
                            removeAllViews()
                            destroy()
                        }
                    }
                }
            }
        }
    }

    data class ResolvedEpubTarget(
        val epubUrl: String,
        val refererUrl: String,
        val requestHeaders: Map<String, String> = emptyMap()
    )

    fun isLikelyEpubAssetUrl(url: String, pageUrl: String = ""): Boolean {
        val lower = url.lowercase()
        if (lower.startsWith("data:") || lower.startsWith("blob:") || lower.startsWith("javascript:")) return false
        val path = lower.substringBefore('?').substringBefore('#')
        // Ignorer les ressources statiques classiques (js, css, fonts, images)
        if (path.endsWith(".js") || path.endsWith(".css") || path.endsWith(".woff2") ||
            path.endsWith(".woff") || path.endsWith(".ttf") || path.endsWith(".png") ||
            path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".webp") ||
            path.endsWith(".svg") || path.endsWith(".ico") || path.endsWith(".json")
        ) {
            return false
        }
        if (path.endsWith(".epub")) {
            // Exclure la page HTML elle-même sur Cyrisia (/read/Series/Vol.epub)
            if (lower.contains("cyrisia.com/read/")) return false
            return true
        }
        if (lower.contains("/bibi-bookshelf/") && lower.contains(".epub")) return true
        if (lower.contains(".epub?") || lower.contains(".epub&") || lower.contains("%2eepub")) {
            if (lower.contains("cyrisia.com/read/")) return false
            return true
        }
        // Endpoints API / CDN signés typiques pour Ranobe / epub.js
        val pageLower = pageUrl.lowercase()
        if (pageLower.contains("ranobe.app") || lower.contains("ranobe.app")) {
            if (lower.contains("/api/") && (
                    lower.contains("epub") ||
                        lower.contains("download") ||
                        lower.contains("/file")
                    ) && !lower.contains("/api/auth")
            ) {
                return true
            }
            if ((lower.contains("r2.cloudflarestorage.com") ||
                    lower.contains("amazonaws.com") ||
                    lower.contains("backblazeb2.com") ||
                    lower.contains("cdn.") ||
                    lower.contains("storage.")) &&
                !path.endsWith(".html")
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Charge une page de lecture `epub.js` (ex. `staging.ranobe.app/reader/26670` ou
     * `cyrisia.com/read/...epub`) dans une WebView hors-écran partageant les cookies de session
     * de l'utilisateur afin d'intercepter l'URL réseau réelle du fichier `.epub` (y compris
     * les URL signées R2/S3 ou API authentifiées).
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun resolveEpubUrl(pageUrl: String, timeoutMs: Long = 25_000L): ResolvedEpubTarget? {
        val ctx = appContext ?: return null
        if (!isAllowedHttpUrl(pageUrl)) return null
        return mutex.withLock {
            withTimeoutOrNull(timeoutMs) {
                var webView: WebView? = null
                try {
                    val foundTarget = CompletableDeferred<ResolvedEpubTarget>()
                    withContext(Dispatchers.Main) {
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)

                        val wv = WebView(ctx)
                        webView = wv
                        cm.setAcceptThirdPartyCookies(wv, true)
                        wv.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            javaScriptCanOpenWindowsAutomatically = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            allowContentAccess = false
                            allowFileAccess = false
                            userAgentString = NetworkUtils.DEFAULT_USER_AGENT
                        }
                        wv.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: android.webkit.WebResourceRequest?
                            ): Boolean {
                                val scheme = request?.url?.scheme?.lowercase()
                                return scheme != "https" && scheme != "http"
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: android.webkit.WebResourceRequest?
                            ): android.webkit.WebResourceResponse? {
                                val reqUrl = request?.url?.toString()
                                if (!reqUrl.isNullOrBlank() &&
                                    !foundTarget.isCompleted &&
                                    isAllowedHttpUrl(reqUrl) &&
                                    isLikelyEpubAssetUrl(reqUrl, pageUrl)
                                ) {
                                    val headers = request.requestHeaders?.toMap() ?: emptyMap()
                                    foundTarget.complete(
                                        ResolvedEpubTarget(
                                            epubUrl = reqUrl,
                                            refererUrl = pageUrl,
                                            requestHeaders = headers
                                        )
                                    )
                                }
                                return super.shouldInterceptRequest(view, request)
                            }
                        }
                        wv.loadUrl(pageUrl)
                    }

                    val resolved = foundTarget.await()
                    runCatching { CookieManager.getInstance().flush() }
                    resolved
                } catch (_: Exception) {
                    null
                } finally {
                    withContext(Dispatchers.Main) {
                        webView?.apply {
                            stopLoading()
                            webViewClient = WebViewClient()
                            removeAllViews()
                            destroy()
                        }
                    }
                }
            }
        }
    }

    private suspend fun readHtmlFromWebView(webView: WebView?): String? {
        val wv = webView ?: return null
        val deferred = CompletableDeferred<String?>()
        withContext(Dispatchers.Main) {
            wv.evaluateJavascript("document.documentElement ? document.documentElement.outerHTML : ''") { raw ->
                val decoded = if (!raw.isNullOrBlank() && raw != "null") {
                    runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
                } else {
                    null
                }
                deferred.complete(decoded)
            }
        }
        return deferred.await()
    }
}
