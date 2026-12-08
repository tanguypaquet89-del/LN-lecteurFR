package com.nahrahviing.lecteurnovel.data.network.parsers

import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * Parseur dédié au site UU看书 (https://uukanshu.cc).
 *
 * Prend en charge :
 * - Les fiches romans (/book/{id}/, /b/{id}/, /book/{id}.html)
 * - L'extraction des métadonnées (.bookinfo, .booktag, .bookintro, .bookcover, og:novel:*)
 * - La table des matières complète (#list-chapterAll, #list, .chapterlist)
 * - Le contenu des chapitres (.readcotent, .readcontent, #content) et sous-pages éventuelles
 */
class UukanshuParser : SiteParser {
    override val name = "UU看书"
    override val baseUrl = "https://uukanshu.cc"

    private val novelUrlRegex = Regex(
        """/(?:book|b)/(\d+)(?:/(?:index\.html|list-chapterAll(?:\.html)?)?|\.html)?$""",
        RegexOption.IGNORE_CASE
    )
    private val chapterUrlRegex = Regex(
        """/(?:book|b)/\d+/\d+(?:_\d+)?(?:\.html?|/)?$""",
        RegexOption.IGNORE_CASE
    )
    private val bookIdRegex = Regex("""/(?:book|b)/(\d+)""", RegexOption.IGNORE_CASE)

    override fun canParse(url: String): Boolean {
        return url.lowercase().contains("uukanshu.cc")
    }

    override fun isNovelUrl(url: String): Boolean {
        if (!canParse(url)) return false
        val path = url.substringBefore('?').substringBefore('#')
        if (chapterUrlRegex.containsMatchIn(path)) return false
        return novelUrlRegex.containsMatchIn(path)
    }

    override suspend fun extractNovel(url: String, html: String?): NovelInfo? = withContext(Dispatchers.IO) {
        try {
            val cleanUrl = url.substringBefore('#')
            val doc = if (!html.isNullOrBlank()) {
                Jsoup.parse(html, cleanUrl)
            } else {
                ChineseSiteHelpers.fetchDocument(cleanUrl, referer = baseUrl)
            }

            val bookId = bookIdRegex.find(cleanUrl)?.groupValues?.get(1)
            val title = extractTitle(doc)
            val author = extractAuthor(doc)
            val coverUrl = extractCover(doc)
            val synopsis = extractSynopsis(doc)
            val genres = extractGenres(doc)

            var chapters = extractChapters(doc, bookId)

            // Si un lien "voir tous les chapitres" existe et qu'on a peu de chapitres sur la page d'accueil
            val fullListUrl = findFullChapterListUrl(doc, cleanUrl)
            if (fullListUrl != null && !fullListUrl.equals(cleanUrl, ignoreCase = true)) {
                runCatching {
                    val allDoc = ChineseSiteHelpers.fetchDocument(fullListUrl, referer = cleanUrl)
                    val allChapters = extractChapters(allDoc, bookId)
                    if (allChapters.size > chapters.size) {
                        chapters = allChapters
                    }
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
                val doc = ChineseSiteHelpers.fetchDocument(nextUrl, referer = baseUrl)
                val chapterHeading = doc.select(".bookname h1, .readtitle, h1").firstOrNull()?.text()?.trim()

                val container = doc.select(".readcotent, .readcontent, #content, #BookText, .chapter-content, .content")
                    .firstOrNull()
                    ?: break

                val cloned = container.clone()
                cloned.select("script, style, ins, iframe, .ads, .ad, center, .bottem, .read-nav").remove()
                // Retirer d'éventuels liens publicitaires injectés dans le corps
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

    private fun extractTitle(doc: Document): String {
        val raw = doc.select(".bookinfo h1, h1.booktitle, .info h1, h1").firstOrNull()?.text()?.trim()
            ?: doc.select("meta[property='og:title']").firstOrNull()?.attr("content")?.trim()
        return raw?.takeIf { it.isNotBlank() } ?: "Roman UU看书"
    }

    private fun extractAuthor(doc: Document): String {
        doc.select("meta[property='og:novel:author']").firstOrNull()?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }

        doc.select(".booktag a.red, .bookinfo .author a, .bookinfo .author").firstOrNull()?.text()?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }

        doc.select(".bookinfo p, .booktag span, .info p").forEach { el ->
            val text = el.text().trim()
            if (text.contains("作者")) {
                val linkText = el.select("a").firstOrNull()?.text()?.trim()
                if (!linkText.isNullOrBlank()) return linkText
                val extracted = text.substringAfter("作者").trim(':', '：', ' ', '\u00A0')
                if (extracted.isNotBlank()) return extracted
            }
        }
        return "Auteur inconnu"
    }

    private fun extractCover(doc: Document): String {
        val img = doc.select(".bookcover img, .bookimg img, .pic img").firstOrNull()
        val src = img?.absUrl("src")?.ifBlank { img.absUrl("data-src") }
            ?: img?.attr("src")?.ifBlank { img.attr("data-src") }
        if (!src.isNullOrBlank()) return src
        return doc.select("meta[property='og:image']").firstOrNull()?.attr("content")?.trim() ?: ""
    }

    private fun extractSynopsis(doc: Document): String {
        val text = doc.select(".bookintro, #intro, .intro").firstOrNull()?.text()?.trim()
        if (!text.isNullOrBlank()) {
            return text.removePrefix("内容简介：").removePrefix("内容简介:").trim()
        }
        return doc.select("meta[property='og:description']").firstOrNull()?.attr("content")?.trim() ?: ""
    }

    private fun extractGenres(doc: Document): List<String> {
        val genres = mutableListOf<String>()
        doc.select("meta[property='og:novel:category']").firstOrNull()?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { genres.add(it) }

        doc.select(".booktag a:not(.red), .booktag span").forEach { el ->
            val g = el.text().trim()
            if (g.isNotBlank() && !g.contains("作者") && !g.contains("字") && !genres.contains(g)) {
                genres.add(g)
            }
        }
        return genres
    }

    private fun findFullChapterListUrl(doc: Document, currentUrl: String): String? {
        val link = doc.select("a[href*='list-chapterAll'], a:contains(全部章节), a:contains(查看全部)").firstOrNull()
            ?: return null
        val abs = link.absUrl("href").ifBlank { link.attr("href") }
        return abs.takeIf { it.isNotBlank() && it != currentUrl }
    }

    private fun extractChapters(doc: Document, bookId: String?): List<Chapter> {
        val allContainer = doc.select("#list-chapterAll dd a, #list-chapterAll li a, #list-chapterAll a")
        val links = when {
            allContainer.isNotEmpty() -> allContainer
            else -> {
                // Si #list possède une section "derniers chapitres" suivie d'une section "liste complète",
                // on cible après le dernier <dt> pour éviter de dupliquer les derniers chapitres en tête.
                val afterLastDt = doc.select("#list dl dt:last-of-type ~ dd a")
                if (afterLastDt.isNotEmpty()) {
                    afterLastDt
                } else {
                    doc.select("#list dd a, .chapterlist dd a, .chapterlist li a, .listmain dd a, #chapterlist li a, ul.chapter-list li a")
                }
            }
        }

        val collected = collectUukanshuChapters(links, bookId)
        if (collected.isNotEmpty()) return collected

        // Repli universel : scanner tous les liens correspondant au format chapitre de uukanshu
        val fallbackLinks = doc.select("a[href]").filter { el ->
            val href = el.absUrl("href").ifBlank { el.attr("href") }
            val path = href.substringBefore('?').substringBefore('#')
            chapterUrlRegex.containsMatchIn(path) && (bookId == null || path.contains("/$bookId/"))
        }
        return collectUukanshuChapters(fallbackLinks, bookId)
    }

    private fun collectUukanshuChapters(
        links: List<org.jsoup.nodes.Element>,
        bookId: String?
    ): List<Chapter> {
        val chapters = mutableListOf<Chapter>()
        val seenUrls = HashSet<String>()

        for (el in links) {
            val chapUrl = el.absUrl("href").ifBlank { el.attr("href") }.trim()
            val chapTitle = el.text().trim().ifBlank { el.attr("title").trim() }
            if (chapUrl.isBlank() || chapTitle.isBlank()) continue
            if (chapUrl.startsWith("javascript:", ignoreCase = true) || chapUrl.endsWith("#")) continue
            val cleanPath = chapUrl.substringBefore('?').substringBefore('#')
            if (bookId != null && !cleanPath.contains("/$bookId/")) continue
            if (novelUrlRegex.containsMatchIn(cleanPath)) continue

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
