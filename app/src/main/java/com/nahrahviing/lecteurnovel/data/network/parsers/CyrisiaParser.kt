package com.nahrahviing.lecteurnovel.data.network.parsers

import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.data.util.NovelContentCleaner
import com.nahrahviing.lecteurnovel.util.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Parseur dédié à Cyrisia (https://cyrisia.com).
 *
 * Cyrisia héberge deux formats :
 * - Web Novels (`content_type = "webnovel"`, chapitres `.txt` lus sur `/read/{series}/{file}`) :
 *   gérés directement par ce parseur (streaming, téléchargement, export, traduction IA).
 * - Light Novels (`content_type = "ln"`, volumes `.epub`) :
 *   détectés séparément par [com.nahrahviing.lecteurnovel.data.epub.EpubSiteDetector] pour
 *   l'import EPUB natif (Option 1).
 */
class CyrisiaParser : SiteParser {
    override val name = "Cyrisia"
    override val baseUrl = "https://cyrisia.com"

    override fun canParse(url: String): Boolean {
        return url.lowercase().contains("cyrisia.com")
    }

    override fun isNovelUrl(url: String): Boolean {
        if (!canParse(url)) return false
        val path = extractPath(url)
        return path.startsWith("/series/", ignoreCase = true) &&
            path.removePrefix("/series/").trim('/').isNotEmpty()
    }

    override suspend fun extractNovel(url: String, html: String?): NovelInfo? = withContext(Dispatchers.IO) {
        try {
            val cleanUrl = url.substringBefore('#').substringBefore('?')
            val rawSeriesSegment = extractSeriesSlug(cleanUrl) ?: return@withContext null
            val decodedSeriesName = decodeUrlPart(rawSeriesSegment)
            val encodedSeries = encodePathSegment(decodedSeriesName)

            // 1. Interroger l'API publique du catalogue Cyrisia (métadonnées + type de contenu)
            val apiSeries = fetchSeriesApiMetadata(encodedSeries)
            val contentType = apiSeries?.str("content_type")?.lowercase()

            // Si c'est un Light Novel (.epub), laisser EpubSiteDetector le gérer via l'importateur EPUB
            if (contentType == "ln") {
                return@withContext null
            }

            // 2. Récupérer le HTML de la page série (contient <script id="ch-data">)
            val seriesHtml = html?.takeIf { it.contains("ch-data") } ?: fetchText(cleanUrl, referer = baseUrl)
            val doc = seriesHtml?.let { Jsoup.parse(it, cleanUrl) }

            val chapters = extractWebNovelChapters(
                doc = doc,
                apiSeries = apiSeries,
                encodedSeries = encodedSeries
            )

            // Ne pas retourner de roman si aucun chapitre webnovel (ex: volumes exclusivement .epub)
            if (chapters.isEmpty()) return@withContext null

            val metadata = apiSeries?.obj("metadata")
            val title = metadata?.str("title_en")?.takeIf { it.isNotBlank() }
                ?: apiSeries?.str("name")?.takeIf { it.isNotBlank() }
                ?: doc?.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: decodedSeriesName

            val author = metadata?.str("author")?.takeIf { it.isNotBlank() }
                ?: "Cyrisia"

            val synopsis = metadata?.str("synopsis")?.takeIf { it.isNotBlank() }
                ?: doc?.selectFirst("meta[name='description'], meta[property='og:description']")?.attr("content")?.trim()
                ?: ""

            val genres = mutableListOf<String>()
            metadata?.get("genres")?.let { runCatching { it.jsonArray }.getOrNull() }?.forEach { elem ->
                val g = runCatching { elem.jsonPrimitive.contentOrNull }.getOrNull()?.trim().orEmpty()
                if (g.isNotBlank() && !genres.contains(g)) genres.add(g)
            }

            val firstVolName = apiSeries?.get("volumes")
                ?.let { runCatching { it.jsonArray }.getOrNull() }
                ?.firstOrNull()
                ?.let { runCatching { it.jsonObject }.getOrNull() }
                ?.str("filename")
                ?.takeIf { it.isNotBlank() }

            val coverUrl = if (firstVolName != null) {
                "$baseUrl/api/cover?series=${URLEncoder.encode(decodedSeriesName, "UTF-8")}&v=${URLEncoder.encode(firstVolName, "UTF-8")}"
            } else {
                doc?.selectFirst("img[src*='/api/cover']")?.absUrl("src")
                    ?: "$baseUrl/api/cover?series=${URLEncoder.encode(decodedSeriesName, "UTF-8")}"
            }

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
            val html = fetchText(url, referer = baseUrl)
                ?: return@withContext "Erreur: Impossible de charger le chapitre Cyrisia."
            extractChapterTextFromHtml(html, novelTitle)
        } catch (e: Exception) {
            "Erreur lors de la récupération : ${e.message}"
        }
    }

    internal fun extractChapterTextFromHtml(html: String, novelTitle: String): String {
        val doc = Jsoup.parse(html, baseUrl)
        val article = doc.selectFirst("article#ch-text, article.ch-text, main.ch-page article, main.ch-page")
            ?: return ""
        val cloned = article.clone()
        cloned.select("script, style, nav, header, footer, .ch-nav, .chapter-nav, button").remove()

        val paragraphs = cloned.select("p")
        return if (paragraphs.isNotEmpty()) {
            val sb = StringBuilder()
            for (p in paragraphs) {
                val t = p.text().replace('\u00A0', ' ').trim()
                if (t.isNotBlank()) sb.append(t).append("\n\n")
            }
            NovelContentCleaner.cleanToPlainText(sb.toString(), novelTitle)
        } else {
            NovelContentCleaner.cleanToPlainText(cloned.html(), novelTitle)
        }
    }

    internal fun extractWebNovelChaptersFromHtml(
        html: String,
        seriesUrl: String
    ): List<Chapter> {
        val rawSeriesSegment = extractSeriesSlug(seriesUrl) ?: return emptyList()
        val encodedSeries = encodePathSegment(decodeUrlPart(rawSeriesSegment))
        val doc = Jsoup.parse(html, seriesUrl)
        return extractWebNovelChapters(doc, null, encodedSeries)
    }

    private fun extractWebNovelChapters(
        doc: org.jsoup.nodes.Document?,
        apiSeries: JsonObject?,
        encodedSeries: String
    ): List<Chapter> {
        val chapters = mutableListOf<Chapter>()
        val seenUrls = HashSet<String>()

        // Source 1 : <script type="application/json" id="ch-data">
        val chDataText = doc?.selectFirst("script#ch-data")?.data()?.trim()
            ?.ifBlank { doc.selectFirst("script#ch-data")?.html()?.trim() }
        if (!chDataText.isNullOrBlank()) {
            runCatching {
                val root = Json.parseToJsonElement(chDataText).jsonObject
                val rows = root["rows"]?.jsonArray
                if (rows != null) {
                    for (elem in rows) {
                        val row = runCatching { elem.jsonArray }.getOrNull() ?: continue
                        val filename = row.getOrNull(0)?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (filename.isBlank() || filename.endsWith(".epub", ignoreCase = true)) continue
                        val label = row.getOrNull(1)?.jsonPrimitive?.contentOrNull?.trim()
                            ?.ifBlank { filename.substringBeforeLast('.') }
                            ?: filename.substringBeforeLast('.')
                        val chapUrl = "$baseUrl/read/$encodedSeries/${encodePathSegment(filename)}"
                        if (seenUrls.add(chapUrl)) {
                            chapters.add(Chapter(index = chapters.size + 1, title = label, url = chapUrl))
                        }
                    }
                }
            }
        }
        if (chapters.isNotEmpty()) return chapters

        // Source 2 : volumes non-EPUB dans l'API JSON
        val volumes = apiSeries?.get("volumes")?.let { runCatching { it.jsonArray }.getOrNull() }
        if (volumes != null) {
            for (elem in volumes) {
                val v = runCatching { elem.jsonObject }.getOrNull() ?: continue
                val filename = v.str("filename").trim()
                if (filename.isBlank() || filename.endsWith(".epub", ignoreCase = true)) continue
                val label = filename.substringBeforeLast('.')
                val chapUrl = "$baseUrl/read/$encodedSeries/${encodePathSegment(filename)}"
                if (seenUrls.add(chapUrl)) {
                    chapters.add(Chapter(index = chapters.size + 1, title = label, url = chapUrl))
                }
            }
        }
        if (chapters.isNotEmpty()) return chapters

        // Source 3 : liens /read/ non-EPUB dans le HTML
        doc?.select("a[href*='/read/']")?.forEach { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href") }.trim()
            if (href.isBlank() || href.lowercase().substringBefore('?').endsWith(".epub")) return@forEach
            val label = a.text().trim().ifBlank { decodeUrlPart(href.substringAfterLast('/')).substringBeforeLast('.') }
            if (label.isNotBlank() && seenUrls.add(href)) {
                chapters.add(Chapter(index = chapters.size + 1, title = label, url = href))
            }
        }
        return chapters
    }

    internal fun fetchSeriesApiMetadata(encodedSeries: String): JsonObject? {
        return runCatching {
            val apiUrl = "$baseUrl/api/account/catalog/series/$encodedSeries"
            val body = fetchText(apiUrl, referer = baseUrl) ?: return null
            val root = Json.parseToJsonElement(body).jsonObject
            val ok = root["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            if (ok) root.obj("series") else null
        }.getOrNull()
    }

    private fun fetchText(url: String, referer: String): String? {
        val conn = Jsoup.connect(url)
            .userAgent(NetworkUtils.DEFAULT_USER_AGENT)
            .referrer(referer)
            .ignoreContentType(true)
            .ignoreHttpErrors(true)
            .timeout(20_000)
        NetworkUtils.getCookiesForUrl(url)?.let { conn.header("Cookie", it) }
        val resp = conn.execute()
        if (resp.statusCode() !in 200..299) return null
        return resp.body()
    }

    private fun JsonObject.str(key: String): String {
        return runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()
    }

    private fun JsonObject.obj(key: String): JsonObject? {
        return runCatching { this[key]?.jsonObject }.getOrNull()
    }

    companion object {
        fun extractPath(url: String): String {
            val noQuery = url.substringBefore('?').substringBefore('#')
            val withoutScheme = noQuery.substringAfter("://", noQuery)
            val slashIdx = withoutScheme.indexOf('/')
            return if (slashIdx >= 0) withoutScheme.substring(slashIdx) else "/"
        }

        fun extractSeriesSlug(url: String): String? {
            val path = extractPath(url).trim('/')
            val parts = path.split('/').filter { it.isNotBlank() }
            if (parts.size >= 2 && (parts[0].equals("series", ignoreCase = true) || parts[0].equals("read", ignoreCase = true))) {
                return parts[1]
            }
            return null
        }

        fun decodeUrlPart(value: String): String {
            return runCatching {
                URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
            }.getOrDefault(value)
        }

        fun encodePathSegment(value: String): String {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        }
    }
}
