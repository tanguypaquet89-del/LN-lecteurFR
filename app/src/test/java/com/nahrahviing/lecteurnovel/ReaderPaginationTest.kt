package com.nahrahviing.lecteurnovel

import com.nahrahviing.lecteurnovel.data.util.ReaderPaginationHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPaginationTest {

    @Test
    fun paginateParagraphs_producesMorePagesForLargerFontSize() {
        val paragraphs = List(25) { idx ->
            "Paragraphe numéro $idx contenant suffisamment de texte narratif pour occuper plusieurs lignes à l'écran lors de la lecture."
        }

        val smallFontPages = ReaderPaginationHelper.paginateParagraphs(
            paragraphs = paragraphs,
            viewportWidthDp = 360f,
            viewportHeightDp = 640f,
            fontSizeSp = 14f,
            lineHeightMultiplier = 1.4f
        )

        val largeFontPages = ReaderPaginationHelper.paginateParagraphs(
            paragraphs = paragraphs,
            viewportWidthDp = 360f,
            viewportHeightDp = 640f,
            fontSizeSp = 26f,
            lineHeightMultiplier = 2.0f
        )

        assertTrue(smallFontPages.isNotEmpty())
        assertTrue(largeFontPages.size > smallFontPages.size)
        assertEquals(paragraphs.size, largeFontPages.flatten().size)
    }

    @Test
    fun estimateRemainingMinutes_decreasesAsReaderProgresses() {
        val paragraphs = List(10) {
            List(55) { "mot" }.joinToString(" ")
        }

        val atStart = ReaderPaginationHelper.estimateRemainingMinutes(paragraphs, 0)
        val atMid = ReaderPaginationHelper.estimateRemainingMinutes(paragraphs, 5)
        val atEnd = ReaderPaginationHelper.estimateRemainingMinutes(paragraphs, 9)

        assertTrue(atStart > atMid)
        assertTrue(atMid >= atEnd)
        assertEquals(1, atEnd)
        assertEquals(0, ReaderPaginationHelper.estimateRemainingMinutes(emptyList(), 0))
    }
}
