package com.nahrahviing.lecteurnovel.data.network.parsers

import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * Parseur dédié au site 69shuba (https://69shuba.tw).
 *
 * Prend en charge :
 * - Les fiches romans (/book/{id}.htm) et catalogues complets (/book/{id}/, /indexlist/{id}/, /txt/{id}/)
 * - La récupération automatique du catalogue complet lorsque la fiche .htm ne contient qu'un aperçu
 * - L'encodage GBK/GB18030 et UTF-8
 * - Les chapitres paginés (下一页) et le nettoyage des balises/publicités dans .txtnav
 */
class SixNineShubaParser : SiteParser {
    override val name = "69shuba"
    override val baseUrl = "https://69shuba.tw"

    private val bookInfoRegex = Regex("""/(?:book|txt)/(\d+)\.html?$""", RegexOption.IGNORE_CASE)
    private val bookCatalogRegex = Regex("""/(?:book|txt|indexlist)/(\d+)(?:/(?:index\.html?)?)?$""", RegexOption.IGNORE_CASE)
    private val chapterRegex = Regex("""/(?:book|txt|read)/(\d+)/(\d+)(?:_\d+)?(?:\.html?|/)?$""", RegexOption.IGNORE_CASE)
    private val anyBookIdRegex = Regex("""/(?:book|txt|indexlist)/(\d+)""", RegexOption.IGNORE_CASE)

    override fun canParse(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("69shuba.tw")
    }

    override fun isNovelUrl(url: String): Boolean {
        if (!canParse(url)) return false
        val path = url.substringBefore('?').substringBefore('#')
        if (chapterRegex.containsMatchIn(path)) return false
        return bookInfoRegex.containsMatchIn(path) || bookCatalogRegex.containsMatchIn(path)
    }

    override suspend fun extractNovel(url: String, html: String?): NovelInfo? = withContext(Dispatchers.IO) {
        try {
            val cleanUrl = url.substringBefore('#')
            val initialDoc = if (!html.isNullOrBlank()) {
                Jsoup.parse(html, cleanUrl)
            } else {
                ChineseSiteHelpers.fetchDocument(cleanUrl, referer = baseUrl)
            }

            val bookId = anyBookIdRegex.find(cleanUrl)?.groupValues?.get(1)
            val isInfoPage = bookInfoRegex.containsMatchIn(cleanUrl.substringBefore('?'))

            var title = extractTitle(initialDoc)
            var author = extractAuthor(initialDoc)
            var coverUrl = extractCover(initialDoc)
            var synopsis = extractSynopsis(initialDoc)
            var genres = extractGenres(initialDoc)

            var chapters = extractChapters(initialDoc, bookId)

            // Sur 69shuba, la page /book/{id}.htm (ou parfois /book/{id}/) n'affiche parfois que les derniers chapitres
            // ou pointe vers /book/{id}/ ou /indexlist/{id}/ pour la table des matières complète.
            val catalogUrl = findCatalogUrl(initialDoc, cleanUrl, bookId)
            if ((isInfoPage || chapters.isEmpty()) && catalogUrl != null && !catalogUrl.equals(cleanUrl, ignoreCase = true)) {
                runCatching {
                    val catalogDoc = ChineseSiteHelpers.fetchDocument(catalogUrl, referer = cleanUrl)
                    val catalogChapters = extractChapters(catalogDoc, bookId)
                    if (catalogChapters.size >= chapters.size && catalogChapters.isNotEmpty()) {
                        chapters = catalogChapters
                    }
                    if (title == "Roman 69shuba") title = extractTitle(catalogDoc)
                }
            }
            if (!isInfoPage && bookId != null && (chapters.isEmpty() || coverUrl.isBlank() || synopsis.isBlank())) {
                // Si l'utilisateur ouvre directement /book/{id}/, tenter /book/{id}.htm pour métadonnées ou table de secours
                val infoUrl = "${extractOrigin(cleanUrl)}/book/$bookId.htm"
                runCatching {
                    val infoDoc = ChineseSiteHelpers.fetchDocument(infoUrl, referer = cleanUrl)
                    val infoTitle = extractTitle(infoDoc)
                    if (infoTitle != "Roman 69shuba") title = infoTitle
                    val infoAuthor = extractAuthor(infoDoc)
                    if (infoAuthor != "Auteur inconnu") author = infoAuthor
                    if (coverUrl.isBlank()) coverUrl = extractCover(infoDoc)
                    if (synopsis.isBlank()) synopsis = extractSynopsis(infoDoc)
                    if (genres.isEmpty()) genres = extractGenres(infoDoc)
                    if (chapters.isEmpty()) {
                        val infoChapters = extractChapters(infoDoc, bookId)
                        if (infoChapters.isNotEmpty()) chapters = infoChapters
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
                val chapterHeading = doc.select(".txtnav h1, h1").firstOrNull()?.text()?.trim()

                val container = doc.select(
                    ".txtnav, #chaptercontent, .read-content, .content, article, #nr1, #nr, .yd_text2"
                ).firstOrNull()
                    ?: break

                val cloned = container.clone()
                cloned.select(
                    "script, style, ins, iframe, .txtinfo, .tools, .bottom-ad, .top-ad, .ads, .ad, .setname, h1, div.quancheng"
                ).remove()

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

    private fun extractOrigin(url: String): String {
        val match = Regex("""^(https?://[^/]+)""", RegexOption.IGNORE_CASE).find(url)
        return match?.groupValues?.get(1) ?: baseUrl
    }

    private fun extractTitle(doc: Document): String {
        val raw = doc.select(".booknav2 h1 a, .booknav2 h1, .bookinfo h1, h1").firstOrNull()?.text()?.trim()
            ?: doc.select("meta[property='og:title']").firstOrNull()?.attr("content")?.trim()
        return raw?.takeIf { it.isNotBlank() } ?: "Roman 69shuba"
    }

    private fun extractAuthor(doc: Document): String {
        doc.select("meta[property='og:novel:author']").firstOrNull()?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }

        doc.select(".booknav2 p, .bookinfo p").forEach { p ->
            val text = p.text().trim()
            if (text.contains("作者")) {
                val linkText = p.select("a").firstOrNull()?.text()?.trim()
                if (!linkText.isNullOrBlank()) return linkText
                val extracted = text.substringAfter("作者").trim(':', '：', ' ', '\u00A0')
                if (extracted.isNotBlank()) return extracted
            }
        }
        return "Auteur inconnu"
    }

    private fun extractCover(doc: Document): String {
        val img = doc.select(".bookimg2 img, .bookcover img, .book-cover img").firstOrNull()
        val src = img?.absUrl("src")?.ifBlank { img.absUrl("data-src") }
            ?: img?.attr("src")?.ifBlank { img.attr("data-src") }
        if (!src.isNullOrBlank()) return src
        return doc.select("meta[property='og:image']").firstOrNull()?.attr("content")?.trim() ?: ""
    }

    private fun extractSynopsis(doc: Document): String {
        val blocks = doc.select(".navtxt p, .bookintro, #intro")
        if (blocks.isNotEmpty()) {
            val joined = blocks.mapNotNull { el ->
                val t = el.text().trim()
                t.takeIf { it.isNotBlank() && !it.startsWith("各位书友如果觉得") }
            }.joinToString("\n\n")
            if (joined.isNotBlank()) return joined
        }
        return doc.select("meta[property='og:description']").firstOrNull()?.attr("content")?.trim() ?: ""
    }

    private fun extractGenres(doc: Document): List<String> {
        val genres = mutableListOf<String>()
        doc.select("meta[property='og:novel:category']").firstOrNull()?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { genres.add(it) }

        doc.select(".booknav2 p a[href*='fenlei'], .booknav2 p a[href*='sort']").forEach { el ->
            val g = el.text().trim()
            if (g.isNotBlank() && !genres.contains(g)) genres.add(g)
        }
        return genres
    }

    private fun findCatalogUrl(doc: Document, currentUrl: String, bookId: String?): String? {
        val explicit = doc.select(
            "a.more-btn, a[href*='/indexlist/'], .quancheng a, .booknav2 a[href$='/'], a:contains(全部章节), a:contains(章节目录), a:contains(完整目录)"
        ).firstOrNull { el ->
            val href = el.absUrl("href").ifBlank { el.attr("href") }
            bookId == null || href.contains("/$bookId")
        }
        if (explicit != null) {
            val abs = explicit.absUrl("href").ifBlank { explicit.attr("href") }
            if (abs.isNotBlank()) return abs
        }

        if (bookId != null && bookInfoRegex.containsMatchIn(currentUrl.substringBefore('?'))) {
            return "${extractOrigin(currentUrl)}/book/$bookId/"
        }
        return null
    }

    private fun extractChapters(doc: Document, bookId: String?): List<Chapter> {
        val container = doc.select(
            "#catalog, div.catalog, div.book_list, #list, div.listmain, div.mulu, div.box_con, ul.chapter-list, ul.section-list"
        ).firstOrNull()
        val containerItems = if (container != null) {
            val liWithLinks = container.select("ul li:has(a), ol li:has(a), dd:has(a)")
            if (liWithLinks.isNotEmpty()) liWithLinks else container.select("a")
        } else {
            doc.select("div#catalog a, div.catalog a, ul.chapter-list li a, #list dd a, div.mulu li a, ul.section-list li a")
        }

        val collected = collectChaptersFromElements(containerItems, bookId)
        if (collected.isNotEmpty()) {
            return normalizeAndIndexChapters(collected)
        }

        // Repli universel : rechercher tout lien de chapitre correspondant à l'ID du livre dans le DOM
        val fallbackLinks = doc.select("a[href]").filter { link ->
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            val path = href.substringBefore('?').substringBefore('#')
            chapterRegex.containsMatchIn(path) && (bookId == null || path.contains("/$bookId/"))
        }
        val fallbackCollected = collectChaptersFromElements(fallbackLinks, bookId)
        return normalizeAndIndexChapters(fallbackCollected)
    }

    private data class RawChapter(val num: Int?, val title: String, val url: String)

    private fun collectChaptersFromElements(
        elements: List<org.jsoup.nodes.Element>,
        bookId: String?
    ): MutableList<RawChapter> {
        val collected = mutableListOf<RawChapter>()
        val seenUrls = HashSet<String>()

        for (item in elements) {
            val link = if (item.tagName() == "a") item else item.selectFirst("a") ?: continue
            val chapUrl = link.absUrl("href").ifBlank { link.attr("href") }.trim()
            val chapTitle = link.text().trim().ifBlank { link.attr("title").trim() }
            if (chapUrl.isBlank() || chapTitle.isBlank()) continue
            if (chapUrl.startsWith("javascript:", ignoreCase = true) || chapUrl.endsWith("#")) continue
            val cleanPath = chapUrl.substringBefore('?').substringBefore('#')
            if (bookId != null) {
                val matchesBookPath = cleanPath.contains("/$bookId/") ||
                    cleanPath.contains("/${bookId}_")
                if (!matchesBookPath) continue
                // Exclure le lien vers la fiche ou le catalogue lui-même
                if (bookInfoRegex.containsMatchIn(cleanPath) || bookCatalogRegex.containsMatchIn(cleanPath)) continue
            }

            if (seenUrls.add(chapUrl)) {
                val dataNum = item.attr("data-num").toIntOrNull()
                    ?: link.attr("data-num").toIntOrNull()
                collected.add(RawChapter(dataNum, chapTitle, chapUrl))
            }
        }
        return collected
    }

    private fun normalizeAndIndexChapters(collected: MutableList<RawChapter>): List<Chapter> {
        if (collected.isEmpty()) return emptyList()

        // 69shuba utilise souvent data-num décroissant dans #catalog sur certaines pages
        val firstNum = collected.first().num
        val lastNum = collected.last().num
        if (firstNum != null && lastNum != null && firstNum > lastNum) {
            collected.reverse()
        }

        return collected.mapIndexed { idx, item ->
            Chapter(index = idx + 1, title = item.title, url = item.url)
        }
    }

    private fun findNextChapterSubPage(doc: Document, currentUrl: String): String? {
        val baseId = Regex("""/(\d+)(?:_\d+)?(?:\.html?)?$""").find(currentUrl.substringBefore('?'))
            ?.groupValues?.get(1) ?: return null

        val nextLink = doc.select("a").firstOrNull { el ->
            val t = el.text().trim()
            (t.contains("下一页") || t.contains("下一頁")) && el.attr("href").contains("${baseId}_")
        } ?: return null

        val abs = nextLink.absUrl("href").ifBlank { nextLink.attr("href") }
        return abs.takeIf { it.isNotBlank() && it != currentUrl }
    }
}
