package com.nahrahviing.lecteurnovel.data.network.parsers

import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.data.util.NovelContentCleaner
import com.nahrahviing.lecteurnovel.util.NetworkUtils
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Parseur dédié à Purrfiction (https://purrfiction.io / https://fr.purrfiction.io).
 *
 * Utilise les endpoints réels de l'application Angular :
 * - Liste des chapitres : GET /V5/chapters?bookId={bookId}&language=FR
 * - Auteur : GET /V1/author?bookId={bookId}
 * - Couverture : https://fr.purrfiction.io/V2/book/image?bookId={bookId}
 * - Contenu du chapitre : GET /V4/chapter/content?bookId={bookId}&chapterId={chapterId}
 *   (repli : GET /V2/chapter/noCache/content?chapterId={chapterId})
 *   avec déchiffrement AES-128-CBC du champ `chapterContent`.
 */
class PurrfictionParser : SiteParser {
    override val name = "Purrfiction"
    override val baseUrl = "https://purrfiction.io"

    companion object {
        private const val API_BASE = "https://fr.purrfiction.io"
        private const val AES_SECRET = "Plz__contact__us"
        private val BOOK_ID_REGEX = Regex("""/book/(\d+)(?:/|$|[?#])""", RegexOption.IGNORE_CASE)
        private val BOOK_CHAPTER_REGEX = Regex("""/book/(\d+)/chapter/(\d+)""", RegexOption.IGNORE_CASE)
        private val STORY_CHAPTER_REGEX = Regex("""/story/(\d+)(?:/|$|[?#])""", RegexOption.IGNORE_CASE)
        private val QUERY_BOOK_ID_REGEX = Regex("""[?&]bookId=(\d+)""", RegexOption.IGNORE_CASE)
        private val QUERY_CHAPTER_ID_REGEX = Regex("""[?&]chapterId=(\d+)""", RegexOption.IGNORE_CASE)

        private fun decodeBase64(input: String): ByteArray {
            val out = ByteArrayOutputStream((input.length * 3) / 4 + 4)
            var buffer = 0
            var bits = 0
            for (ch in input) {
                val value = when (ch) {
                    in 'A'..'Z' -> ch - 'A'
                    in 'a'..'z' -> ch - 'a' + 26
                    in '0'..'9' -> ch - '0' + 52
                    '+', '-' -> 62
                    '/', '_' -> 63
                    '=' -> break
                    else -> continue // Ignore whitespace/newlines (MIME Base64)
                }
                buffer = (buffer shl 6) or value
                bits += 6
                if (bits >= 8) {
                    bits -= 8
                    out.write((buffer shr bits) and 0xFF)
                }
            }
            return out.toByteArray()
        }

        internal fun decryptChapterContent(encryptedBase64: String): String? {
            val trimmed = encryptedBase64.trim()
            if (trimmed.isEmpty()) return null
            // Si le contenu n'est pas chiffré (déjà du HTML brut)
            if (trimmed.startsWith("<")) return trimmed
            return runCatching {
                val keyBytes = AES_SECRET.toByteArray(Charsets.UTF_8)
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(keyBytes, "AES"),
                    IvParameterSpec(keyBytes)
                )
                val cipherBytes = decodeBase64(trimmed)
                String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
            }.getOrNull()
        }

        internal fun formatChapterNumber(rawNumber: Double, fallbackIndex: Int): String {
            if (rawNumber.isNaN() || rawNumber < 0.0) return fallbackIndex.toString()
            val asInt = rawNumber.toInt()
            return if (rawNumber == asInt.toDouble()) asInt.toString() else rawNumber.toString()
        }

        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun parseV5ChaptersJson(jsonStr: String, bookId: String): List<Chapter> {
            val trimmed = jsonStr.trim()
            if (!trimmed.startsWith("[")) return emptyList()
            val jsonArr = runCatching { json.parseToJsonElement(trimmed) as? JsonArray }.getOrNull()
                ?: return emptyList()
            data class RawPurrChapter(val sortNum: Double, val title: String, val url: String)
            val parsed = mutableListOf<RawPurrChapter>()
            val seenUrls = HashSet<String>()

            jsonArr.forEachIndexed { i, elem ->
                val chapObj = elem as? JsonObject ?: return@forEachIndexed
                val chapterId = ((chapObj["chapterId"] as? JsonPrimitive)?.contentOrNull
                    ?: (chapObj["id"] as? JsonPrimitive)?.contentOrNull)
                    ?.trim()
                    .orEmpty()
                if (chapterId.isEmpty()) return@forEachIndexed

                val numDouble = (chapObj["chapterNumber"] as? JsonPrimitive)?.doubleOrNull
                    ?: (chapObj["number"] as? JsonPrimitive)?.doubleOrNull
                    ?: (i + 1).toDouble()
                val numLabel = formatChapterNumber(numDouble, i + 1)

                val rawTitle = ((chapObj["chapterName"] as? JsonPrimitive)?.contentOrNull
                    ?: (chapObj["title"] as? JsonPrimitive)?.contentOrNull)
                    ?.trim()
                    .orEmpty()
                val fullTitle = when {
                    rawTitle.isBlank() -> "Chapitre $numLabel"
                    rawTitle.startsWith("Chapitre", ignoreCase = true) ||
                        rawTitle.startsWith("Chapter", ignoreCase = true) ||
                        rawTitle.startsWith("Prologue", ignoreCase = true) -> rawTitle
                    else -> "Chapitre $numLabel - $rawTitle"
                }

                val cUrl = "https://purrfiction.io/book/$bookId/chapter/$chapterId"
                if (seenUrls.add(cUrl)) {
                    parsed.add(RawPurrChapter(numDouble, fullTitle, cUrl))
                }
            }

            return parsed
                .sortedBy { it.sortNum }
                .mapIndexed { idx, item ->
                    Chapter(index = idx + 1, title = item.title, url = item.url)
                }
        }

        internal fun extractChapterTextFromApiJson(jsonStr: String, novelTitle: String): String? {
            val trimmed = jsonStr.trim()
            if (!trimmed.startsWith("{")) return null
            val jsonObj = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
                ?: return null

            val encryptedOrHtml = (jsonObj["chapterContent"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (encryptedOrHtml.isNotBlank()) {
                val decrypted = decryptChapterContent(encryptedOrHtml)
                if (!decrypted.isNullOrBlank()) {
                    val cleaned = NovelContentCleaner.cleanToPlainText(decrypted, novelTitle)
                    if (cleaned.isNotBlank()) return cleaned
                }
            }

            // Repli pour l'ancien format éventuel (tableau `content`)
            val contentArray = jsonObj["content"] as? JsonArray
            if (contentArray != null && contentArray.isNotEmpty()) {
                val sb = StringBuilder()
                for (elem in contentArray) {
                    val item = (elem as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    if (item.isNotBlank()) sb.append(item).append("\n\n")
                }
                val cleaned = NovelContentCleaner.cleanToPlainText(sb.toString(), novelTitle)
                if (cleaned.isNotBlank()) return cleaned
            }

            return null
        }
    }

    override fun canParse(url: String): Boolean {
        return url.lowercase().contains("purrfiction.io")
    }

    override fun isNovelUrl(url: String): Boolean {
        val clean = url.lowercase()
        if (!clean.contains("purrfiction.io")) return false
        if (clean.contains("/chapter/") || clean.contains("/story/")) return false
        return BOOK_ID_REGEX.containsMatchIn(clean)
    }

    private fun fetchApiJson(apiUrl: String): String? {
        return runCatching {
            val conn = Jsoup.connect(apiUrl)
                .userAgent(NetworkUtils.DEFAULT_USER_AGENT)
                .header("Accept", "application/json, text/plain, */*")
                .header("Referer", "https://purrfiction.io/")
                .header("Origin", "https://purrfiction.io")
                .ignoreContentType(true)
                .ignoreHttpErrors(true)
                .timeout(15000)
            NetworkUtils.getCookiesForUrl(apiUrl)?.let { conn.header("Cookie", it) }
            val resp = conn.execute()
            if (resp.statusCode() in 200..299) resp.body() else null
        }.getOrNull()
    }

    override suspend fun extractNovel(url: String, html: String?): NovelInfo? = withContext(Dispatchers.IO) {
        try {
            val bookId = BOOK_ID_REGEX.find(url)?.groupValues?.get(1)
                ?: QUERY_BOOK_ID_REGEX.find(url)?.groupValues?.get(1)
                ?: return@withContext null

            val doc = if (!html.isNullOrBlank()) {
                Jsoup.parse(html, url)
            } else {
                runCatching {
                    val conn = Jsoup.connect(url)
                        .userAgent(NetworkUtils.DEFAULT_USER_AGENT)
                        .timeout(15000)
                    NetworkUtils.getCookiesForUrl(url)?.let { conn.header("Cookie", it) }
                    conn.get()
                }.getOrNull()
            }

            val rawTitle = doc?.select("h1, .story-title, .book-title")
                ?.firstOrNull { it.text().trim().isNotBlank() }
                ?.text()?.trim()
                ?: doc?.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
            val title = rawTitle
                ?.replace(Regex("""\s*[|\-–]\s*PurrFiction.*$""", RegexOption.IGNORE_CASE), "")
                ?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("PurrFiction", ignoreCase = true) }
                ?: "Roman Purrfiction #$bookId"

            var author = doc?.select(".author-name, .story-author, a[href*='/author/']")
                ?.firstOrNull { it.text().trim().isNotBlank() }
                ?.text()?.trim()
                .orEmpty()

            if (author.isBlank()) {
                val authorJson = fetchApiJson("$API_BASE/V1/author?bookId=$bookId")
                if (!authorJson.isNullOrBlank() && authorJson.trimStart().startsWith("{")) {
                    author = runCatching {
                        val obj = json.parseToJsonElement(authorJson) as? JsonObject
                        (obj?.get("name") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    }.getOrDefault("")
                }
            }
            if (author.isBlank()) author = "Auteur Purrfiction"

            val coverUrl = doc?.select(".story-cover img, .book-cover img, img[src*='book/image']")
                ?.firstOrNull()
                ?.let { it.absUrl("src").ifBlank { it.attr("src") } }
                ?.takeIf { it.isNotBlank() }
                ?: "$API_BASE/V2/book/image?bookId=$bookId"

            val synopsis = doc?.select(".story-description, .book-synopsis, #synopsis, .synopsis")
                ?.firstOrNull { it.text().trim().isNotBlank() }
                ?.text()?.trim()
                ?: doc?.selectFirst("meta[name='description']")?.attr("content")?.trim()
                ?: ""

            val genres = doc?.select(".tag, .genre, .badge, .chip")
                ?.map { it.text().trim() }
                ?.filter { it.isNotBlank() }
                ?.distinct()
                ?: emptyList()

            val chaptersJson = fetchApiJson("$API_BASE/V5/chapters?bookId=$bookId&language=FR")
                ?: return@withContext null
            val chapters = parseV5ChaptersJson(chaptersJson, bookId)

            if (chapters.isNotEmpty()) {
                return@withContext NovelInfo(
                    title = title,
                    author = author,
                    coverUrl = coverUrl,
                    synopsis = synopsis,
                    genres = genres,
                    chapters = chapters,
                    originalUrl = url
                )
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun fetchChapterContent(url: String, novelTitle: String): String = withContext(Dispatchers.IO) {
        try {
            val pairMatch = BOOK_CHAPTER_REGEX.find(url)
            val bookId = pairMatch?.groupValues?.get(1) ?: QUERY_BOOK_ID_REGEX.find(url)?.groupValues?.get(1)
            val chapterId = pairMatch?.groupValues?.get(2)
                ?: STORY_CHAPTER_REGEX.find(url)?.groupValues?.get(1)
                ?: QUERY_CHAPTER_ID_REGEX.find(url)?.groupValues?.get(1)

            // 1. Endpoint principal V4 avec bookId + chapterId
            if (!bookId.isNullOrBlank() && !chapterId.isNullOrBlank()) {
                val v4Json = fetchApiJson("$API_BASE/V4/chapter/content?bookId=$bookId&chapterId=$chapterId")
                if (!v4Json.isNullOrBlank()) {
                    val extracted = extractChapterTextFromApiJson(v4Json, novelTitle)
                    if (!extracted.isNullOrBlank()) return@withContext extracted
                }
            }

            // 2. Endpoint de repli V2 sans bookId (compatible avec anciennes URLs /story/{id}/FR)
            if (!chapterId.isNullOrBlank()) {
                val v2Json = fetchApiJson("$API_BASE/V2/chapter/noCache/content?chapterId=$chapterId")
                if (!v2Json.isNullOrBlank()) {
                    val extracted = extractChapterTextFromApiJson(v2Json, novelTitle)
                    if (!extracted.isNullOrBlank()) return@withContext extracted
                }
            }

            // 3. Repli HTML / WebView si l'API est inaccessible ou nécessite une session premium
            val webViewHtml = WebViewHtmlFetcher.fetchHtml(url)
            val doc = if (!webViewHtml.isNullOrBlank()) {
                Jsoup.parse(webViewHtml, url)
            } else {
                val conn = Jsoup.connect(url)
                    .userAgent(NetworkUtils.DEFAULT_USER_AGENT)
                    .timeout(15000)
                NetworkUtils.getCookiesForUrl(url)?.let { conn.header("Cookie", it) }
                conn.get()
            }
            val textBlocks = doc.select(".chapter-body p, .reading-content p, .chapter-content p, .story-text p")
            val contentStr = StringBuilder()
            for (p in textBlocks) {
                val pText = p.text().trim()
                if (pText.isNotBlank()) contentStr.append(pText).append("\n\n")
            }
            NovelContentCleaner.cleanToPlainText(contentStr.toString(), novelTitle)
        } catch (e: Exception) {
            "Erreur lors de la récupération : ${e.message}"
        }
    }
}
