package com.nahrahviing.lecteurnovel.data.util

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Calcule une pagination dynamique adaptée aux dimensions de la zone de lecture,
 * à la taille de police et à l'interligne, ainsi que le temps de lecture restant estimé.
 */
object ReaderPaginationHelper {

    private const val AVERAGE_WORDS_PER_MINUTE = 220

    /**
     * Estime le nombre maximal de lignes par page selon la hauteur disponible, la police et l'interligne,
     * puis regroupe les paragraphes en pages équilibrées sans débordement excessif.
     */
    fun paginateParagraphs(
        paragraphs: List<String>,
        viewportWidthDp: Float,
        viewportHeightDp: Float,
        fontSizeSp: Float,
        lineHeightMultiplier: Float
    ): List<List<Pair<Int, String>>> {
        if (paragraphs.isEmpty()) return emptyList()

        val effectiveWidth = max(200f, viewportWidthDp)
        val effectiveHeight = max(280f, viewportHeightDp)
        val safeFontSize = fontSizeSp.coerceIn(12f, 34f)
        val safeLineHeight = lineHeightMultiplier.coerceIn(1.1f, 2.6f)

        // Largeur moyenne d'un caractère ≈ 0.54 * fontSizeSp
        val charsPerLine = max(20, (effectiveWidth / (safeFontSize * 0.54f)).roundToInt())
        val lineHeightDp = safeFontSize * safeLineHeight
        val maxLinesPerPage = max(6, (effectiveHeight / lineHeightDp).toInt() - 1)
        val paragraphGapLines = 0.65f

        val pages = mutableListOf<List<Pair<Int, String>>>()
        var currentPage = mutableListOf<Pair<Int, String>>()
        var usedLines = 0f

        paragraphs.forEachIndexed { index, paragraph ->
            val estimatedLines = estimateParagraphLines(paragraph, charsPerLine)
            if (currentPage.isNotEmpty() && usedLines + estimatedLines > maxLinesPerPage) {
                pages.add(currentPage)
                currentPage = mutableListOf()
                usedLines = 0f
            }
            currentPage.add(index to paragraph)
            usedLines += estimatedLines + paragraphGapLines
        }

        if (currentPage.isNotEmpty()) {
            pages.add(currentPage)
        }
        return pages
    }

    private fun estimateParagraphLines(text: String, charsPerLine: Int): Float {
        val explicitLines = text.split('\n')
        var total = 0
        for (line in explicitLines) {
            total += max(1, ceil(line.length.toDouble() / charsPerLine.toDouble()).toInt())
        }
        return total.toFloat()
    }

    /**
     * Estime le temps de lecture restant en minutes à partir du paragraphe courant.
     */
    fun estimateRemainingMinutes(paragraphs: List<String>, currentParagraphIndex: Int): Int {
        if (paragraphs.isEmpty()) return 0
        val start = currentParagraphIndex.coerceIn(0, paragraphs.lastIndex)
        var wordCount = 0
        for (i in start until paragraphs.size) {
            wordCount += countWords(paragraphs[i])
        }
        if (wordCount == 0) return 0
        return max(1, ceil(wordCount.toDouble() / AVERAGE_WORDS_PER_MINUTE.toDouble()).toInt())
    }

    private fun countWords(text: String): Int {
        var words = 0
        var inWord = false
        for (c in text) {
            if (c.isWhitespace()) {
                inWord = false
            } else if (!inWord) {
                inWord = true
                words++
            }
        }
        return words
    }
}
