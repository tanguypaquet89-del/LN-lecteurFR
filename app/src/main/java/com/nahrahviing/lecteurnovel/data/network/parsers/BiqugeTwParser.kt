package com.nahrahviing.lecteurnovel.data.network.parsers

import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * Parseur dédié au site 笔趣阁TW (https://www.biquge.tw).
 *
 * Particularité :
 * - Protégé par un challenge Cloudflare Managed Challenge (`cf-mitigated: challenge`) :
 *   les requêtes s'appuient sur [ChineseSiteHelpers.fetchDocument] qui partage les cookies
 *   de la WebView et déclenche automatiquement [WebViewHtmlFetcher] en cas de 403/challenge.
 * - Prend en charge les variantes de routes Biquge (/book/{id}/, /{dir}_{id}/, /du/{dir}/{id}/, etc.),
 *   les sections "最新章节" suivies de la liste complète dans #list dl, et les chapitres paginés.
 */
class BiqugeTwParser : SiteParser {
    override val name = "笔趣阁TW"
    override val baseUrl = "https://www.biquge.tw"

    private val excludedPrefixRegex = Regex(
        """^/(?:sort|top|rank|fenlei|quanben|search|author|bookcase|case|login|register|category|class|list|user|wap|m/sort)(?:/|$)""",
        RegexOption.IGNORE_CASE
    )
    private val chapterUrlRegex = Regex(
        """/(?:(?:book|b|xs|read|novel|wapbook|chapter)/[^/]+|\d+_\d+|du/\d+/\d+|\d+)/\d+(?:_\d+)?\.html?$""",
        RegexOption.IGNORE_CASE
    )
    private val novelUrlRegex = Regex(
        """^/(?:(?:book|b|xs|info|bookinfo|wapbook|novel|chapter)/[a-z0-9_-]+(?:/(?:index\.html?|list-chapterAll(?:\.html?)?)?|\.html?)?|\d+_\d+(?:/(?:index\.html?)?)?|du/\d+/\d+/?|\d+(?:/(?:index\.html?)?|\.html?)?)$""",
        RegexOption.IGNORE_CASE
    )

    override fun canParse(url: String): Boolean {
        return url.lowercase().contains("biquge.tw")
    }

    override fun isNovelUrl(url: String): Boolean {
        if (!canParse(url)) return false
        val path = extractPath(url)
        if (path == "/" || path.equals("/index.html", ignoreCase = true) || path.equals("/index.htm", ignoreCase = true)) {
            return false
        }
        if (excludedPrefixRegex.containsMatchIn(path)) return false
        if (chapterUrlRegex.containsMatchIn(path)) return false
        return novelUrlRegex.containsMatchIn(path)
    }

    override suspend fun extractNovel(url: String, html: String?): NovelInfo? = withContext(Dispatchers.IO) {
        try {
            val cleanUrl = url.substringBefore('#')
            val origin = extractOrigin(cleanUrl)
            val doc = if (!html.isNullOrBlank() && !WebViewHtmlFetcher.looksLikeBotChallenge(html)) {
                Jsoup.parse(html, cleanUrl)
            } else {
                ChineseSiteHelpers.fetchDocument(cleanUrl, referer = origin)
            }

            val bookSlug = extractBookSlug(cleanUrl)
            var title = extractTitle(doc)
            var author = extractAuthor(doc)
            var coverUrl = extractCover(doc)
            var synopsis = extractSynopsis(doc)
            var genres = extractGenres(doc)

            var chapters = extractChapters(doc, bookSlug)

            val fullListUrl = findFullChapterListUrl(doc, cleanUrl)
            if (fullListUrl != null && !fullListUrl.equals(cleanUrl, ignoreCase = true)) {
                runCatching {
                    val allDoc = ChineseSiteHelpers.fetchDocument(fullListUrl, referer = cleanUrl)
                    val allChapters = extractChapters(allDoc, bookSlug)
                    if (allChapters.size > chapters.size) {
                        chapters = allChapters
                    }
                    if (title == "Roman 笔趣阁TW") title = extractTitle(allDoc)
                    if (author == "Auteur inconnu") author = extractAuthor(allDoc)
                    if (coverUrl.isBlank()) coverUrl = extractCover(allDoc)
                    if (synopsis.isBlank()) synopsis = extractSynopsis(allDoc)
                    if (genres.isEmpty()) genres = extractGenres(allDoc)
                }
            }

            if (chapters.isEmpty()) return@withContext null

            NovelInfo(
                title = title,
                author = author,
                coverUrl = coverUrl,
                synopsis = synopsis,
                genres = genres,
                chapters = chapters,
                originalUrl = cleanUrl
            )
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun fetchChapterContent(url: String, novelTitle: String): String = withContext(Dispatchers.IO) {
        try {
            val visited = mutableSetOf<String>()
            val combinedParts = mutableListOf<String>()
            var nextUrl: String? = url
            var pageCount = 0

            while (nextUrl != null && pageCount < 10 && visited.add(nextUrl)) {
                pageCount++
                val doc = ChineseSiteHelpers.fetchDocument(nextUrl, referer = extractOrigin(nextUrl))
                val chapterHeading = doc.select(".bookname h1, .readtitle, h1").firstOrNull()?.text()?.trim()

                val container = doc.select(
                    "#content, #chaptercontent, .readcontent, .readcotent, .content, #BookText, .showtxt, .chapter-content, #nr1, #nr"
                ).firstOrNull() ?: break

                val cloned = container.clone()
                cloned.select(
                    "script, style, ins, iframe, .ads, .ad, .bottem, .bottem1, .bottem2, .page_chapter, .read-nav, center"
                ).remove()
                cloned.select("a").remove()

                val cleaned = ChineseSiteHelpers.cleanChineseChapterText(
                    rawHtml = cloned.html(),
                    novelTitle = novelTitle,
                    chapterHeading = if (pageCount == 1) chapterHeading else null
                )
                if (cleaned.isNotBlank()) {
                    combinedParts.add(cleaned)
                }

                nextUrl = findNextChapterSubPage(doc, nextUrl)
            }

            combinedParts.joinToString("\n\n")
        } catch (e: Exception) {
            "Erreur lors de la récupération : ${e.message}"
        }
    }

    private fun extractPath(url: String): String {
        val noQuery = url.substringBefore('?').substringBefore('#')
        val withoutScheme = noQuery.substringAfter("://", noQuery)
        val slashIdx = withoutScheme.indexOf('/')
        return if (slashIdx >= 0) withoutScheme.substring(slashIdx) else "/"
    }

    private fun extractOrigin(url: String): String {
        val match = Regex("""^(https?://[^/]+)""", RegexOption.IGNORE_CASE).find(url)
        return match?.groupValues?.get(1) ?: baseUrl
    }

    private fun extractBookSlug(url: String): String? {
        val path = extractPath(url).trim('/')
        if (path.isBlank()) return null
        val parts = path.split('/').filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        return when {
            parts.size >= 3 && parts[0].equals("du", ignoreCase = true) -> "${parts[1]}/${parts[2].substringBefore('.')}"
            parts.size >= 2 && parts[0].lowercase() in setOf("book", "b", "xs", "info", "bookinfo", "wapbook", "novel", "chapter") ->
                parts[1].substringBefore('.')
            else -> parts[0].substringBefore('.')
        }
    }

    private fun extractTitle(doc: Document): String {
        doc.selectFirst("meta[property='og:novel:book_name']")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }

        val raw = doc.select("#info h1, .bookinfo h1, .book_info h1, .info h1, .cover h1, h1")
            .firstOrNull()?.text()?.trim()
            ?: doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
                ?.substringBefore("_")?.substringBefore("-")
                ?.trim()

        return raw?.takeIf { it.isNotBlank() } ?: "Roman 笔趣阁TW"
    }

    private fun extractAuthor(doc: Document): String {
        doc.selectFirst("meta[property='og:novel:author']")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }

        val authorRegex = Regex("""作[\s\u00A0]*者\s*[:：]?\s*(.+)""")
        doc.select("#info p, .bookinfo p, .book_info p, .info p, .author").forEach { el ->
            val text = el.text().replace('\u00A0', ' ').trim()
            val match = authorRegex.find(text)
            if (match != null) {
                val linkText = el.selectFirst("a")?.text()?.trim()
                if (!linkText.isNullOrBlank()) return linkText
                val extracted = match.groupValues[1].trim().substringBefore(" ")
                if (extracted.isNotBlank()) return extracted
            }
        }
        return "Auteur inconnu"
    }

    private fun extractCover(doc: Document): String {
        val img = doc.selectFirst("#fmimg img, .bookcover img, .bookimg img, .cover img, .pic img")
        val src = img?.absUrl("src")?.ifBlank { img.absUrl("data-src") }
            ?: img?.attr("src")?.ifBlank { img.attr("data-src") }
        if (!src.isNullOrBlank()) return src
        return doc.selectFirst("meta[property='og:image']")?.attr("content")?.trim() ?: ""
    }

    private fun extractSynopsis(doc: Document): String {
        val text = doc.select("#intro, .intro, .bookintro, .jj, .synopsis").firstOrNull()?.text()?.trim()
        if (!text.isNullOrBlank()) {
            return text.removePrefix("内容简介：").removePrefix("内容简介:").trim()
        }
        return doc.selectFirst("meta[property='og:description']")?.attr("content")?.trim() ?: ""
    }

    private fun extractGenres(doc: Document): List<String> {
        val genres = mutableListOf<String>()
        doc.selectFirst("meta[property='og:novel:category']")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { genres.add(it) }

        doc.select(".con_top a[href*='sort'], .con_top a[href*='fenlei'], .booktag a").forEach { el ->
            val g = el.text().trim()
            if (g.isNotBlank() && !g.contains("首页") && !genres.contains(g)) genres.add(g)
        }
        return genres
    }

    private fun findFullChapterListUrl(doc: Document, currentUrl: String): String? {
        val link = doc.select(
            "a[href*='list-chapterAll'], a[href*='/indexlist/'], a:contains(全部章节), a:contains(查看全部), a:contains(章节目录)"
        ).firstOrNull() ?: return null
        val abs = link.absUrl("href").ifBlank { link.attr("href") }
        return abs.takeIf { it.isNotBlank() && !it.equals(currentUrl, ignoreCase = true) }
    }

    private fun extractChapters(doc: Document, bookSlug: String?): List<Chapter> {
        val links = run {
            val allList = doc.select("#list-chapterAll dd a, #list-chapterAll li a, #list-chapterAll a")
            if (allList.isNotEmpty()) {
                allList
            } else {
                val afterLastDt = doc.select("#list dl dt:last-of-type ~ dd a, .listmain dl dt:last-of-type ~ dd a")
                if (afterLastDt.isNotEmpty()) {
                    afterLastDt
                } else {
                    doc.select("#list dd a, .listmain dd a, #chapterlist li a, .chapterlist dd a, .chapterlist li a, ul.chapter li a, .directoryArea p a")
                }
            }
        }

        val collected = collectChapters(links, bookSlug)
        if (collected.isNotEmpty()) return collected

        val fallbackLinks = doc.select("a[href]").filter { el ->
            val href = el.absUrl("href").ifBlank { el.attr("href") }
            val path = extractPath(href)
            chapterUrlRegex.containsMatchIn(path) && (bookSlug == null || path.contains("/$bookSlug/"))
        }
        return collectChapters(fallbackLinks, bookSlug)
    }

    private fun collectChapters(links: List<org.jsoup.nodes.Element>, bookSlug: String?): List<Chapter> {
        val chapters = mutableListOf<Chapter>()
        val seenUrls = HashSet<String>()
        for (el in links) {
            val chapUrl = el.absUrl("href").ifBlank { el.attr("href") }.trim()
            val chapTitle = el.text().trim().ifBlank { el.attr("title").trim() }
            if (chapUrl.isBlank() || chapTitle.isBlank()) continue
            if (chapUrl.startsWith("javascript:", ignoreCase = true) || chapUrl.endsWith("#")) continue

            val cleanPath = extractPath(chapUrl)
            if (bookSlug != null && !cleanPath.contains("/$bookSlug/")) {
                continue
            }
            if (novelUrlRegex.containsMatchIn(cleanPath) && !chapterUrlRegex.containsMatchIn(cleanPath)) continue

            if (seenUrls.add(chapUrl)) {
                chapters.add(Chapter(index = chapters.size + 1, title = chapTitle, url = chapUrl))
            }
        }
        return chapters
    }

    private fun findNextChapterSubPage(doc: Document, currentUrl: String): String? {
        val baseId = Regex("""/(\d+)(?:_\d+)?\.html?$""").find(currentUrl.substringBefore('?'))
            ?.groupValues?.get(1) ?: return null

        val nextLink = doc.select("a").firstOrNull { el ->
            val t = el.text().trim()
            (t.contains("下一页") || t.contains("下一頁")) && el.attr("href").contains("${baseId}_")
        } ?: return null

        val abs = nextLink.absUrl("href").ifBlank { nextLink.attr("href") }
        return abs.takeIf { it.isNotBlank() && it != currentUrl }
    }
}
