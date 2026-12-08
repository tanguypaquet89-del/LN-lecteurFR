package com.nahrahviing.lecteurnovel

import com.nahrahviing.lecteurnovel.data.epub.EpubGenerator
import com.nahrahviing.lecteurnovel.data.network.parsers.BiqugeTwParser
import com.nahrahviing.lecteurnovel.data.network.parsers.Bqg693Parser
import com.nahrahviing.lecteurnovel.data.network.parsers.ChineseSiteHelpers
import com.nahrahviing.lecteurnovel.data.network.parsers.ParserManager
import com.nahrahviing.lecteurnovel.data.network.parsers.SixNineShubaParser
import com.nahrahviing.lecteurnovel.data.network.parsers.SobqgParser
import com.nahrahviing.lecteurnovel.data.network.parsers.UukanshuParser
import com.nahrahviing.lecteurnovel.data.search.SupportedPlatforms
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class ChineseParsersTest {

    @Test
    fun platforms_include_all_requested_chinese_sites() {
        val shuba = SupportedPlatforms.list.find { it.id == "69shuba" }
        val uukanshu = SupportedPlatforms.list.find { it.id == "uukanshu" }
        val sobqg = SupportedPlatforms.list.find { it.id == "sobqg" }
        val bqg693 = SupportedPlatforms.list.find { it.id == "bqg693" }
        val biqugeTw = SupportedPlatforms.list.find { it.id == "biqugetw" }

        assertNotNull(shuba)
        assertNotNull(uukanshu)
        assertNotNull(sobqg)
        assertNotNull(bqg693)
        assertNotNull(biqugeTw)
        assertEquals("https://69shuba.tw/quanben/fenlei/3/", shuba?.homeUrl)
        assertEquals("https://uukanshu.cc/top/allvisit_1.html", uukanshu?.homeUrl)
        assertEquals("https://www.sobqg.com/", sobqg?.homeUrl)
        assertEquals("https://92493939.bqg693.cc/#/", bqg693?.homeUrl)
        assertEquals("https://www.biquge.tw/", biqugeTw?.homeUrl)
    }

    @Test
    fun sixNineShuba_url_matching_distinguishes_novels_categories_and_chapters() {
        val parser = SixNineShubaParser()

        assertTrue(parser.canParse("https://69shuba.tw/quanben/fenlei/3/"))
        assertFalse(parser.isNovelUrl("https://69shuba.tw/quanben/fenlei/3/"))
        assertFalse(parser.isNovelUrl("https://69shuba.tw/txt/51234/987654"))
        assertFalse(parser.isNovelUrl("https://69shuba.tw/book/51234/987654.html"))

        assertTrue(parser.isNovelUrl("https://69shuba.tw/book/51234.htm"))
        assertTrue(parser.isNovelUrl("https://69shuba.tw/book/402515/"))
        assertTrue(parser.isNovelUrl("https://69shuba.tw/indexlist/51234/"))
        assertTrue(ParserManager.isNovelPage("https://69shuba.tw/book/402515/"))
        assertFalse(ParserManager.isNovelPage("https://69shuba.tw/quanben/fenlei/3/"))
    }

    @Test
    fun uukanshu_url_matching_distinguishes_novels_rankings_and_chapters() {
        val parser = UukanshuParser()

        assertTrue(parser.canParse("https://uukanshu.cc/top/allvisit_1.html"))
        assertFalse(parser.isNovelUrl("https://uukanshu.cc/top/allvisit_1.html"))
        assertFalse(parser.isNovelUrl("https://uukanshu.cc/book/18893/123456.html"))
        assertFalse(parser.isNovelUrl("https://uukanshu.cc/b/88990/123456.html"))

        assertTrue(parser.isNovelUrl("https://uukanshu.cc/book/18893/"))
        assertTrue(parser.isNovelUrl("https://uukanshu.cc/book/88990.html"))
        assertTrue(parser.isNovelUrl("https://uukanshu.cc/b/88990/"))
        assertTrue(ParserManager.isNovelPage("https://uukanshu.cc/book/18893/"))
        assertFalse(ParserManager.isNovelPage("https://uukanshu.cc/top/allvisit_1.html"))
    }

    @Test
    fun sobqg_url_matching_and_catalog_js_parsing_work() = runBlocking {
        val parser = SobqgParser()

        assertTrue(parser.canParse("https://www.sobqg.com/"))
        assertFalse(parser.isNovelUrl("https://www.sobqg.com/"))
        assertFalse(parser.isNovelUrl("https://www.sobqg.com/cate/11000.html"))
        assertFalse(parser.isNovelUrl("https://www.sobqg.com/read/mushenji/17846587.html"))
        assertTrue(parser.isNovelUrl("https://www.sobqg.com/book/mushenji.html"))
        assertTrue(ParserManager.isNovelPage("https://www.sobqg.com/book/s2-shaosong.html"))

        val catalogJsWithoutCustomerUrl = """
            var chapterList={"bookVolumeList":[{"bookChapterList":[{"id":17846587,"chapter_name":"第一章 天黑别出门"},{"id":17846588,"chapter_name":"第二章 四灵血"}]}]};
        """.trimIndent()
        val parsed = parser.parseCatalogJs(catalogJsWithoutCustomerUrl, "https://www.sobqg.com", "mushenji")
        assertEquals(2, parsed.size)
        assertEquals("https://www.sobqg.com/read/mushenji/17846587.html", parsed[0].url)
        assertEquals("第二章 四灵血", parsed[1].title)

        val domFallbackHtml = """
            <html>
            <head>
              <meta property="og:novel:book_name" content="牧神记" />
              <meta property="og:novel:author" content="宅猪" />
              <meta property="og:image" content="https://example.com/cover.jpg" />
            </head>
            <body>
              <div id="artWrap" data-burl="mushenji"></div>
              <div class="det-abt"><p>大墟的祖训说，天黑，别出门。</p></div>
              <ol id="volumes">
                <li class="w33p"><a href="/read/mushenji/17846587.html">第一章 天黑别出门</a></li>
                <li class="w33p"><a href="/read/mushenji/17846588.html">第二章 四灵血</a></li>
              </ol>
            </body>
            </html>
        """.trimIndent()
        val domNovel = parser.extractNovel("https://www.sobqg.com/book/mushenji.html", domFallbackHtml)
        assertNotNull(domNovel)
        assertEquals("牧神记", domNovel!!.title)
        assertEquals("宅猪", domNovel.author)
        assertTrue(domNovel.chapters.size >= 2)
    }

    @Test
    fun bqg693_url_matching_and_aes_token_match_live_js() {
        val parser = Bqg693Parser()

        assertTrue(parser.canParse("https://92493939.bqg693.cc/#/"))
        assertFalse(parser.isNovelUrl("https://92493939.bqg693.cc/#/"))
        assertFalse(parser.isNovelUrl("https://92493939.bqg693.cc/#/xuanhuan"))
        assertFalse(parser.isNovelUrl("https://92493939.bqg693.cc/#/top"))
        assertFalse(parser.isNovelUrl("https://92493939.bqg693.cc/book/573/1.html"))
        assertTrue(parser.isNovelUrl("https://92493939.bqg693.cc/#/book/573/"))
        assertTrue(parser.isNovelUrl("https://92493939.bqg693.cc/#/book/573"))
        assertTrue(ParserManager.isNovelPage("https://92493939.bqg693.cc/#/book/573/"))
        assertFalse(ParserManager.isNovelPage("https://92493939.bqg693.cc/book/573/1.html"))

        // Exact token outputs verified against live CryptoJS enaes() in read.js
        assertEquals("%2F1g5MCLjJ2Hi%2F8SZ4xNycQ%3D%3D", parser.buildToken("""{"id":573}"""))
        assertEquals(
            "lJzm6E%2BxXnyKZYxADUwt5yJR6uWzjrKvOcrdKUG63LI%3D",
            parser.buildToken("""{"id":573,"chapterid":1}""")
        )
    }

    @Test
    fun biqugeTw_url_matching_and_extractNovel_work_cleanly() = runBlocking {
        val parser = BiqugeTwParser()

        assertTrue(parser.canParse("https://www.biquge.tw/"))
        assertFalse(parser.isNovelUrl("https://www.biquge.tw/"))
        assertFalse(parser.isNovelUrl("https://www.biquge.tw/sort/1/1.html"))
        assertFalse(parser.isNovelUrl("https://www.biquge.tw/book/12345/67890.html"))
        assertTrue(parser.isNovelUrl("https://www.biquge.tw/book/12345/"))
        assertTrue(parser.isNovelUrl("https://www.biquge.tw/12_12345/"))
        assertTrue(ParserManager.isNovelPage("https://www.biquge.tw/book/12345/"))

        val html = """
            <html>
            <body>
              <div id="fmimg"><img src="https://www.biquge.tw/files/article/image/12/12345/12345s.jpg" /></div>
              <div id="info">
                <h1>道诡异仙</h1>
                <p>作&#160;&#160;者：狐尾的笔</p>
              </div>
              <div id="intro"><p>诡异复苏，真假难辨。</p></div>
              <div id="list">
                <dl>
                  <dt>最新章节</dt>
                  <dd><a href="https://www.biquge.tw/book/12345/999.html">第九百九十九章 终局</a></dd>
                  <dt>《道诡异仙》正文</dt>
                  <dd><a href="https://www.biquge.tw/book/12345/1.html">第一章 病患</a></dd>
                  <dd><a href="https://www.biquge.tw/book/12345/2.html">第二章 丹阳子</a></dd>
                </dl>
              </div>
            </body>
            </html>
        """.trimIndent()

        val novel = ParserManager.extractNovel("https://www.biquge.tw/book/12345/", html)
        assertNotNull(novel)
        assertEquals("道诡异仙", novel!!.title)
        assertEquals("狐尾的笔", novel.author)
        assertEquals(2, novel.chapters.size)
        assertEquals("第一章 病患", novel.chapters[0].title)
        assertEquals("第二章 丹阳子", novel.chapters[1].title)
    }

    @Test
    fun sixNineShuba_extractNovel_parses_metadata_and_ordered_chapters() = runBlocking {
        val html = """
            <html>
            <body>
              <div class="bookimg2"><img src="https://69shuba.tw/cover/51234.jpg" /></div>
              <div class="booknav2">
                <h1><a href="/book/51234.htm">诡秘之主</a></h1>
                <p>作者：<a href="/author/cuttlefish">爱潜水的乌贼</a></p>
                <p>分类：<a href="/fenlei/1/">玄幻魔法</a></p>
              </div>
              <div class="navtxt"><p>蒸汽与机械的浪潮中，谁能触及非凡？</p></div>
              <div id="catalog">
                <ul>
                  <li data-num="2"><a href="https://69shuba.tw/txt/51234/1002">第二章 占卜</a></li>
                  <li data-num="1"><a href="https://69shuba.tw/txt/51234/1001">第一章 绯红</a></li>
                </ul>
              </div>
            </body>
            </html>
        """.trimIndent()

        val novel = ParserManager.extractNovel("https://69shuba.tw/book/51234/", html)
        assertNotNull(novel)
        assertEquals("诡秘之主", novel!!.title)
        assertEquals("爱潜水的乌贼", novel.author)
        assertEquals("https://69shuba.tw/cover/51234.jpg", novel.coverUrl)
        assertTrue(novel.synopsis.contains("蒸汽与机械"))
        assertEquals(listOf("玄幻魔法"), novel.genres)
        assertEquals(2, novel.chapters.size)
        assertEquals("第一章 绯红", novel.chapters[0].title)
        assertEquals("第二章 占卜", novel.chapters[1].title)
    }

    @Test
    fun sixNineShuba_extractNovel_falls_back_to_dom_links_on_unusual_container() = runBlocking {
        val html = """
            <html>
            <body>
              <h1>测试小说402515</h1>
              <div class="custom-wrapper">
                <span><a href="https://69shuba.tw/txt/402515/101/">第一章 开端</a></span>
                <span><a href="https://69shuba.tw/book/402515/102.html">第二章 转折</a></span>
              </div>
            </body>
            </html>
        """.trimIndent()

        val novel = ParserManager.extractNovel("https://69shuba.tw/book/402515/", html)
        assertNotNull(novel)
        assertEquals(2, novel!!.chapters.size)
        assertEquals("第一章 开端", novel.chapters[0].title)
        assertEquals("第二章 转折", novel.chapters[1].title)
    }

    @Test
    fun uukanshu_extractNovel_parses_metadata_and_chapters_without_newlist_duplicates() = runBlocking {
        val html = """
            <html>
            <body>
              <div class="bookcover"><img src="https://uukanshu.cc/files/article/image/18/18893/18893s.jpg" /></div>
              <div class="bookinfo">
                <h1>凡人修仙传</h1>
                <div class="booktag">
                  <a class="red" href="/author/wangyu">忘语</a>
                  <a href="/fenlei/xianxia">仙侠</a>
                </div>
                <p class="bookintro">一个普通山村小子，偶然下进入到当地江湖小门派。</p>
              </div>
              <div id="list">
                <dl>
                  <dt>最新章节</dt>
                  <dd><a href="https://uukanshu.cc/book/18893/999.html">第九十九章 飞升</a></dd>
                  <dt>正文</dt>
                  <dd><a href="https://uukanshu.cc/book/18893/101.html">第一章 山边小村</a></dd>
                  <dd><a href="https://uukanshu.cc/book/18893/102.html">第二章 记名弟子</a></dd>
                </dl>
              </div>
            </body>
            </html>
        """.trimIndent()

        val novel = ParserManager.extractNovel("https://uukanshu.cc/book/18893/", html)
        assertNotNull(novel)
        assertEquals("凡人修仙传", novel!!.title)
        assertEquals("忘语", novel.author)
        assertEquals(2, novel.chapters.size)
        assertEquals("第一章 山边小村", novel.chapters[0].title)
        assertEquals("第二章 记名弟子", novel.chapters[1].title)
    }

    @Test
    fun chinese_charset_and_content_cleaner_preserve_paragraphs_and_gbk() {
        val gbkBytes = "<html><head><meta charset=\"gbk\"></head><body>第一章 测试</body></html>"
            .toByteArray(Charset.forName("GB18030"))
        val detected = ChineseSiteHelpers.detectCharset(null, gbkBytes)
        assertEquals(Charset.forName("GB18030"), detected)

        val cleaned = ChineseSiteHelpers.cleanChineseChapterText(
            rawHtml = "第一章 初见<br><br>第一段内容。<br>第二段内容。<br>(本章完)",
            novelTitle = "测试小说",
            chapterHeading = "第一章 初见"
        )
        assertEquals("第一段内容。\n第二段内容。", cleaned)
    }

    @Test
    fun safeTitle_and_botChallenge_detection_work_for_non_ascii_and_cloudflare() {
        val safeChinese = EpubGenerator.getSafeTitle("诡秘之主")
        assertTrue(safeChinese.startsWith("novel_"))
        assertTrue(safeChinese.isNotBlank())

        val safeAscii = EpubGenerator.getSafeTitle("Shadow Slave: Part 1!")
        assertEquals("Shadow_Slave_Part_1", safeAscii)

        assertTrue(WebViewHtmlFetcher.looksLikeBotChallenge("<html><head><title>Just a moment...</title></head></html>"))
        assertTrue(WebViewHtmlFetcher.looksLikeBotChallenge("<script src='/cdn-cgi/challenge-platform/h/g/orchestrate/chl_page/v1'></script>"))
        // Passive Cloudflare JS beacon on sobqg.com must NOT be treated as a challenge
        assertFalse(
            WebViewHtmlFetcher.looksLikeBotChallenge(
                "<html><body><h1>牧神记</h1><script>var u='/cdn-cgi/challenge-platform/scripts/jsd/main.js';</script></body></html>"
            )
        )
        assertFalse(WebViewHtmlFetcher.looksLikeBotChallenge("<html><body><h1>Novel Title</h1></body></html>"))
    }
}
