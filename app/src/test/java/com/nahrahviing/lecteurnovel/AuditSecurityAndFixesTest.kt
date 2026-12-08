package com.nahrahviing.lecteurnovel

import com.nahrahviing.lecteurnovel.data.backup.BackupManager
import com.nahrahviing.lecteurnovel.data.epub.EpubImporter
import com.nahrahviing.lecteurnovel.data.local.ChapterEntity
import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicNovelParser
import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicParserManager
import com.nahrahviing.lecteurnovel.worker.TranslationWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AuditSecurityAndFixesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- BackupManager path confinement ---

    @Test
    fun backupPathValidation_acceptsFilesInsideAllowedDirs() {
        val allowed = tempFolder.newFolder("epubs")
        val nested = File(allowed, "series/vol1.epub")
        assertTrue(BackupManager.isPathWithinAllowedDirs(nested.absolutePath, listOf(allowed)))
    }

    @Test
    fun backupPathValidation_rejectsTraversalAndOutsidePaths() {
        val allowed = tempFolder.newFolder("epubs")
        val sibling = tempFolder.newFolder("epubs_evil")
        val traversal = File(allowed, "../epubs_evil/secret.db")
        val siblingFile = File(sibling, "book.epub")

        assertFalse(BackupManager.isPathWithinAllowedDirs(null, listOf(allowed)))
        assertFalse(BackupManager.isPathWithinAllowedDirs("   ", listOf(allowed)))
        assertFalse(BackupManager.isPathWithinAllowedDirs(allowed.absolutePath, listOf(allowed)))
        assertFalse(BackupManager.isPathWithinAllowedDirs(traversal.path, listOf(allowed)))
        assertFalse(BackupManager.isPathWithinAllowedDirs(siblingFile.absolutePath, listOf(allowed)))
        assertFalse(BackupManager.isPathWithinAllowedDirs("/etc/passwd", listOf(allowed)))
    }

    // --- EpubImporter zip-bomb / decompression bounds ---

    private fun buildMinimalEpub(
        targetFile: File,
        chapters: List<Pair<String, String>>
    ) {
        ZipOutputStream(FileOutputStream(targetFile)).use { zos ->
            fun put(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            put("mimetype", "application/epub+zip")
            put(
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>""".trimIndent()
            )

            val manifestItems = chapters.mapIndexed { idx, _ ->
                """<item id="ch$idx" href="ch$idx.xhtml" media-type="application/xhtml+xml"/>"""
            }.joinToString("\n")
            val spineItems = chapters.indices.joinToString("\n") { idx ->
                """<itemref idref="ch$idx"/>"""
            }
            put(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Test Novel</dc:title>
                    <dc:creator>Test Author</dc:creator>
                  </metadata>
                  <manifest>$manifestItems</manifest>
                  <spine>$spineItems</spine>
                </package>""".trimIndent()
            )

            chapters.forEachIndexed { idx, (title, body) ->
                put(
                    "OEBPS/ch$idx.xhtml",
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <html xmlns="http://www.w3.org/1999/xhtml">
                      <head><title>$title</title></head>
                      <body><h1>$title</h1><p>$body</p></body>
                    </html>""".trimIndent()
                )
            }
        }
    }

    @Test
    fun epubImporter_parsesValidSmallEpubWithinLimits() {
        val epub = File(tempFolder.root, "valid.epub")
        buildMinimalEpub(
            epub,
            listOf("Chapitre 1" to "Un paragraphe complet de lecture pour valider l'importation EPUB.")
        )

        val parsed = EpubImporter.parseEpubFile(
            epubFile = epub,
            maxEntryBytes = 64 * 1024,
            maxTotalBytes = 128 * 1024L
        )
        assertEquals("Test Novel", parsed.title)
        assertEquals(1, parsed.chapters.size)
    }

    @Test
    fun epubImporter_rejectsOversizedSingleEntry() {
        val epub = File(tempFolder.root, "bomb_entry.epub")
        val bigText = "A".repeat(40_000)
        buildMinimalEpub(epub, listOf("Chapitre 1" to bigText))

        try {
            EpubImporter.parseEpubFile(
                epubFile = epub,
                maxEntryBytes = 16 * 1024,
                maxTotalBytes = 256 * 1024L
            )
            fail("Expected IllegalArgumentException for oversized EPUB entry")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("trop volumineuse", ignoreCase = true))
        }
    }

    @Test
    fun epubImporter_rejectsOversizedCumulativeArchive() {
        val epub = File(tempFolder.root, "bomb_total.epub")
        val chunk = "B".repeat(12_000)
        buildMinimalEpub(
            epub,
            listOf(
                "Ch 1" to chunk,
                "Ch 2" to chunk,
                "Ch 3" to chunk,
                "Ch 4" to chunk
            )
        )

        try {
            EpubImporter.parseEpubFile(
                epubFile = epub,
                maxEntryBytes = 32 * 1024,
                maxTotalBytes = 30 * 1024L
            )
            fail("Expected IllegalArgumentException for oversized cumulative EPUB decompression")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("trop volumineuse", ignoreCase = true))
        }
    }

    // --- DynamicParserManager & DynamicNovelParser hardening ---

    @Test
    fun dynamicParser_validatesHttpsBaseUrlOnly() {
        assertTrue(DynamicParserManager.isValidParserBaseUrl("https://chireads.com"))
        assertTrue(DynamicParserManager.isValidParserBaseUrl("https://novelfrance.fr/novels"))

        assertFalse(DynamicParserManager.isValidParserBaseUrl("http://insecure.example.com"))
        assertFalse(DynamicParserManager.isValidParserBaseUrl("file:///etc/passwd"))
        assertFalse(DynamicParserManager.isValidParserBaseUrl("javascript:alert(1)"))
        assertFalse(DynamicParserManager.isValidParserBaseUrl("https://"))
        assertFalse(DynamicParserManager.isValidParserBaseUrl(""))
    }

    @Test
    fun dynamicParser_rejectsUnsafeRegexPatterns() {
        assertTrue(DynamicParserManager.isSafeRegexPattern("/novel/[a-z0-9-]+/?$"))
        assertFalse(DynamicParserManager.isSafeRegexPattern(""))
        assertFalse(DynamicParserManager.isSafeRegexPattern("a".repeat(300)))
        assertFalse(DynamicParserManager.isSafeRegexPattern("(a+)+$"))
        assertFalse(DynamicParserManager.isSafeRegexPattern("[unclosed"))
    }

    @Test
    fun dynamicParser_stripsSensitiveAndCrlfHeaders() {
        val input = mapOf(
            "Referer" to "https://example.com/",
            "Accept-Language" to "fr-FR,fr;q=0.9",
            "Host" to "evil.example",
            "Cookie" to "session=stolen",
            "Authorization" to "Bearer secret",
            "Proxy-Authorization" to "Basic abc",
            "Content-Length" to "999",
            "Transfer-Encoding" to "chunked",
            "X-Injected\r\nEvil" to "1",
            "X-Bad-Value" to "ok\r\nX-Evil: true"
        )
        val safe = DynamicNovelParser.filterSafeHeaders(input)
        assertEquals(
            mapOf(
                "Referer" to "https://example.com/",
                "Accept-Language" to "fr-FR,fr;q=0.9"
            ),
            safe
        )
    }

    // --- TranslationWorker 0-based positional slicing on 1-based chapters ---

    private fun sampleChapters(indices: IntRange): List<ChapterEntity> = indices.map { idx ->
        ChapterEntity(
            id = idx.toLong(),
            novelUrl = "https://example.com/novel",
            chapterIndex = idx,
            title = "Chapitre $idx",
            url = "https://example.com/novel/ch-$idx",
            content = "Contenu $idx"
        )
    }

    @Test
    fun translationWorker_selectTargetChapters_handlesOneBasedChaptersCorrectly() {
        val chapters = sampleChapters(1..5)

        val firstOnly = TranslationWorker.selectTargetChapters(chapters, startIndex = 0, requestedEndIndex = 0)
        assertEquals(listOf(1), firstOnly.map { it.chapterIndex })

        val range = TranslationWorker.selectTargetChapters(chapters, startIndex = 1, requestedEndIndex = 3)
        assertEquals(listOf(2, 3, 4), range.map { it.chapterIndex })

        val all = TranslationWorker.selectTargetChapters(chapters, startIndex = 0, requestedEndIndex = -1)
        assertEquals(listOf(1, 2, 3, 4, 5), all.map { it.chapterIndex })

        val clamped = TranslationWorker.selectTargetChapters(chapters, startIndex = 3, requestedEndIndex = 99)
        assertEquals(listOf(4, 5), clamped.map { it.chapterIndex })

        assertTrue(TranslationWorker.selectTargetChapters(chapters, startIndex = 10, requestedEndIndex = 12).isEmpty())
        assertTrue(TranslationWorker.selectTargetChapters(chapters, startIndex = 3, requestedEndIndex = 1).isEmpty())
    }

    @Test
    fun translationWorker_displayChapterNumber_neverShowsZeroOrOffByOne() {
        assertEquals(1, TranslationWorker.displayChapterNumber(0))
        assertEquals(1, TranslationWorker.displayChapterNumber(1))
        assertEquals(42, TranslationWorker.displayChapterNumber(42))
    }
}
