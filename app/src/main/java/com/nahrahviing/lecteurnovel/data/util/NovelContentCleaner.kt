package com.nahrahviing.lecteurnovel.data.util

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/**
 * Moteur léger et pré-compilé de nettoyage HTML pour les chapitres de romans.
 * Supprime les balises HTML, scripts/styles et décode les entités en paragraphes propres.
 */
object NovelContentCleaner {

    private val SCRIPT_TAG_REGEX = Regex("(?is)<script.*?</script>")
    private val STYLE_TAG_REGEX = Regex("(?is)<style.*?</style>")
    private val LEADING_HEADER_REGEX = Regex("""^\s*<h[1-6][^>]*>(.*?)</h[1-6]>""", RegexOption.IGNORE_CASE)
    private val BR_TAG_REGEX = Regex("(?i)<br\\s*/?>")
    private val CLOSING_BLOCK_REGEX = Regex("(?i)</(?:p|div|h[1-6]|li|tr|article|section)>")
    private val OPENING_BLOCK_REGEX = Regex("(?i)<(?:p|div|h[1-6]|li|tr|article|section)[^>]*>")
    private val ANY_HTML_TAG_REGEX = Regex("<[^>]+>")
    private val MULTI_NEWLINE_REGEX = Regex("""\n{2,}""")

    fun cleanToPlainText(
        rawText: String,
        novelTitle: String? = null
    ): String {
        val paragraphs = formatToParagraphs(rawText, novelTitle)
        return paragraphs.joinToString("\n\n")
    }

    fun formatToParagraphs(
        rawText: String,
        novelTitle: String? = null
    ): List<String> {
        if (rawText.isBlank()) return emptyList()

        var text = rawText.trim()

        // 1. Supprimer scripts et styles éventuels
        text = SCRIPT_TAG_REGEX.replace(text, "")
        text = STYLE_TAG_REGEX.replace(text, "")

        // 2. Retirer un éventuel titre d'en-tête redondant
        val hMatch = LEADING_HEADER_REGEX.find(text)
        if (hMatch != null) {
            val headerText = ANY_HTML_TAG_REGEX.replace(hMatch.groupValues[1], "").trim()
            if (novelTitle != null && headerText.equals(novelTitle.trim(), ignoreCase = true)) {
                text = text.substring(hMatch.range.last + 1).trim()
            } else if (novelTitle == null || headerText.contains("Roman ", ignoreCase = true)) {
                text = text.substring(hMatch.range.last + 1).trim()
            }
        }

        // 3. Convertir les sauts de ligne et blocs HTML en retours à la ligne
        text = BR_TAG_REGEX.replace(text, "\n")
        text = CLOSING_BLOCK_REGEX.replace(text, "\n\n")
        text = OPENING_BLOCK_REGEX.replace(text, "\n")

        // 4. Supprimer les balises HTML restantes
        text = ANY_HTML_TAG_REGEX.replace(text, "")

        // 5. Décoder les entités HTML (&nbsp;, &eacute;, &#39;, &amp;, etc.)
        text = Parser.unescapeEntities(text, false).replace('\u00A0', ' ')

        // 6. Découper en paragraphes propres
        val rawParagraphs = MULTI_NEWLINE_REGEX.split(text)
        val result = ArrayList<String>(rawParagraphs.size)

        for (p in rawParagraphs) {
            val trimmed = p.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            if (trimmed.isNotBlank()) {
                result.add(trimmed)
            }
        }

        // Supprimer un premier paragraphe identique au titre du roman
        if (result.isNotEmpty() && novelTitle != null) {
            if (result.first().trim().equals(novelTitle.trim(), ignoreCase = true)) {
                result.removeAt(0)
            }
        }

        return result
    }

    fun extractCleanStoryFromDoc(
        doc: Document,
        chapterUrl: String? = null,
        novelTitle: String? = null
    ): String {
        val container: Element = when {
            chapterUrl?.contains("novelfrance.fr") == true -> {
                doc.select(".chapter-content, #chapter-content, [data-paragraph-id]").firstOrNull()?.parent()
                    ?: doc.select(".chapter-content, #chapter-content").firstOrNull()
            }
            chapterUrl?.contains("purrfiction.io") == true -> {
                doc.select(".chapter-body, .reading-content, .story-text").firstOrNull()
            }
            chapterUrl?.contains("soreyawari.com") == true -> {
                doc.select(".entry-content").firstOrNull()
            }
            chapterUrl?.contains("trad-index.com") == true -> {
                doc.select(".chapter-content, div.prose, main, article, #content").firstOrNull()
            }
            chapterUrl?.contains("chireads.com") == true -> {
                doc.select("#content, .reading-content, .text-left, .entry-content_wrap").firstOrNull()
            }
            chapterUrl?.contains("royalroad.com") == true -> {
                doc.select(".chapter-inner, .chapter-content").firstOrNull()
            }
            chapterUrl?.contains("wuxiaworld.com") == true -> {
                doc.select(".chapter-content, .fr-view, #chapter-content").firstOrNull()
            }
            chapterUrl?.contains("69shuba.tw") == true -> {
                doc.select(".txtnav, #chaptercontent, .read-content, .content").firstOrNull()
            }
            chapterUrl?.contains("uukanshu.cc") == true -> {
                doc.select(".readcotent, .readcontent, #content, #BookText").firstOrNull()
            }
            chapterUrl?.contains("sobqg.com") == true -> {
                doc.select("#TextContent #artWrap, #TextContent, .read-content, #content").firstOrNull()
            }
            chapterUrl?.contains("biquge.tw") == true -> {
                doc.select("#content, #chaptercontent, .readcontent, .readcotent, #BookText").firstOrNull()
            }
            chapterUrl?.contains("cyrisia.com") == true -> {
                doc.select("article#ch-text, article.ch-text, main.ch-page article, main.ch-page").firstOrNull()
            }
            else -> {
                doc.select(
                    ".reading-content, .chapter-inner, .chapter-content, #chapter-content, .chapter-body, " +
                        ".entry-content, .text-left, .story-text, .txtnav, .readcotent, #TextContent, article, #content"
                ).firstOrNull()
            }
        } ?: doc.body() ?: return ""

        val cloned = container.clone()
        cloned.select("script, style, iframe, form, nav, footer, .sharedaddy, .ads, .chapter-nav").remove()

        val textBlocks = cloned.select("p.narration, p.dialogue, p.game-badge, p, div.prose p, [data-paragraph-id]")
        if (textBlocks.isNotEmpty()) {
            val sb = StringBuilder()
            for (p in textBlocks) {
                val pText = p.text().trim()
                if (pText.isNotBlank()) {
                    sb.append(pText).append("\n\n")
                }
            }
            return cleanToPlainText(sb.toString(), novelTitle)
        }

        return cleanToPlainText(cloned.html(), novelTitle)
    }

    fun cleanChapterContent(rawText: String, novelTitle: String? = null): String {
        return cleanToPlainText(rawText, novelTitle)
    }
}
