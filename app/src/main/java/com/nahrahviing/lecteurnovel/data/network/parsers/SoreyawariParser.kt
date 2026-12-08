package com.nahrahviing.lecteurnovel.data.network.parsers

import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.data.util.NovelContentCleaner
import com.nahrahviing.lecteurnovel.util.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Parseur dédié à Soreyawari (https://soreyawari.com).
 *
 * Site WordPress standard (h1.entry-title + .entry-content) :
 * - Les pages de sommaire de romans sont des pages WordPress à la racine ou en sous-chemin
 *   (ex: /dd/, /concernant-ma-reincarnation-en-slime/, /death-march/, /liste-des-projets-en-cours/dco/).
 * - Les chapitres sont soit des articles datés (/2024/05/...) soit des sous-pages (/dd/v1c3/, /.../slime-c0/).
 */
class SoreyawariParser : SiteParser {
    override val name = "Soreyawari"
    override val baseUrl = "https://soreyawari.com"

    companion object {
        private val DATED_POST_REGEX = Regex("""/\d{4}/\d{2}/""")
        private val CHAPTER_SEGMENT_REGEX = Regex(
            """(?i)(?:^|[-_/])(?:v\d+[-_]?c\d+|vol\d+[-_]?c\d+|c\d+|ch(?:ap(?:itre)?)?[-_]?\d+|prologue|epilogue|interlude|extra[-_]?\d*|bonus[-_]?\d*)(?:$|[-_/])"""
        )
        private val EXCLUDED_PATHS = setOf(
            "/",
            "/a-propos",
            "/contact",
            "/mentions-legales",
            "/politique-de-confidentialite",
            "/partenaires",
            "/equipe",
            "/staff",
            "/recrutement",
            "/liste-des-projets-en-cours",
            "/liste-des-projets-termines",
            "/projets-abandonnes",
            "/projets-termines",
            "/projets-en-cours",
            "/index",
            "/home",
            "/accueil"
        )
        private val EXCLUDED_PREFIXES = listOf(
            "/category/",
            "/tag/",
            "/author/",
            "/page/",
            "/feed",
            "/wp-",
            "/comments",
            "/search",
            "/chapitre/"
        )
        private val AUTHOR_REGEX = Regex("""(?i)\bauteur\s*[:：]\s*([^\n|]+)""")
        private val GENRES_REGEX = Regex("""(?i)\bgenres?\s*[:：]\s*([^\n]+)""")

        internal fun extractPath(url: String): String {
            val noQuery = url.substringBefore('?').substringBefore('#')
            val withoutScheme = noQuery.substringAfter("://", noQuery)
            val slashIdx = withoutScheme.indexOf('/')
            val path = if (slashIdx >= 0) withoutScheme.substring(slashIdx) else "/"
            return path.trimEnd('/').ifEmpty { "/" }.lowercase()
        }
    }

    override fun canParse(url: String): Boolean {
        return url.lowercase().contains("soreyawari.com")
    }

    override fun isNovelUrl(url: String): Boolean {
        if (!canParse(url)) return false
        val path = extractPath(url)
        if (path in EXCLUDED_PATHS) return false
        if (EXCLUDED_PREFIXES.any { path.startsWith(it) }) return false
        if (DATED_POST_REGEX.containsMatchIn("$path/")) return false

        val lastSegment = path.substringAfterLast('/')
        if (lastSegment.isBlank()) return false
        if (CHAPTER_SEGMENT_REGEX.containsMatchIn(lastSegment)) return false
        if (path.contains("/chapitre/")) return false

        return true
    }

    override suspend fun extractNovel(url: String, html: String?): NovelInfo? = withContext(Dispatchers.IO) {
        try {
            val doc = if (!html.isNullOrBlank()) {
                Jsoup.parse(html, url)
            } else {
                val conn = Jsoup.connect(url)
                    .userAgent(NetworkUtils.DEFAULT_USER_AGENT)
                    .timeout(15000)
                NetworkUtils.getCookiesForUrl(url)?.let { conn.header("Cookie", it) }
                conn.get()
            }
            parseNovelDocument(doc, url)
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseNovelDocument(doc: Document, url: String): NovelInfo? {
        val title = doc.selectFirst("h1.entry-title, .entry-header h1, .elementor-heading-title, article h1, h1")
            ?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
                ?.substringBefore(" – ")?.substringBefore(" - ")?.trim()
            ?: "Roman Soreyawari"

        val entryContent: Element = doc.selectFirst(".entry-content, .elementor-widget-theme-post-content, article")
            ?: doc.body()
            ?: return null

        val coverUrl = entryContent.selectFirst("img[src*='uploads'], img[data-src*='uploads'], img")
            ?.let { img ->
                img.absUrl("src").ifBlank { img.absUrl("data-src") }
                    .ifBlank { img.attr("src").ifBlank { img.attr("data-src") } }
            }
            ?.takeIf { it.isNotBlank() && !it.contains("gravatar", ignoreCase = true) }
            ?: doc.selectFirst("meta[property='og:image']")?.attr("content")?.trim()
            ?: ""

        var author = "Soreyawari"
        val genres = mutableListOf<String>()
        var synopsis = ""
        val paragraphs = entryContent.select("p")
        var takeNextAsSynopsis = false

        for (p in paragraphs) {
            val pText = p.text().trim()
            if (pText.isBlank()) continue

            if (author == "Soreyawari") {
                AUTHOR_REGEX.find(pText)?.groupValues?.get(1)?.trim()
                    ?.takeIf { it.isNotBlank() && it.length <= 80 }
                    ?.let { author = it }
            }
            if (genres.isEmpty()) {
                GENRES_REGEX.find(pText)?.groupValues?.get(1)?.let { raw ->
                    raw.split(',', '/', '·', '|').map { it.trim() }
                        .filter { it.isNotBlank() && it.length <= 40 }
                        .forEach { if (!genres.contains(it)) genres.add(it) }
                }
            }

            if (synopsis.isBlank()) {
                val lower = pText.lowercase()
                if (lower.startsWith("synopsis") || lower.startsWith("résumé") || lower.startsWith("resume")) {
                    val afterColon = pText.substringAfter(':', "").trim()
                    if (afterColon.length >= 25) {
                        synopsis = afterColon
                    } else {
                        takeNextAsSynopsis = true
                    }
                } else if (takeNextAsSynopsis && p.select("a").size <= 1) {
                    synopsis = pText
                    takeNextAsSynopsis = false
                }
            }
        }

        if (synopsis.isBlank()) {
            synopsis = paragraphs.firstOrNull { p ->
                val t = p.text().trim()
                t.length >= 60 && p.select("a").isEmpty()
            }?.text()?.trim()
                ?: doc.selectFirst("meta[name='description']")?.attr("content")?.trim()
                ?: ""
        }
        if (genres.isEmpty()) genres.add("Traduction")

        val novelPath = extractPath(url)
        val chapters = mutableListOf<Chapter>()
        val seenUrls = HashSet<String>()

        val contentClone = entryContent.clone()
        contentClone.select(".sharedaddy, .jp-relatedposts, .wpcnt, .post-navigation, .nav-links").remove()

        for (el in contentClone.select("a[href]")) {
            val chapUrl = el.absUrl("href").ifBlank { el.attr("href") }.trim()
            val chapTitle = el.text().trim().ifBlank { el.attr("title").trim() }
            if (chapUrl.isBlank() || chapTitle.isBlank()) continue
            if (!chapUrl.lowercase().contains("soreyawari.com")) continue
            if (chapUrl.contains("?share=", ignoreCase = true) || chapUrl.contains("#comment")) continue

            val cleanChapUrl = chapUrl.substringBefore('#')
            val chapPath = extractPath(cleanChapUrl)
            if (chapPath == novelPath || chapPath in EXCLUDED_PATHS) continue
            if (EXCLUDED_PREFIXES.any { chapPath.startsWith(it) }) continue
            if (Regex("""\.(?:jpg|jpeg|png|gif|webp|pdf|zip)$""", RegexOption.IGNORE_CASE).containsMatchIn(chapPath)) continue

            val isDatedPost = DATED_POST_REGEX.containsMatchIn("$chapPath/")
            val isSubPathOfNovel = novelPath != "/" && chapPath.startsWith("$novelPath/")
            val looksLikeChapterLink = CHAPTER_SEGMENT_REGEX.containsMatchIn(chapPath.substringAfterLast('/')) ||
                chapTitle.lowercase().let {
                    it.contains("chapitre") || it.contains("prologue") || it.contains("épilogue") ||
                        it.contains("epilogue") || it.contains("interlude") ||
                        Regex("""\b(?:c|ch|v\d+c)\d+\b""").containsMatchIn(it)
                }

            if (isDatedPost || isSubPathOfNovel || looksLikeChapterLink) {
                val normalizedKey = cleanChapUrl.trimEnd('/')
                if (seenUrls.add(normalizedKey)) {
                    chapters.add(Chapter(index = chapters.size + 1, title = chapTitle, url = cleanChapUrl))
                }
            }
        }

        if (chapters.isEmpty()) return null
        return NovelInfo(title, author, coverUrl, synopsis, genres, chapters, url)
    }

    override suspend fun fetchChapterContent(url: String, novelTitle: String): String = withContext(Dispatchers.IO) {
        try {
            val conn = Jsoup.connect(url)
                .userAgent(NetworkUtils.DEFAULT_USER_AGENT)
                .timeout(15000)
            NetworkUtils.getCookiesForUrl(url)?.let { conn.header("Cookie", it) }
            val doc = conn.get()
            extractChapterTextFromDoc(doc, novelTitle)
        } catch (e: Exception) {
            "Erreur lors de la récupération : ${e.message}"
        }
    }

    internal fun extractChapterTextFromDoc(doc: Document, novelTitle: String): String {
        val container = doc.selectFirst(".entry-content, .elementor-widget-theme-post-content, article")
            ?: return ""
        val cloned = container.clone()
        cloned.select(
            "script, style, iframe, form, nav, footer, .sharedaddy, .jp-relatedposts, .wpcnt, " +
                ".post-navigation, .nav-links, .ads, .comments-area, #comments"
        ).remove()

        val textBlocks = cloned.select("p")
        if (textBlocks.isNotEmpty()) {
            val contentStr = StringBuilder()
            for (p in textBlocks) {
                val pText = p.text().trim()
                if (pText.isNotBlank()) contentStr.append(pText).append("\n\n")
            }
            val cleaned = NovelContentCleaner.cleanToPlainText(contentStr.toString(), novelTitle)
            if (cleaned.isNotBlank()) return cleaned
        }
        return NovelContentCleaner.cleanToPlainText(cloned.html(), novelTitle)
    }
}
