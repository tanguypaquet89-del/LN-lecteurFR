package com.nahrahviing.lecteurnovel.data.network.parsers

import com.nahrahviing.lecteurnovel.data.util.NovelContentCleaner
import com.nahrahviing.lecteurnovel.util.NetworkUtils
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

internal object ChineseSiteHelpers {

    const val DEFAULT_USER_AGENT = NetworkUtils.DEFAULT_USER_AGENT

    private val META_CHARSET_REGEX = Regex(
        """<meta[^>]+charset\s*=\s*["']?\s*([a-zA-Z0-9_-]+)""",
        RegexOption.IGNORE_CASE
    )

    private val COMMON_NOISE_PATTERNS = listOf(
        Regex("""^.*本章完.*$"""),
        Regex("""^.*本章未完.*继续阅读.*$"""),
        Regex("""^.*请记住本书首发域名.*$"""),
        Regex("""^.*69书吧.*$"""),
        Regex("""^.*uukanshu.*$""", RegexOption.IGNORE_CASE),
        Regex("""^.*sobqg.*$""", RegexOption.IGNORE_CASE),
        Regex("""^.*搜笔趣阁.*$"""),
        Regex("""^.*biquge\.tw.*$""", RegexOption.IGNORE_CASE),
        Regex("""^.*请收藏：https?://.*$""", RegexOption.IGNORE_CASE),
        Regex("""^.*天才一秒记住.*$"""),
        Regex("""^.*手机版阅读网址.*$"""),
        Regex("""^.*最新网址.*$""")
    )

    suspend fun fetchDocument(url: String, referer: String? = null, timeoutMs: Int = 20000): Document {
        val directResult = runCatching {
            val conn = Jsoup.connect(url)
                .userAgent(DEFAULT_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-TW,zh-CN;q=0.9,zh;q=0.8,en;q=0.7")
                .timeout(timeoutMs)

            if (!referer.isNullOrBlank()) {
                conn.referrer(referer)
            }

            // Transférer les cookies éventuels de la WebView (ex: session/Cloudflare) si disponibles
            NetworkUtils.getCookiesForUrl(url)?.let { cookie ->
                conn.header("Cookie", cookie)
            }

            val response = conn.execute()
            val bytes = response.bodyAsBytes()
            val charset = detectCharset(response.charset(), bytes)
            val html = String(bytes, charset)
            val finalUrl = response.url()?.toString() ?: url
            html to finalUrl
        }

        val (directHtml, finalUrl) = directResult.getOrNull() ?: (null to url)
        if (!directHtml.isNullOrBlank() && !WebViewHtmlFetcher.looksLikeBotChallenge(directHtml)) {
            return Jsoup.parse(directHtml, finalUrl)
        }

        // Repli automatique sur WebView avec exécution JS / cookies Cloudflare si Jsoup est bloqué (403/503/challenge)
        val webViewHtml = WebViewHtmlFetcher.fetchHtml(url)
        if (!webViewHtml.isNullOrBlank() && !WebViewHtmlFetcher.looksLikeBotChallenge(webViewHtml)) {
            return Jsoup.parse(webViewHtml, url)
        }

        if (directHtml != null) {
            return Jsoup.parse(directHtml, finalUrl)
        }
        throw directResult.exceptionOrNull() ?: IllegalStateException("Impossible de charger $url")
    }

    internal fun detectCharset(headerCharset: String?, bytes: ByteArray): Charset {
        val normalizedHeader = headerCharset?.trim()?.lowercase()
        if (normalizedHeader != null) {
            if (normalizedHeader.contains("gb")) {
                return runCatching { Charset.forName("GB18030") }.getOrDefault(StandardCharsets.UTF_8)
            }
            if (normalizedHeader.contains("utf-8") || normalizedHeader.contains("utf8")) {
                return StandardCharsets.UTF_8
            }
        }

        val headAscii = String(bytes, 0, minOf(bytes.size, 4096), StandardCharsets.ISO_8859_1)
        val metaMatch = META_CHARSET_REGEX.find(headAscii)
        val metaCharset = metaMatch?.groupValues?.get(1)?.trim()?.lowercase()
        if (metaCharset != null) {
            if (metaCharset.contains("gb")) {
                return runCatching { Charset.forName("GB18030") }.getOrDefault(StandardCharsets.UTF_8)
            }
            if (metaCharset.contains("utf-8") || metaCharset.contains("utf8")) {
                return StandardCharsets.UTF_8
            }
        }

        val utf8Text = String(bytes, StandardCharsets.UTF_8)
        if (!utf8Text.contains('\uFFFD')) {
            return StandardCharsets.UTF_8
        }

        val gb18030 = runCatching { Charset.forName("GB18030") }.getOrNull()
        if (gb18030 != null) {
            val gbText = String(bytes, gb18030)
            val utf8Replacements = utf8Text.count { it == '\uFFFD' }
            val gbReplacements = gbText.count { it == '\uFFFD' }
            if (gbReplacements < utf8Replacements) {
                return gb18030
            }
        }

        return StandardCharsets.UTF_8
    }

    fun cleanChineseChapterText(
        rawHtml: String,
        novelTitle: String?,
        chapterHeading: String? = null
    ): String {
        val cleaned = NovelContentCleaner.cleanToPlainText(rawHtml, novelTitle)
        if (cleaned.isBlank()) return ""

        val lines = cleaned.split("\n\n").toMutableList()

        // Supprimer un éventuel titre de chapitre dupliqué en tout début de corps
        if (lines.isNotEmpty() && !chapterHeading.isNullOrBlank()) {
            val firstNormalized = lines.first().replace(Regex("""\s+"""), "")
            val headingNormalized = chapterHeading.replace(Regex("""\s+"""), "")
            if (firstNormalized == headingNormalized) {
                lines.removeAt(0)
            }
        }

        val filtered = lines.mapNotNull { paragraph ->
            val keptLines = paragraph.lines().mapNotNull { line ->
                val trimmedLine = line.trim()
                if (trimmedLine.isBlank()) return@mapNotNull null
                if (COMMON_NOISE_PATTERNS.any { it.matches(trimmedLine) }) return@mapNotNull null
                trimmedLine
            }
            if (keptLines.isEmpty()) null else keptLines.joinToString("\n")
        }

        return filtered.joinToString("\n\n")
    }
}
