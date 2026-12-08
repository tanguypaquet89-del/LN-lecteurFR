package com.nahrahviing.lecteurnovel

import com.nahrahviing.lecteurnovel.data.network.parsers.BiqugeTwParser
import com.nahrahviing.lecteurnovel.data.network.parsers.ChiReadsParser
import com.nahrahviing.lecteurnovel.data.network.parsers.NovelFranceParser
import com.nahrahviing.lecteurnovel.data.network.parsers.ParserManager
import com.nahrahviing.lecteurnovel.data.network.parsers.PurrfictionParser
import com.nahrahviing.lecteurnovel.data.network.parsers.RoyalRoadParser
import com.nahrahviing.lecteurnovel.data.network.parsers.SixNineShubaParser
import com.nahrahviing.lecteurnovel.data.network.parsers.SoreyawariParser
import com.nahrahviing.lecteurnovel.data.network.parsers.TradIndexParser
import com.nahrahviing.lecteurnovel.data.network.parsers.UukanshuParser
import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicNovelParser
import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicParserConfig
import com.nahrahviing.lecteurnovel.data.search.ChiReadsCatalog
import com.nahrahviing.lecteurnovel.data.search.SupportedPlatforms
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class SiteParsersAuditFixesTest {

    @Test
    fun purrfiction_urlMatching_v5Chapters_and_aesDecryption_work() {
        val parser = PurrfictionParser()

        assertTrue(parser.isNovelUrl("https://purrfiction.io/book/2750"))
        assertTrue(parser.isNovelUrl("https://purrfiction.io/book/2750/"))
        assertTrue(parser.isNovelUrl("https://purrfiction.io/book/2750/la-cite-des-ombres"))
        assertFalse(parser.isNovelUrl("https://purrfiction.io/book/2750/chapter/26435"))
        assertFalse(parser.isNovelUrl("https://purrfiction.io/story/26435/FR"))
        assertFalse(parser.isNovelUrl("https://purrfiction.io/"))

        val v5Json = """
            [
              {"chapterId": 26436, "bookId": 2750, "chapterNumber": 2.0, "chapterName": "L'Aube", "free": true},
              {"chapterId": 26435, "bookId": 2750, "chapterNumber": 1.0, "chapterName": "Visite Nocturne", "free": true}
            ]
        """.trimIndent()
        val chapters = PurrfictionParser.parseV5ChaptersJson(v5Json, "2750")
        assertEquals(2, chapters.size)
        assertEquals("Chapitre 1 - Visite Nocturne", chapters[0].title)
        assertEquals("https://purrfiction.io/book/2750/chapter/26435", chapters[0].url)
        assertEquals("Chapitre 2 - L'Aube", chapters[1].title)

        // Chiffrer du HTML avec la clé/IV Purrfiction (AES-128-CBC) et vérifier le déchiffrement
        val plainHtml = "<p>La pluie tombait sur les toits d'ardoise.</p><p>Une silhouette apparut.</p>"
        val keyBytes = "Plz__contact__us".toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(keyBytes))
        val encryptedBase64 = Base64.getEncoder().encodeToString(cipher.doFinal(plainHtml.toByteArray(Charsets.UTF_8)))

        val v4Json = """{"chapterId":26435,"bookId":2750,"chapterName":"Visite Nocturne","chapterContent":"$encryptedBase64"}"""
        val extracted = PurrfictionParser.extractChapterTextFromApiJson(v4Json, "Mon Roman")
        assertNotNull(extracted)
        assertTrue(extracted!!.contains("La pluie tombait sur les toits d'ardoise."))
        assertTrue(extracted.contains("Une silhouette apparut."))
    }

    @Test
    fun soreyawari_detectsWordPressUrls_extractsToc_and_cleansChapters() {
        val parser = SoreyawariParser()

        assertTrue(parser.isNovelUrl("https://soreyawari.com/dd/"))
        assertTrue(parser.isNovelUrl("https://soreyawari.com/concernant-ma-reincarnation-en-slime/"))
        assertTrue(parser.isNovelUrl("https://soreyawari.com/liste-des-projets-en-cours/dco/"))
        assertFalse(parser.isNovelUrl("https://soreyawari.com/"))
        assertFalse(parser.isNovelUrl("https://soreyawari.com/2024/05/12/dd-chapitre-1/"))
        assertFalse(parser.isNovelUrl("https://soreyawari.com/dd/v1c3/"))
        assertFalse(parser.isNovelUrl("https://soreyawari.com/category/projets/"))
        assertFalse(parser.isNovelUrl("https://soreyawari.com/liste-des-projets-en-cours/"))

        val tocHtml = """
            <html><body>
              <aside class="sidebar">
                <a href="https://soreyawari.com/2025/01/01/autre-roman-chapitre-99/">Article Sidebar</a>
              </aside>
              <article>
                <h1 class="entry-title">Moi, quand je me réincarne en Slime</h1>
                <div class="entry-content">
                  <img src="https://soreyawari.com/wp-content/uploads/2024/slime.jpg" />
                  <p>Auteur : Fuse</p>
                  <p>Genres : Isekai, Fantasy, Aventure</p>
                  <p>Synopsis : Satoru Mikami est un salarié ordinaire réincarné en slime dans un monde fantastique.</p>
                  <ul>
                    <li><a href="https://soreyawari.com/concernant-ma-reincarnation-en-slime/slime-c0/">Prologue</a></li>
                    <li><a href="https://soreyawari.com/2024/02/10/slime-chapitre-1/">Chapitre 1 : Premiers pas</a></li>
                  </ul>
                  <div class="sharedaddy"><a href="https://soreyawari.com/concernant-ma-reincarnation-en-slime/?share=twitter">Twitter</a></div>
                </div>
              </article>
            </body></html>
        """.trimIndent()

        val novel = parser.parseNovelDocument(
            Jsoup.parse(tocHtml, "https://soreyawari.com/concernant-ma-reincarnation-en-slime/"),
            "https://soreyawari.com/concernant-ma-reincarnation-en-slime/"
        )
        assertNotNull(novel)
        assertEquals("Moi, quand je me réincarne en Slime", novel!!.title)
        assertEquals("Fuse", novel.author)
        assertEquals("https://soreyawari.com/wp-content/uploads/2024/slime.jpg", novel.coverUrl)
        assertTrue(novel.synopsis.contains("Satoru Mikami"))
        assertEquals(listOf("Isekai", "Fantasy", "Aventure"), novel.genres)
        assertEquals(2, novel.chapters.size)
        assertEquals("Prologue", novel.chapters[0].title)
        assertEquals("Chapitre 1 : Premiers pas", novel.chapters[1].title)

        val chapterHtml = """
            <html><body>
              <div class="entry-content">
                <p>Il ouvrit les yeux dans une grotte sombre.</p>
                <p>Une voix résonna dans son esprit.</p>
                <div class="sharedaddy"><p>Partager cet article</p></div>
                <div class="post-navigation"><p>Article précédent</p></div>
              </div>
            </body></html>
        """.trimIndent()
        val text = parser.extractChapterTextFromDoc(Jsoup.parse(chapterHtml), novel.title)
        assertTrue(text.contains("grotte sombre"))
        assertFalse(text.contains("Partager cet article"))
        assertFalse(text.contains("Article précédent"))
    }

    @Test
    fun tradIndex_extractsSynopsisGenresAuthor_and_prioritizesChapterContent() = runBlocking {
        val parser = TradIndexParser()
        val novelHtml = """
            <html><body>
              <h1>Cataclysmic Necromancer</h1>
              <img src="https://res.cloudinary.com/demo/image/upload/cover.jpg" alt="Couverture" />
              <p>Traduit par <a href="/team/nova-trad">NovaTrad</a></p>
              <a href="/genre/action">Action</a>
              <a href="/tag/necromancie">Nécromancie</a>
              <section>
                <h2 class="text-sm font-bold">Synopsis</h2>
                <p class="max-w-[66ch] text-[14.5px]">Un nécromancien réputé faible découvre une classe cachée redoutable.</p>
              </section>
              <a href="/oeuvre/cataclysmic-necromancer/chapitre/1"><span class="truncate">Chapitre 1 : L'Éveil</span></a>
              <a href="/oeuvre/cataclysmic-necromancer/chapitre/2"><span class="truncate">Chapitre 2 : La Crypte</span></a>
            </body></html>
        """.trimIndent()

        val novel = parser.extractNovel("https://trad-index.com/oeuvre/cataclysmic-necromancer", novelHtml)
        assertNotNull(novel)
        assertEquals("Cataclysmic Necromancer", novel!!.title)
        assertEquals("NovaTrad", novel.author)
        assertTrue(novel.synopsis.contains("nécromancien réputé faible"))
        assertEquals(listOf("Action", "Nécromancie"), novel.genres)
        assertEquals(2, novel.chapters.size)

        val chapterHtml = """
            <html><body>
              <article>
                <div class="chapter-content">
                  <p>Les squelettes se levèrent en silence.</p>
                </div>
                <footer><p>Commentaires des lecteurs</p></footer>
              </article>
            </body></html>
        """.trimIndent()
        val text = parser.extractChapterTextFromDoc(Jsoup.parse(chapterHtml), novel.title)
        assertEquals("Les squelettes se levèrent en silence.", text)
    }

    @Test
    fun royalRoad_extractsAllWindowChapters_avoidsSynopsisDuplication_and_stripsAntiScrapingCss() {
        val parser = RoyalRoadParser()

        assertTrue(parser.isNovelUrl("https://www.royalroad.com/fiction/21220/mother-of-learning"))
        assertTrue(parser.isNovelUrl("https://www.royalroad.com/fiction/21220"))
        assertFalse(parser.isNovelUrl("https://www.royalroad.com/fiction/21220/mother-of-learning/chapter/301778/1-good-morning-brother"))
        assertFalse(parser.isNovelUrl("https://www.royalroad.com/fictions/best-rated"))
        assertTrue(ParserManager.isNovelPage("https://www.royalroad.com/fiction/21220/mother-of-learning"))

        val novelHtml = """
            <html><body>
              <div class="fic-header">
                <img class="thumbnail" src="https://www.royalroadcdn.com/public/covers-large/21220.jpg" />
                <h1>Mother of Learning</h1>
                <h4><span>by <a href="/profile/123">nobody103</a></span></h4>
              </div>
              <div class="description">
                <div class="hidden-content">Zorian is a teenage mage caught in a month-long time loop.</div>
              </div>
              <span class="tags"><a class="fiction-tag" href="/fictions/search?tagsAdd=fantasy">Fantasy</a></span>
              <table id="chapters"><tbody>
                <tr><td><a href="/fiction/21220/mother-of-learning/chapter/301778/1-good-morning">1. Good Morning</a></td></tr>
              </tbody></table>
              <script>
                window.chapters = [
                  {"id": 301778, "title": "1. Good Morning", "url": "/fiction/21220/mother-of-learning/chapter/301778/1-good-morning"},
                  {"id": 301779, "title": "2. Cyoria", "url": "/fiction/21220/mother-of-learning/chapter/301779/2-cyoria"},
                  {"id": 301780, "title": "3. The Academy", "url": "/fiction/21220/mother-of-learning/chapter/301780/3-the-academy"}
                ];
              </script>
            </body></html>
        """.trimIndent()

        val novel = parser.parseNovelDocument(
            Jsoup.parse(novelHtml, "https://www.royalroad.com/fiction/21220/mother-of-learning"),
            "https://www.royalroad.com/fiction/21220/mother-of-learning"
        )
        assertNotNull(novel)
        assertEquals("Mother of Learning", novel!!.title)
        assertEquals("nobody103", novel.author)
        assertEquals("Zorian is a teenage mage caught in a month-long time loop.", novel.synopsis)
        assertEquals(3, novel.chapters.size)
        assertEquals("https://www.royalroad.com/fiction/21220/mother-of-learning/chapter/301780/3-the-academy", novel.chapters[2].url)

        val chapterHtml = """
            <html>
            <head>
              <style>
                .cn8a7b6c { display: none; speak: never; }
              </style>
            </head>
            <body>
              <div class="chapter-inner chapter-content">
                <p>Zorian woke up to his little sister jumping on his bed.</p>
                <p class="cn8a7b6c">This story has been unlawfully obtained without the author's consent.</p>
                <div style="display: none">Stolen from Royal Road.</div>
                <table><tr><td>Level 12 Mage</td></tr></table>
              </div>
            </body></html>
        """.trimIndent()
        val text = RoyalRoadParser.extractCleanChapterFromDoc(Jsoup.parse(chapterHtml), "Mother of Learning")
        assertTrue(text.contains("Zorian woke up"))
        assertTrue(text.contains("Level 12 Mage"))
        assertFalse(text.contains("unlawfully obtained"))
        assertFalse(text.contains("Stolen from Royal Road"))
    }

    @Test
    fun novelFrance_and_chiReads_isNovelUrl_rejectNonNovelRoutes() {
        val nf = NovelFranceParser()
        assertTrue(nf.isNovelUrl("https://novelfrance.fr/novel/shadow-slave"))
        assertTrue(nf.isNovelUrl("https://novelfrance.fr/novel/shadow-slave/"))
        assertFalse(nf.isNovelUrl("https://novelfrance.fr/novel/shadow-slave/prologue"))
        assertFalse(nf.isNovelUrl("https://novelfrance.fr/novel/shadow-slave/chapitre-1"))
        assertFalse(nf.isNovelUrl("https://novelfrance.fr/browse"))

        val cr = ChiReadsParser()
        assertTrue(cr.isNovelUrl("https://chireads.com/category/translatedtales/super-gene/"))
        assertFalse(cr.isNovelUrl("https://chireads.com/category/chiviews/litterature-chinoise-en-ligne/"))
        assertFalse(cr.isNovelUrl("https://chireads.com/category/translatedtales/"))
    }

    @Test
    fun chineseParsers_filterCrossBookLinks_and_biqugeTwHandlesShortDuPathSafely() = runBlocking {
        // BiqugeTw /du/123 must not throw IndexOutOfBoundsException
        val bqg = BiqugeTwParser()
        val shortDuHtml = """
            <html><body>
              <div id="info"><h1>测试书</h1></div>
              <div id="list"><dl><dd><a href="https://www.biquge.tw/du/123/1.html">第一章</a></dd></dl></div>
            </body></html>
        """.trimIndent()
        bqg.extractNovel("https://www.biquge.tw/du/123", shortDuHtml)

        // SixNineShuba should exclude chapters belonging to a different bookId (99999 != 51234)
        val shuba = SixNineShubaParser()
        val mixedShubaHtml = """
            <html><body>
              <div class="booknav2"><h1>主书</h1></div>
              <div id="catalog">
                <ul>
                  <li><a href="https://69shuba.tw/txt/51234/1001">第一章 正确</a></li>
                  <li><a href="https://69shuba.tw/txt/99999/2001">推荐小说第一章</a></li>
                </ul>
              </div>
            </body></html>
        """.trimIndent()
        val shubaNovel = shuba.extractNovel("https://69shuba.tw/book/51234/", mixedShubaHtml)
        assertNotNull(shubaNovel)
        assertEquals(1, shubaNovel!!.chapters.size)
        assertEquals("第一章 正确", shubaNovel.chapters[0].title)

        // Uukanshu should exclude chapters belonging to a different bookId
        val uu = UukanshuParser()
        val mixedUuHtml = """
            <html><body>
              <div class="bookinfo"><h1>凡人</h1></div>
              <div id="list"><dl>
                <dt>正文</dt>
                <dd><a href="https://uukanshu.cc/book/18893/101.html">第一章 正文</a></dd>
                <dd><a href="https://uukanshu.cc/book/77777/999.html">其他书章节</a></dd>
              </dl></div>
            </body></html>
        """.trimIndent()
        val uuNovel = uu.extractNovel("https://uukanshu.cc/book/18893/", mixedUuHtml)
        assertNotNull(uuNovel)
        assertEquals(1, uuNovel!!.chapters.size)
        assertEquals("第一章 正文", uuNovel.chapters[0].title)
    }

    @Test
    fun dynamicNovelParser_selectsFirstMatchingGroup_and_wuxiaworldExcludesChapters() = runBlocking {
        val wwConfig = DynamicParserConfig(
            id = "wuxiaworld",
            name = "WuxiaWorld",
            baseUrl = "https://www.wuxiaworld.com",
            urlPatterns = listOf("wuxiaworld.com"),
            novelUrlPatterns = listOf("/novel/[^/?#]+/?$"),
            novelUrlExcludePatterns = listOf("/novel/[^/]+/[^/]+", "/chapter/"),
            titleSelector = "h1",
            synopsisSelector = ".description .hidden-content, .description",
            chapterListSelector = ".chapter-item a",
            contentSelector = "#content p, article p"
        )
        val parser = DynamicNovelParser(wwConfig)

        assertTrue(parser.isNovelUrl("https://www.wuxiaworld.com/novel/ready-set-apocalypse"))
        assertFalse(parser.isNovelUrl("https://www.wuxiaworld.com/novel/ready-set-apocalypse/rsa-chapter-1"))

        val novelHtml = """
            <html><body>
              <h1>Ready, Set, Apocalypse</h1>
              <div class="description"><div class="hidden-content">Unique synopsis text.</div></div>
              <div class="chapter-item"><a href="/novel/ready-set-apocalypse/rsa-chapter-1">Chapter 1</a></div>
            </body></html>
        """.trimIndent()
        val novel = parser.extractNovel("https://www.wuxiaworld.com/novel/ready-set-apocalypse", novelHtml)
        assertNotNull(novel)
        assertEquals("Unique synopsis text.", novel!!.synopsis)

        val chapterHtml = """
            <html><body>
              <article>
                <div id="content"><p>Real story line.</p></div>
                <div class="comments"><p>User comment should not leak.</p></div>
              </article>
            </body></html>
        """.trimIndent()
        val text = parser.extractChapterTextFromDocument(Jsoup.parse(chapterHtml), "Ready, Set, Apocalypse")
        assertEquals("Real story line.", text)
    }

    @Test
    fun webViewHtmlFetcher_and_catalogs_areUpdated() {
        assertTrue(WebViewHtmlFetcher.looksLikeBotChallenge("<html><head><title>403 Access Denied</title></head><body>Blocked</body></html>"))
        assertTrue(WebViewHtmlFetcher.looksLikeBotChallenge("<html><script id='anubis_challenge'>{}</script></html>"))

        // Ranobe JSON metadata APIs must NOT be intercepted as EPUB downloads
        assertFalse(
            WebViewHtmlFetcher.isLikelyEpubAssetUrl(
                "https://staging.ranobe.app/api/books/9708",
                "https://staging.ranobe.app/reader/26670"
            )
        )
        assertFalse(
            WebViewHtmlFetcher.isLikelyEpubAssetUrl(
                "https://staging.ranobe.app/api/volumes/26670",
                "https://staging.ranobe.app/reader/26670"
            )
        )
        assertTrue(
            WebViewHtmlFetcher.isLikelyEpubAssetUrl(
                "https://staging.ranobe.app/api/volumes/26670/epub",
                "https://staging.ranobe.app/reader/26670"
            )
        )

        // ChiReads genre filters use valid /tag/ routes
        ChiReadsCatalog.genres.drop(1).forEach { filter ->
            assertTrue("Expected /tag/ in ${filter.tagUrl}", filter.tagUrl.contains("/tag/"))
            assertFalse("Unexpected /genre/ in ${filter.tagUrl}", filter.tagUrl.contains("/genre/"))
        }

        // Ranobe platform homeUrl should not hardcode page=2
        val ranobe = SupportedPlatforms.list.first { it.id == "ranobe" }
        assertEquals("https://staging.ranobe.app/browse", ranobe.homeUrl)
    }

    @Test
    fun parserManager_startupCheck_and_purrfictionMultilineBase64_workCleanly() {
        // Simule l'appel immédiat au démarrage depuis BrowserViewModel
        assertFalse(ParserManager.isNovelPage("https://novelfrance.fr"))
        assertTrue(ParserManager.isNovelPage("https://www.royalroad.com/fiction/21220/mother-of-learning"))
        assertTrue(ParserManager.isNovelPage("https://purrfiction.io/book/263"))

        // Vérifie le décodeur Base64 interne compatible API 24 avec sauts de ligne MIME
        val plain = "<p>Chapitre test avec accents : éàçù et retours à la ligne.</p>"
        val key = "Plz__contact__us".toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(key))
        val rawB64 = Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
        val multilineB64 = rawB64.chunked(16).joinToString("\r\n")

        assertEquals(plain, PurrfictionParser.decryptChapterContent(multilineB64))
    }
}
