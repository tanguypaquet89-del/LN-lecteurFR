package com.nahrahviing.lecteurnovel.data.network.parsers

import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.data.util.NovelContentCleaner
import com.nahrahviing.lecteurnovel.util.NetworkUtils
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * Parseur dédié à Royal Road (https://www.royalroad.com).
 *
 * Prend en charge :
 * - L'extraction complète de la table des matières via `window.chapters = [...]`
 *   (évite la troncature à 40 chapitres de la table DataTables `#chapters tbody`)
 * - La suppression des paragraphes anti-scraping masqués via CSS (`display: none`) dans `<style>`
 * - La préservation des tableaux / encadrés LitRPG dans `.chapter-inner`
 * - Le repli automatique WebView en cas de challenge Cloudflare (HTTP 403)
 */
class RoyalRoadParser : SiteParser {
    override val name = "Royal Road"
    override val baseUrl = "https://www.royalroad.com"

    companion object {
        private val NOVEL_PATH_REGEX = Regex("""^/fiction/\d+(?:/[^/?#]+)?/?$""", RegexOption.IGNORE_CASE)
        private val WINDOW_CHAPTERS_REGEX = Regex("""window\.chapters\s*=\s*(\[[\s\S]*?\])\s*;""")
        private val HIDDEN_STYLE_RULE_REGEX = Regex(
            """([^\{\}]+)\{[^\}]*display\s*:\s*none\b[^\}]*\}""",
            RegexOption.IGNORE_CASE
        )

        private fun extractPath(url: String): String {
            val noQuery = url.substringBefore('?').substringBefore('#')
            val withoutScheme = noQuery.substringAfter("://", noQuery)
            val slashIdx = withoutScheme.indexOf('/')
            return if (slashIdx >= 0) withoutScheme.substring(slashIdx) else "/"
        }

        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun extractChaptersFromWindowScript(html: String, origin: String = "https://www.royalroad.com"): List<Chapter> {
            val match = WINDOW_CHAPTERS_REGEX.find(html) ?: return emptyList()
            val arrayStr = match.groupValues[1]
            val arr = runCatching { json.parseToJsonElement(arrayStr) as? JsonArray }.getOrNull() ?: return emptyList()
            val chapters = mutableListOf<Chapter>()
            val seen = HashSet<String>()

            for (elem in arr) {
                val obj = elem as? JsonObject ?: continue
                val rawUrl = (obj["url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (rawUrl.isBlank() || title.isBlank()) continue

                val fullUrl = when {
                    rawUrl.startsWith("http://", ignoreCase = true) || rawUrl.startsWith("https://", ignoreCase = true) -> rawUrl
                    rawUrl.startsWith("/") -> "${origin.trimEnd('/')}$rawUrl"
                    else -> "${origin.trimEnd('/')}/$rawUrl"
                }
                if (seen.add(fullUrl)) {
                    chapters.add(Chapter(index = chapters.size + 1, title = title, url = fullUrl))
                }
            }
            return chapters
        }

        internal fun extractHiddenCssSelectors(doc: Document): List<String> {
            val selectors = mutableListOf<String>()
            for (styleEl in doc.select("style")) {
                val css = styleEl.data()
                if (!css.contains("none", ignoreCase = true)) continue
                HIDDEN_STYLE_RULE_REGEX.findAll(css).forEach { m ->
                    val rawSelectorList = m.groupValues[1]
                    rawSelectorList.split(',').forEach { part ->
                        val sel = part.trim()
                        if (sel.isNotBlank() && !sel.startsWith("@") && !sel.contains(':')) {
                            selectors.add(sel)
                        }
                    }
                }
            }
            return selectors.distinct()
        }

        internal fun extractCleanChapterFromDoc(doc: Document, novelTitle: String): String {
            val container = doc.selectFirst(".chapter-inner, .chapter-content") ?: return ""
            val cloned = container.clone()

            // Retirer les pièges anti-vol injectés avec `display: none` dans les balises <style>
            for (hiddenSelector in extractHiddenCssSelectors(doc)) {
                runCatching { cloned.select(hiddenSelector).remove() }
            }
            // Retirer les éléments masqués inline et les notes/publicités
            cloned.select("[style*='display:none'], [style*='display: none'], [style*='visibility:hidden'], [style*='visibility: hidden']").remove()
            cloned.select(".author-note-portlet, .portlet-footer, .adsbygoogle, script, style, iframe").remove()

            return NovelContentCleaner.cleanToPlainText(cloned.html(), novelTitle)
        }
    }

    override fun canParse(url: String): Boolean {
        return url.lowercase().contains("royalroad.com")
    }

    override fun isNovelUrl(url: String): Boolean {
        if (!canParse(url)) return false
        val path = extractPath(url)
        if (path.contains("/chapter/", ignoreCase = true)) return false
        return NOVEL_PATH_REGEX.containsMatchIn(path)
    }

    private suspend fun fetchDoc(url: String): Document {
        val directDoc = runCatching {
            val conn = Jsoup.connect(url)
                .userAgent(NetworkUtils.DEFAULT_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .timeout(15000)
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
            val doc = if (!html.isNullOrBlank() && !WebViewHtmlFetcher.looksLikeBotChallenge(html)) {
                Jsoup.parse(html, url)
            } else {
                fetchDoc(url)
            }
            parseNovelDocument(doc, url)
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseNovelDocument(doc: Document, url: String): NovelInfo? {
        val title = doc.selectFirst(".fic-header h1, h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
            ?: "Roman Royal Road"

        val author = doc.selectFirst(".fic-header h4 a, h4 span a, .author a")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "Auteur Royal Road"

        val coverUrl = doc.selectFirst(".fic-header img.thumbnail, .cover-art-container img, img.thumbnail")
            ?.let { it.absUrl("src").ifBlank { it.attr("src") } }
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property='og:image']")?.attr("content")?.trim()
            ?: ""

        // Éviter la duplication entre .description .hidden-content et .description
        val synopsis = doc.selectFirst(".description .hidden-content")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst(".description")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[name='description']")?.attr("content")?.trim()
            ?: ""

        val genres = doc.select(".tags a, a.fiction-tag, a.label")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        // 1. Extraction complète depuis `window.chapters = [...]` (tous les chapitres au-delà des 40 affichés)
        var chapters = extractChaptersFromWindowScript(doc.html(), baseUrl)

        // 2. Repli DOM sur le tableau `#chapters`
        if (chapters.isEmpty()) {
            val seen = HashSet<String>()
            val domChapters = mutableListOf<Chapter>()
            doc.select("#chapters tbody tr a[href*='/chapter/']").forEach { a ->
                val chapUrl = a.absUrl("href").ifBlank { a.attr("href") }.trim()
                val chapTitle = a.text().trim()
                if (chapUrl.isNotBlank() && chapTitle.isNotBlank() && seen.add(chapUrl)) {
                    domChapters.add(Chapter(index = domChapters.size + 1, title = chapTitle, url = chapUrl))
                }
            }
            chapters = domChapters
        }

        if (chapters.isEmpty()) return null
        return NovelInfo(title, author, coverUrl, synopsis, genres, chapters, url)
    }

    override suspend fun fetchChapterContent(url: String, novelTitle: String): String = withContext(Dispatchers.IO) {
        try {
            val doc = fetchDoc(url)
            extractCleanChapterFromDoc(doc, novelTitle)
        } catch (e: Exception) {
            "Erreur lors de la récupération : ${e.message}"
        }
    }
}
