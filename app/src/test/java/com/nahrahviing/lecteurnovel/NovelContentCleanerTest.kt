package com.nahrahviing.lecteurnovel

import com.nahrahviing.lecteurnovel.data.util.NovelContentCleaner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelContentCleanerTest {

    @Test
    fun formatToParagraphs_stripsHtmlScriptsStylesAndDecodesEntities() {
        val html = """
            <style>.hidden { display: none; }</style>
            <script>alert('xss');</script>
            <h1>Mon Roman</h1>
            <p class="narration">L&apos;aube s&eacute;tira sur la vall&eacute;e &amp; dissipa la brume.</p>
            <p>Un&nbsp;vent frais soufflait.</p>
        """.trimIndent()

        val paragraphs = NovelContentCleaner.formatToParagraphs(
            rawText = html,
            novelTitle = "Mon Roman"
        )

        assertEquals(2, paragraphs.size)
        assertFalse(paragraphs.any { it.contains("alert") || it.contains("display") })
        assertFalse(paragraphs.any { it.equals("Mon Roman", ignoreCase = true) })
        assertEquals("L'aube sétira sur la vallée & dissipa la brume.", paragraphs[0])
        assertEquals("Un vent frais soufflait.", paragraphs[1])
    }

    @Test
    fun cleanToPlainText_joinsParagraphsWithDoubleNewline() {
        val raw = "<p>Premier paragraphe.</p><p>Second paragraphe.</p>"
        val clean = NovelContentCleaner.cleanToPlainText(raw)
        assertEquals("Premier paragraphe.\n\nSecond paragraphe.", clean)
    }

    @Test
    fun formatToParagraphs_returnsEmptyListForBlankInput() {
        assertTrue(NovelContentCleaner.formatToParagraphs("   \n\t  ").isEmpty())
    }
}
