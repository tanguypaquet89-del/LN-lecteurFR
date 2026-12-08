package com.nahrahviing.lecteurnovel

import com.nahrahviing.lecteurnovel.data.epub.EpubImporter
import com.nahrahviing.lecteurnovel.data.epub.EpubSiteDetector
import com.nahrahviing.lecteurnovel.data.network.AnubisSolver
import com.nahrahviing.lecteurnovel.data.network.parsers.CyrisiaParser
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubImporterAndParsersTest {

    @Test
    fun epubImporter_parsesEpub3WithNavCoverAndChapters() {
        val tempFile = File.createTempFile("test_ln_", ".epub")
        try {
            val fakeJpeg = ByteArray(256) { if (it == 0) 0xFF.toByte() else if (it == 1) 0xD8.toByte() else 0x20 }
            ZipOutputStream(FileOutputStream(tempFile)).use { zip ->
                zip.putNextEntry(ZipEntry("META-INF/container.xml"))
                zip.write(
                    """<?xml version="1.0"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles>
                        <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                      </rootfiles>
                    </container>""".toByteArray()
                )
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
                zip.write(
                    """<?xml version="1.0" encoding="utf-8"?>
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                        <dc:title>Mushoku Tensei: Jobless Reincarnation Vol. 1</dc:title>
                        <dc:creator>Rifujin na Magonote</dc:creator>
                        <dc:description>A 34-year-old NEET gets reincarnated into a world of sword and sorcery.</dc:description>
                        <dc:subject>Fantasy</dc:subject>
                        <dc:subject>Isekai</dc:subject>
                        <dc:language>en</dc:language>
                      </metadata>
                      <manifest>
                        <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                        <item id="cover-img" href="images/cover.jpg" media-type="image/jpeg" properties="cover-image"/>
                        <item id="cover" href="text/cover.xhtml" media-type="application/xhtml+xml"/>
                        <item id="ch1" href="text/ch01.xhtml" media-type="application/xhtml+xml"/>
                        <item id="ch2" href="text/ch02.xhtml" media-type="application/xhtml+xml"/>
                      </manifest>
                      <spine>
                        <itemref idref="cover"/>
                        <itemref idref="ch1"/>
                        <itemref idref="ch2"/>
                      </spine>
                    </package>""".toByteArray()
                )
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("OEBPS/images/cover.jpg"))
                zip.write(fakeJpeg)
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("OEBPS/nav.xhtml"))
                zip.write(
                    """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                      <body>
                        <nav epub:type="toc">
                          <ol>
                            <li><a href="text/ch01.xhtml">Prologue: A Fresh Start</a></li>
                            <li><a href="text/ch02.xhtml">Chapter 1: A New World</a></li>
                          </ol>
                        </nav>
                      </body>
                    </html>""".toByteArray()
                )
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("OEBPS/text/cover.xhtml"))
                zip.write("<html><body><img src='../images/cover.jpg'/></body></html>".toByteArray())
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("OEBPS/text/ch01.xhtml"))
                zip.write(
                    """<html><body>
                      <h1>Prologue: A Fresh Start</h1>
                      <p>When I opened my eyes, I saw a wooden ceiling above me.</p>
                      <p>Everything felt strangely warm and unfamiliar.</p>
                    </body></html>""".toByteArray()
                )
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("OEBPS/text/ch02.xhtml"))
                zip.write(
                    """<html><body>
                      <h2>Chapter 1: A New World</h2>
                      <p>Magic was real in this world, and I intended to master it.</p>
                      <p>My journey as Rudeus Greyrat had just begun.</p>
                    </body></html>""".toByteArray()
                )
                zip.closeEntry()
            }

            val parsed = EpubImporter.parseEpubFile(tempFile, fallbackTitle = "Fallback")
            assertEquals("Mushoku Tensei: Jobless Reincarnation Vol. 1", parsed.title)
            assertEquals("Rifujin na Magonote", parsed.author)
            assertEquals("en", parsed.language)
            assertEquals(listOf("Fantasy", "Isekai"), parsed.genres)
            assertNotNull(parsed.coverBytes)
            assertEquals("jpg", parsed.coverExtension)
            assertEquals(2, parsed.chapters.size)
            assertEquals("Prologue: A Fresh Start", parsed.chapters[0].title)
            assertTrue(parsed.chapters[0].content.contains("wooden ceiling"))
            assertEquals("Chapter 1: A New World", parsed.chapters[1].title)
            assertTrue(parsed.chapters[1].content.contains("Rudeus Greyrat"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun anubisSolver_solvesSha256ProofOfWork() {
        val html = """
            <html><body>
            <script id="anubis_challenge" type="application/json">
            {"rules":{"algorithm":"fast","difficulty":3},"challenge":{"id":"test-id-123","randomData":"deadbeefcafe"}}
            </script>
            </body></html>
        """.trimIndent()
        assertTrue(AnubisSolver.isAnubisChallenge(html))

        val solution = AnubisSolver.solveProofOfWork(
            """{"rules":{"algorithm":"fast","difficulty":3},"challenge":{"id":"test-id-123","randomData":"deadbeefcafe"}}"""
        )
        assertNotNull(solution)
        assertEquals("test-id-123", solution!!.id)
        assertTrue("Expected hash starting with 000, got ${solution.hashHex}", solution.hashHex.startsWith("000"))
    }

    @Test
    fun cyrisiaParser_detectsUrlsAndExtractsWebNovelChaptersAndText() {
        val parser = CyrisiaParser()
        assertTrue(parser.canParse("https://cyrisia.com/series/Shadow%20Slave"))
        assertTrue(parser.isNovelUrl("https://cyrisia.com/series/Shadow%20Slave"))
        assertFalse(parser.isNovelUrl("https://cyrisia.com/"))
        assertFalse(parser.isNovelUrl("https://cyrisia.com/read/Shadow%20Slave/00001.txt"))

        val seriesHtml = """
            <html><body>
            <h1>Shadow Slave</h1>
            <script type="application/json" id="ch-data">
            {"series":"Shadow Slave","rows":[
              ["00001 - Chapter 1: Nightmare Begins.txt","Chapter 1: Nightmare Begins","Feb 22, 2023"],
              ["00002 - Chapter 2: First Trial.txt","Chapter 2: First Trial","Feb 22, 2023"]
            ]}
            </script>
            </body></html>
        """.trimIndent()

        val chapters = parser.extractWebNovelChaptersFromHtml(seriesHtml, "https://cyrisia.com/series/Shadow%20Slave")
        assertEquals(2, chapters.size)
        assertEquals("Chapter 1: Nightmare Begins", chapters[0].title)
        assertTrue(chapters[0].url.contains("cyrisia.com/read/Shadow%20Slave/"))

        val chapterHtml = """
            <html><body>
            <main class="ch-page">
              <h1>Chapter 1: Nightmare Begins</h1>
              <article class="ch-text" id="ch-text">
                <p>A shabby-looking young man walked through the cold rain.</p>
                <p>The Nightmare Spell had chosen him.</p>
              </article>
            </main>
            </body></html>
        """.trimIndent()
        val text = parser.extractChapterTextFromHtml(chapterHtml, "Shadow Slave")
        assertTrue(text.contains("shabby-looking young man"))
        assertTrue(text.contains("Nightmare Spell"))
    }

    @Test
    fun epubSiteDetector_detectsElscioneFolderAndSortsVolumesNaturally() {
        val elscioneHtml = """
            <html><body>
            <ul id="items">
              <li class="item"><a href="/Officially%20Translated%20Light%20Novels/Mushoku%20Tensei/Mushoku%20Tensei%20-%20Volume%2010.epub">Mushoku Tensei - Volume 10.epub</a><span class="size">21.4 MB</span></li>
              <li class="item"><a href="/Officially%20Translated%20Light%20Novels/Mushoku%20Tensei/Mushoku%20Tensei%20-%20Volume%202.epub">Mushoku Tensei - Volume 2.epub</a><span class="size">18.2 MB</span></li>
              <li class="item"><a href="/Officially%20Translated%20Light%20Novels/Mushoku%20Tensei/Mushoku%20Tensei%20-%20Volume%201.epub">Mushoku Tensei - Volume 1.epub</a><span class="size">19.0 MB</span></li>
            </ul>
            </body></html>
        """.trimIndent()

        val collection = EpubSiteDetector.detectElscioneFolder(
            url = "https://server.elscione.com/Officially%20Translated%20Light%20Novels/Mushoku%20Tensei/",
            html = elscioneHtml
        )
        assertNotNull(collection)
        assertEquals("Mushoku Tensei", collection!!.seriesTitle)
        assertEquals(3, collection.volumes.size)
        assertEquals("Mushoku Tensei - Volume 1", collection.volumes[0].title)
        assertEquals("Mushoku Tensei - Volume 2", collection.volumes[1].title)
        assertEquals("Mushoku Tensei - Volume 10", collection.volumes[2].title)
        assertNotNull(collection.volumes[0].sizeBytes)
        assertTrue(collection.volumes[0].sizeBytes!! > 18_000_000L)
    }

    @Test
    fun epubSiteDetector_detectsRanobeReaderAndNovelPages() {
        val ranobeReaderHtml = """
            <html><body>
            <header>
              <div>
                <a href="https://staging.ranobe.app/novel/9708">Back</a>
                <div>
                  <p>Reborn as a Space Mercenary: I Woke Up Piloting the Strongest Starship! Vol. 1</p>
                  <p>Reborn as a Space Mercenary: I Woke Up Piloting the Strongest Starship!</p>
                </div>
              </div>
            </header>
            <div id="epubjs-container-123" class="epub-container"></div>
            </body></html>
        """.trimIndent()

        val readerCollection = EpubSiteDetector.detectRanobe(
            url = "https://staging.ranobe.app/reader/26670",
            html = ranobeReaderHtml,
            sniffedEpubUrl = "https://cdn.ranobe.app/books/26670.epub?token=abc"
        )
        assertNotNull(readerCollection)
        assertEquals(
            "Reborn as a Space Mercenary: I Woke Up Piloting the Strongest Starship!",
            readerCollection!!.seriesTitle
        )
        assertEquals("https://staging.ranobe.app/novel/9708", readerCollection.sourceUrl)
        assertEquals(1, readerCollection.volumes.size)
        assertEquals(
            "https://cdn.ranobe.app/books/26670.epub?token=abc",
            readerCollection.volumes[0].directDownloadUrl
        )
        assertFalse(readerCollection.volumes[0].isReaderPage)

        val ranobeNovelHtml = """
            <html><body>
            <main>
              <h1>Reborn as a Space Mercenary</h1>
              <img src="https://staging.ranobe.app/covers/9708.jpg"/>
              <p>A space adventure light novel about a pilot waking up inside his favorite game's starship with a massive cargo bay.</p>
              <a href="/reader/28395">Volume 2</a>
              <a href="/reader/26670">Volume 1</a>
            </main>
            </body></html>
        """.trimIndent()

        val novelCollection = EpubSiteDetector.detectRanobe(
            url = "https://staging.ranobe.app/novel/9708",
            html = ranobeNovelHtml
        )
        assertNotNull(novelCollection)
        assertEquals("Reborn as a Space Mercenary", novelCollection!!.seriesTitle)
        assertEquals(2, novelCollection.volumes.size)
        assertEquals("Volume 1", novelCollection.volumes[0].title)
        assertEquals("https://staging.ranobe.app/reader/26670", novelCollection.volumes[0].url)
        assertEquals("Volume 2", novelCollection.volumes[1].title)
    }

    @Test
    fun webViewHtmlFetcher_identifiesLikelyEpubAssetUrls() {
        assertTrue(WebViewHtmlFetcher.isLikelyEpubAssetUrl("https://server.elscione.com/LN/Book%201.epub"))
        assertTrue(WebViewHtmlFetcher.isLikelyEpubAssetUrl("https://cyrisia.com/bibi-bookshelf/Mushoku/Vol1.epub"))
        assertTrue(
            WebViewHtmlFetcher.isLikelyEpubAssetUrl(
                "https://staging.ranobe.app/api/volumes/26670/epub",
                "https://staging.ranobe.app/reader/26670"
            )
        )
        assertFalse(WebViewHtmlFetcher.isLikelyEpubAssetUrl("https://cyrisia.com/read/Mushoku/Vol1.epub"))
        assertFalse(WebViewHtmlFetcher.isLikelyEpubAssetUrl("https://staging.ranobe.app/_next/static/chunks/app.js"))
        assertFalse(WebViewHtmlFetcher.isLikelyEpubAssetUrl("https://staging.ranobe.app/api/auth/session", "https://staging.ranobe.app/reader/26670"))
    }
}
