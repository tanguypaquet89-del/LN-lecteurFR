package com.nahrahviing.lecteurnovel.data.network.parsers.dynamic

import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.data.network.parsers.SiteParser
import com.nahrahviing.lecteurnovel.data.util.NovelContentCleaner
import com.nahrahviing.lecteurnovel.util.NetworkUtils
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

class DynamicNovelParser(
    val config: DynamicParserConfig
) : SiteParser {

    companion object {
        internal val BLOCKED_CUSTOM_HEADERS = setOf(
            "host", "cookie", "authorization", "proxy-authorization", "content-length", "transfer-encoding"
        )

        internal fun filterSafeHeaders(headers: Map<String, String>): Map<String, String> {
            return headers.filterKeys { key ->
                val clean = key.trim().lowercase()
                clean.isNotEmpty() && clean !in BLOCKED_CUSTOM_HEADERS && !clean.contains('\r') && !clean.contains('\n')
            }.filterValues { value ->
                !value.contains('\r') && !value.contains('\n')
            }
        }

        /**
         * Découpe une liste de sélecteurs CSS séparés par des virgules de premier niveau
         * (en ignorant les virgules à l'intérieur des parenthèses, crochets ou guillemets).
         */
        internal fun splitTopLevelSelectors(selector: String): List<String> {
            val result = mutableListOf<String>()
            val current = StringBuilder()
            var parenDepth = 0
            var bracketDepth = 0
            var quoteChar: Char? = null

            for (ch in selector) {
                when {
                    quoteChar != null -> {
                        current.append(ch)
                        if (ch == quoteChar) quoteChar = null
                    }
                    ch == '\'' || ch == '"' -> {
                        quoteChar = ch
                        current.append(ch)
                    }
                    ch == '(' -> {
                        parenDepth++
                        current.append(ch)
                    }
                    ch == ')' -> {
                        if (parenDepth > 0) parenDepth--
                        current.append(ch)
                    }
                    ch == '[' -> {
                        bracketDepth++
                        current.append(ch)
                    }
                    ch == ']' -> {
                        if (bracketDepth > 0) bracketDepth--
                        current.append(ch)
                    }
                    ch == ',' && parenDepth == 0 && bracketDepth == 0 -> {
                        val s = current.toString().trim()
                        if (s.isNotEmpty()) result.add(s)
                        current.setLength(0)
                    }
                    else -> current.append(ch)
                }
            }
            val last = current.toString().trim()
            if (last.isNotEmpty()) result.add(last)
            return result
        }

        /**
         * Évalue les sélecteurs séparés par virgule par ordre de priorité :
         * retourne les éléments du premier sélecteur qui produit au moins un texte non vide.
         */
        internal fun selectFirstMatchingElements(doc: Document, selectorList: String): List<org.jsoup.nodes.Element> {
            val candidates = splitTopLevelSelectors(selectorList)
            for (candidate in candidates) {
                val matched = runCatching { doc.select(candidate) }.getOrNull() ?: continue
                if (matched.any { it.text().trim().isNotBlank() }) {
                    return matched
                }
            }
            return emptyList()
        }
    }

    private val compiledExcludePatterns: List<Pair<String, Regex?>> = config.novelUrlExcludePatterns.map { pattern ->
        val regex = if (DynamicParserManager.isSafeRegexPattern(pattern)) {
            runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()
        } else null
        pattern.lowercase() to regex
    }

    private val compiledNovelPatterns: List<Pair<String, Regex?>> = config.novelUrlPatterns.map { pattern ->
        val regex = if (DynamicParserManager.isSafeRegexPattern(pattern)) {
            runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()
        } else null
        pattern.lowercase() to regex
    }

    override val name: String get() = config.name
    override val baseUrl: String get() = config.baseUrl

    override fun canParse(url: String): Boolean {
        val lower = url.lowercase()
        return config.urlPatterns.any { lower.contains(it.lowercase()) }
    }

    override fun isNovelUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (!canParse(lower)) return false

        // Vérifier les exclusions
        for ((literal, regex) in compiledExcludePatterns) {
            if (regex != null) {
                if (regex.containsMatchIn(lower)) return false
            } else if (lower.contains(literal)) {
                return false
            }
        }

        // Si des patterns spécifiques sont définis, vérifier correspondance
        if (compiledNovelPatterns.isNotEmpty()) {
            return compiledNovelPatterns.any { (literal, regex) ->
                (regex != null && regex.containsMatchIn(lower)) || lower.contains(literal)
            }
        }

        return true
    }

    private suspend fun fetchDocument(url: String): Document {
        val effectiveUserAgent = config.userAgent.trim().ifBlank { NetworkUtils.DEFAULT_USER_AGENT }
        val directDoc = runCatching {
            val conn = Jsoup.connect(url)
                .userAgent(effectiveUserAgent)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .timeout(15000)
            filterSafeHeaders(config.headers).forEach { (k, v) -> conn.header(k, v) }
            NetworkUtils.getCookiesForUrl(url)?.let { conn.header("Cookie", it) }
            conn.get()
        }.getOrNull()

        if (directDoc != null && !WebViewHtmlFetcher.looksLikeBotChallenge(directDoc.outerHtml())) {
            return directDoc
        }

        val webViewHtml = WebViewHtmlFetcher.fetchHtml(url)
        if (!webViewHtml.isNullOrBlank() && !WebViewHtmlFetcher.looksLikeBotChallenge(webViewHtml)) {
            return Jsoup.parse(webViewHtml, url)
        }

        return directDoc ?: throw IllegalStateException("Impossible de charger $url")
    }

    override suspend fun extractNovel(url: String, html: String?): NovelInfo? = withContext(Dispatchers.IO) {
        try {
            val doc = if (html != null && html.isNotBlank() && !WebViewHtmlFetcher.looksLikeBotChallenge(html)) {
                Jsoup.parse(html, url)
            } else {
                fetchDocument(url)
            }

            // Titre
            val title = doc.select(config.titleSelector).firstOrNull()?.text()?.trim()
                ?: doc.select("meta[property='og:title']").firstOrNull()?.attr("content")?.trim()
                ?: "Roman sans titre"

            // Auteur
            var author = config.authorDefault
            config.authorSelector?.let { sel ->
                doc.select(sel).firstOrNull()?.let { el ->
                    val authorText = el.text().trim()
                    if (authorText.isNotBlank()) author = authorText
                }
            }

            // Couverture
            var coverUrl = ""
            config.coverSelector?.let { sel ->
                doc.select(sel).firstOrNull()?.let { el ->
                    val src = el.absUrl(config.coverAttr).ifBlank { el.attr(config.coverAttr) }
                    coverUrl = if (src.isNotBlank()) src else {
                        el.absUrl(config.coverFallbackAttr).ifBlank { el.attr(config.coverFallbackAttr) }
                    }
                }
            }
            if (coverUrl.isBlank()) {
                coverUrl = doc.select("meta[property='og:image']").firstOrNull()?.attr("content") ?: ""
            }

            // Synopsis (priorité par groupe de sélecteurs pour éviter les doublons parent/enfant)
            var synopsis = ""
            config.synopsisSelector?.let { sel ->
                val synopsisElements = selectFirstMatchingElements(doc, sel)
                if (synopsisElements.isNotEmpty()) {
                    synopsis = synopsisElements.map { it.text().trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString("\n\n")
                        .trim()
                }
            }
            if (synopsis.isBlank()) {
                synopsis = doc.select("meta[name='description']").firstOrNull()?.attr("content") ?: ""
            }

            // Genres
            val genres = mutableListOf<String>()
            config.genresSelector?.let { sel ->
                doc.select(sel).forEach { el ->
                    val g = el.text().trim()
                    if (g.isNotBlank() && !genres.contains(g)) genres.add(g)
                }
            }

            // Chapitres
            val chapters = mutableListOf<Chapter>()
            val chapterElements = doc.select(config.chapterListSelector)

            chapterElements.forEach { el ->
                val chapUrl = el.absUrl(config.chapterUrlAttr).ifBlank { el.attr(config.chapterUrlAttr) }
                val chapTitle = config.chapterTitleSelector?.let { sel ->
                    el.select(sel).firstOrNull()?.text()?.trim()
                } ?: el.text().trim().ifBlank {
                    el.attr(config.chapterTitleAttr).trim()
                }

                if (chapUrl.isNotBlank() && chapTitle.isNotBlank() && !chapters.any { it.url == chapUrl }) {
                    chapters.add(Chapter(index = 0, title = chapTitle, url = chapUrl))
                }
            }

            if (config.chaptersReverse) {
                chapters.reverse()
            }

            val indexedChapters = chapters.mapIndexed { idx, chap -> chap.copy(index = idx + 1) }

            if (indexedChapters.isNotEmpty()) {
                return@withContext NovelInfo(title, author, coverUrl, synopsis, genres, indexedChapters, url)
            }

            null
        } catch (_: Exception) {
            null
        }
    }

    internal fun extractChapterTextFromDocument(doc: Document, novelTitle: String): String {
        val workingDoc = doc.clone()
        // Supprimer les éléments indésirables (pubs, scripts, styles)
        for (removeSel in config.contentRemoveSelectors) {
            runCatching { workingDoc.select(removeSel).remove() }
        }

        val paragraphs = selectFirstMatchingElements(workingDoc, config.contentSelector)
        val contentBuilder = StringBuilder()
        for (p in paragraphs) {
            val text = p.text().trim()
            if (text.isNotBlank()) {
                contentBuilder.append(text).append("\n\n")
            }
        }

        val raw = contentBuilder.toString()
        return if (config.contentCleanTitle) {
            NovelContentCleaner.cleanToPlainText(raw, novelTitle)
        } else {
            raw.trim()
        }
    }

    override suspend fun fetchChapterContent(url: String, novelTitle: String): String = withContext(Dispatchers.IO) {
        try {
            val doc = fetchDocument(url)
            var cleaned = extractChapterTextFromDocument(doc, novelTitle)

            // Repli WebView pour les sites SPA (ex: WuxiaWorld) dont le contenu est hydraté en JS
            if (cleaned.isBlank()) {
                val webViewHtml = WebViewHtmlFetcher.fetchHtml(url)
                if (!webViewHtml.isNullOrBlank() && !WebViewHtmlFetcher.looksLikeBotChallenge(webViewHtml)) {
                    cleaned = extractChapterTextFromDocument(Jsoup.parse(webViewHtml, url), novelTitle)
                }
            }
            cleaned
        } catch (e: Exception) {
            "Erreur lors de la récupération du chapitre: ${e.localizedMessage}"
        }
    }
}
