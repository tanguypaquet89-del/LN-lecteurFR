package com.nahrahviing.lecteurnovel.data.network.parsers

import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.util.NetworkUtils
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * Parseur dédié au site 搜笔趣阁 (https://www.sobqg.com).
 *
 * Particularité vérifiée sur le site :
 * - Les fiches romans (/book/{slug}.html) contiennent les métadonnées dans les balises og:* et #artWrap,
 *   tandis que la table des matières (<ol id="volumes">) est chargée dynamiquement depuis
 *   /files/book/scripts/{slug}/catalog.js (variable JS `chapterList`).
 * - Les chapitres (/read/{slug}/{id}.html) contiennent directement les paragraphes dans #TextContent / #artWrap.
 */
class SobqgParser : SiteParser {
    override val name = "搜笔趣阁"
    override val baseUrl = "https://www.sobqg.com"

    private val novelUrlRegex = Regex("""^/book/([a-z0-9_-]+)(?:\.html?|/)?$""", RegexOption.IGNORE_CASE)
    private val chapterUrlRegex = Regex("""^/read/([^/]+)/(\d+)(?:_\d+)?\.html?$""", RegexOption.IGNORE_CASE)

    override fun canParse(url: String): Boolean {
        return url.lowercase().contains("sobqg.com")
    }

    override fun isNovelUrl(url: String): Boolean {
        if (!canParse(url)) return false
        val path = extractPath(url)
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

            val slug = doc.selectFirst("#artWrap")?.attr("data-burl")?.trim()?.takeIf { it.isNotBlank() }
                ?: novelUrlRegex.find(extractPath(cleanUrl))?.groupValues?.get(1)

            val title = extractTitle(doc)
            val author = extractAuthor(doc)
            val coverUrl = extractCover(doc)
            val synopsis = extractSynopsis(doc)
            val genres = extractGenres(doc)

            var chapters = fetchCatalogChapters(doc, origin, slug)
            if (chapters.isEmpty()) {
                chapters = extractDomChapters(doc, origin, slug)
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
                val chapterHeading = doc.select("#mlfy_main_text h1, h1").firstOrNull()?.text()?.trim()

                val container = doc.select(
                    "#TextContent #artWrap, #TextContent, .read-content, #content, #chaptercontent"
                ).firstOrNull() ?: break

                val cloned = container.clone()
                cloned.select("script, style, ins, iframe, .ads, .ad, .mlfy_page, .book_bread").remove()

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

    private fun extractTitle(doc: Document): String {
        val ogBookName = doc.selectFirst("meta[property='og:novel:book_name']")?.attr("content")?.trim()
        if (!ogBookName.isNullOrBlank()) return ogBookName

        val dataName = doc.selectFirst("#artWrap")?.attr("data-bname")?.trim()
        if (!dataName.isNullOrBlank()) return dataName

        val h1 = doc.select(".det-info h1, .bookinfo h1, h1").firstOrNull()?.text()?.trim()
        if (!h1.isNullOrBlank()) return h1

        val ogTitle = doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
            ?.substringBefore("_在线免费阅读")
            ?.substringBefore("_搜笔趣阁")
            ?.trim()
        return ogTitle?.takeIf { it.isNotBlank() } ?: "Roman 搜笔趣阁"
    }

    private fun extractAuthor(doc: Document): String {
        doc.selectFirst("meta[property='og:novel:author']")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }

        doc.selectFirst("#artWrap")?.attr("data-aname")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }

        doc.select(".det-info ._tags a[href*='/author/'], .det-info ._tags strong.ttl span").firstOrNull()?.text()?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }

        return "Auteur inconnu"
    }

    private fun extractCover(doc: Document): String {
        doc.selectFirst("meta[property='og:image']")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }

        doc.selectFirst("#artWrap")?.attr("data-bimg")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }

        val img = doc.selectFirst(".det-info .cover img, .cover img")
        return img?.absUrl("src")?.ifBlank { img.attr("src") }?.trim() ?: ""
    }

    private fun extractSynopsis(doc: Document): String {
        val detAbt = doc.select(".det-abt p").text().trim()
        if (detAbt.isNotBlank()) return detAbt

        return doc.selectFirst("meta[property='og:description']")?.attr("content")?.trim() ?: ""
    }

    private fun extractGenres(doc: Document): List<String> {
        val genres = mutableListOf<String>()
        doc.selectFirst("meta[property='og:novel:category']")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { genres.add(it) }

        doc.select(".det-hd a[href*='/cate/']").forEach { el ->
            val g = el.text().trim()
            if (g.isNotBlank() && !genres.contains(g)) genres.add(g)
        }
        return genres
    }

    private suspend fun fetchCatalogChapters(doc: Document, origin: String, slug: String?): List<Chapter> {
        val scriptUrl = doc.selectFirst("script[src*='catalog.js']")?.let { el ->
            el.absUrl("src").ifBlank {
                val raw = el.attr("src").trim()
                if (raw.startsWith("/")) "$origin$raw" else raw
            }
        } ?: slug?.let { "$origin/files/book/scripts/$it/catalog.js" } ?: return emptyList()

        val jsText = fetchRawScript(scriptUrl, origin) ?: return emptyList()
        return parseCatalogJs(jsText, origin, slug)
    }

    private suspend fun fetchRawScript(scriptUrl: String, referer: String): String? {
        val direct = runCatching {
            val conn = Jsoup.connect(scriptUrl)
                .userAgent(NetworkUtils.DEFAULT_USER_AGENT)
                .header("Accept", "*/*")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .referrer(referer)
                .ignoreContentType(true)
                .timeout(20000)

            NetworkUtils.getCookiesForUrl(scriptUrl)?.let { conn.header("Cookie", it) }

            val response = conn.execute()
            val bytes = response.bodyAsBytes()
            val charset = ChineseSiteHelpers.detectCharset(response.charset(), bytes)
            String(bytes, charset)
        }.getOrNull()

        if (!direct.isNullOrBlank() && direct.contains("bookVolumeList")) {
            return direct
        }

        // Si le script était protégé, repli sur WebView (utile si cookies requis)
        val webDoc = runCatching { ChineseSiteHelpers.fetchDocument(scriptUrl, referer = referer) }.getOrNull()
        val bodyText = webDoc?.body()?.text()
        if (!bodyText.isNullOrBlank() && bodyText.contains("bookVolumeList")) {
            return bodyText
        }
        return direct?.takeIf { it.contains("bookVolumeList") }
    }

    internal fun parseCatalogJs(jsText: String, origin: String, fallbackSlug: String?): List<Chapter> {
        val jsonStart = jsText.indexOf('{')
        val jsonEnd = jsText.lastIndexOf('}')
        if (jsonStart < 0 || jsonEnd <= jsonStart) return emptyList()

        return try {
            val root = Json.parseToJsonElement(jsText.substring(jsonStart, jsonEnd + 1)).jsonObject
            val customerUrl = root["customer_url"]?.jsonPrimitive?.content?.trim().orEmpty()
                .ifBlank { fallbackSlug.orEmpty() }
            if (customerUrl.isBlank()) return emptyList()

            val volumeList = root["bookVolumeList"]?.jsonArray ?: return emptyList()
            val chapters = mutableListOf<Chapter>()
            val seenIds = HashSet<String>()

            for (volEl in volumeList) {
                val volObj = volEl.jsonObject
                val chapArr = volObj["bookChapterList"]?.jsonArray ?: continue
                for (chapEl in chapArr) {
                    val chapObj = chapEl.jsonObject
                    val id = chapObj["id"]?.jsonPrimitive?.content?.trim().orEmpty()
                    val title = chapObj["chapter_name"]?.jsonPrimitive?.content?.trim().orEmpty()
                    if (id.isBlank() || title.isBlank()) continue
                    if (seenIds.add(id)) {
                        chapters.add(
                            Chapter(
                                index = chapters.size + 1,
                                title = title,
                                url = "$origin/read/$customerUrl/$id.html"
                            )
                        )
                    }
                }
            }
            chapters
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun extractDomChapters(doc: Document, origin: String, slug: String?): List<Chapter> {
        val links = doc.select("#volumes li a, .det-con-ol li a").ifEmpty {
            doc.select("a[href]").filter { el ->
                val href = el.absUrl("href").ifBlank { el.attr("href") }
                val path = extractPath(href)
                chapterUrlRegex.containsMatchIn(path) && (slug == null || path.contains("/$slug/"))
            }
        }

        val chapters = mutableListOf<Chapter>()
        val seenUrls = HashSet<String>()
        for (el in links) {
            val rawHref = el.absUrl("href").ifBlank { el.attr("href") }.trim()
            val absHref = if (rawHref.startsWith("/")) "$origin$rawHref" else rawHref
            val title = el.text().trim().ifBlank { el.attr("title").trim() }
            if (absHref.isBlank() || title.isBlank()) continue
            val path = extractPath(absHref)
            if (!chapterUrlRegex.containsMatchIn(path)) continue
            if (seenUrls.add(absHref)) {
                chapters.add(Chapter(index = chapters.size + 1, title = title, url = absHref))
            }
        }
        return chapters
    }

    private fun findNextChapterSubPage(doc: Document, currentUrl: String): String? {
        val baseId = Regex("""/(\d+)(?:_\d+)?\.html?$""").find(currentUrl.substringBefore('?'))
            ?.groupValues?.get(1) ?: return null

        val nextLink = doc.select("a#nexturl, .mlfy_page a").firstOrNull { el ->
            val href = el.attr("href")
            val t = el.text().trim()
            href.contains("${baseId}_") || ((t.contains("下一页") || t.contains("下一頁")) && href.contains(baseId))
        } ?: return null

        val abs = nextLink.absUrl("href").ifBlank { nextLink.attr("href") }
        return abs.takeIf { it.isNotBlank() && it != currentUrl && !it.startsWith("javascript:", ignoreCase = true) }
    }
}
