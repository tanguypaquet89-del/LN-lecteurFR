package com.nahrahviing.lecteurnovel.data.network.parsers

import com.nahrahviing.lecteurnovel.data.model.Chapter
import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.util.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Parseur dédié à la SPA 笔趣阁 (https://92493939.bqg693.cc/#/).
 *
 * Fonctionnement vérifié depuis common.js / read.js / readtxt.js :
 * - Fiches romans en routage hash SPA : `/#/book/{id}/` (ou `/book/{id}/`)
 * - Chapitres : `/book/{id}/{chapterId}.html`
 * - API JSON chiffrée via paramètre `?token=encodeURIComponent(AES_CBC(json))`
 *   où `code = MD5("book@token.html")` (hex 32 car.), `iv = code[0..15]`, `key = code[16..31]` :
 *   - `/api/book?token=...` -> métadonnées (`title`, `author`, `sortname`, `intro`, `dirid`)
 *   - `/api/booklist?token=...` -> liste complète des titres de chapitres (`list`)
 *   - `/api/chapter?token=...` -> contenu complet du chapitre (`chaptername`, `txt`)
 * - Couvertures : `https://www.{rootDomain}/bookimg/{id/1000}/{id}.jpg`
 */
class Bqg693Parser : SiteParser {
    override val name = "笔趣阁 (bqg693)"
    override val baseUrl = "https://92493939.bqg693.cc/#/"

    private val apiFallbackHosts = listOf(
        "https://apibi.cc",
        "https://apiqu.cc",
        "https://apige.cc"
    )

    private val hashBookRegex = Regex("""#/book/(\d+)(?:/(?:index\.html?)?)?$""", RegexOption.IGNORE_CASE)
    private val pathBookRegex = Regex("""^/book/(\d+)(?:/(?:index\.html?)?)?$""", RegexOption.IGNORE_CASE)
    private val chapterUrlRegex = Regex("""/book/(\d+)/(\d+)(?:_\d+)?\.html?$""", RegexOption.IGNORE_CASE)

    override fun canParse(url: String): Boolean {
        return url.lowercase().contains("bqg693.cc")
    }

    override fun isNovelUrl(url: String): Boolean {
        if (!canParse(url)) return false
        val noQuery = url.substringBefore('?')
        val pathPart = extractPath(noQuery)
        if (chapterUrlRegex.containsMatchIn(pathPart)) return false

        val fragmentPart = if (noQuery.contains('#')) "#" + noQuery.substringAfter('#') else ""
        if (fragmentPart.isNotBlank()) {
            return hashBookRegex.containsMatchIn(fragmentPart)
        }
        return pathBookRegex.containsMatchIn(pathPart)
    }

    override suspend fun extractNovel(url: String, html: String?): NovelInfo? = withContext(Dispatchers.IO) {
        try {
            val bookIdStr = extractBookId(url) ?: return@withContext null
            val bookId = bookIdStr.toLongOrNull() ?: return@withContext null
            val origin = extractOrigin(url)

            val bookJson = fetchApiJson(
                endpoint = "book",
                payloadJson = """{"id":$bookId}""",
                origin = origin,
                referer = url
            )

            if (bookJson != null) {
                val title = bookJson["title"]?.jsonPrimitive?.content?.trim().orEmpty().ifBlank { "Roman bqg693" }
                val author = bookJson["author"]?.jsonPrimitive?.content?.trim().orEmpty().ifBlank { "Auteur inconnu" }
                val sortName = bookJson["sortname"]?.jsonPrimitive?.content?.trim().orEmpty()
                val intro = bookJson["intro"]?.jsonPrimitive?.content?.trim().orEmpty()
                val dirId = bookJson["dirid"]?.jsonPrimitive?.content?.trim()?.toLongOrNull() ?: bookId

                val listJson = fetchApiJson(
                    endpoint = "booklist",
                    payloadJson = """{"id":$dirId}""",
                    origin = origin,
                    referer = url
                )
                val listArr = listJson?.get("list")?.jsonArray
                if (listArr != null && listArr.isNotEmpty()) {
                    val chapters = ArrayList<Chapter>(listArr.size)
                    for (i in listArr.indices) {
                        val chapTitle = listArr[i].jsonPrimitive.content.trim()
                        if (chapTitle.isNotBlank()) {
                            chapters.add(
                                Chapter(
                                    index = chapters.size + 1,
                                    title = chapTitle,
                                    url = "$origin/book/$bookId/${i + 1}.html"
                                )
                            )
                        }
                    }
                    if (chapters.isNotEmpty()) {
                        val rootDomain = extractRootDomain(origin)
                        val coverUrl = "https://www.$rootDomain/bookimg/${bookId / 1000}/$bookId.jpg"
                        val genres = if (sortName.isNotBlank()) listOf(sortName) else emptyList()
                        return@withContext NovelInfo(
                            title = title,
                            author = author,
                            coverUrl = coverUrl,
                            synopsis = intro,
                            genres = genres,
                            chapters = chapters,
                            originalUrl = url
                        )
                    }
                }
            }

            // Repli DOM si l'API est temporairement indisponible et que la WebView a fourni du HTML
            if (!html.isNullOrBlank()) {
                val doc = Jsoup.parse(html, origin)
                val title = doc.select(".book_box .title, h1").firstOrNull()?.text()?.trim()
                    ?.takeIf { it.isNotBlank() && it != "书名" } ?: "Roman bqg693"
                val author = doc.select("#author").text().removePrefix("作者：").trim()
                    .ifBlank { "Auteur inconnu" }
                val coverUrl = doc.selectFirst(".book_info .cover img")?.absUrl("src").orEmpty()
                val synopsis = doc.select("#intro").text().trim()
                val chapters = mutableListOf<Chapter>()
                val seen = HashSet<String>()
                for (el in doc.select("#list dd a")) {
                    val href = el.absUrl("href").ifBlank { el.attr("href") }.trim()
                    val absHref = if (href.startsWith("/")) "$origin$href" else href
                    val chapTitle = el.text().trim()
                    if (absHref.isNotBlank() && chapTitle.isNotBlank() && seen.add(absHref)) {
                        chapters.add(Chapter(index = chapters.size + 1, title = chapTitle, url = absHref))
                    }
                }
                if (chapters.isNotEmpty()) {
                    return@withContext NovelInfo(
                        title = title,
                        author = author,
                        coverUrl = coverUrl,
                        synopsis = synopsis,
                        genres = emptyList(),
                        chapters = chapters,
                        originalUrl = url
                    )
                }
            }

            null
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun fetchChapterContent(url: String, novelTitle: String): String = withContext(Dispatchers.IO) {
        try {
            val match = chapterUrlRegex.find(url.substringBefore('?').substringBefore('#'))
                ?: return@withContext "Erreur lors de la récupération : URL de chapitre bqg693 invalide."
            val bookId = match.groupValues[1].toLongOrNull()
                ?: return@withContext "Erreur lors de la récupération : ID du livre invalide."
            val chapterId = match.groupValues[2].toLongOrNull()
                ?: return@withContext "Erreur lors de la récupération : ID du chapitre invalide."
            val origin = extractOrigin(url)

            val json = fetchApiJson(
                endpoint = "chapter",
                payloadJson = """{"id":$bookId,"chapterid":$chapterId}""",
                origin = origin,
                referer = url
            ) ?: return@withContext "Erreur lors de la récupération : API bqg693 inaccessible."

            val chapterHeading = json["chaptername"]?.jsonPrimitive?.content?.trim().orEmpty()
            val rawTxt = json["txt"]?.jsonPrimitive?.content.orEmpty()
            if (rawTxt.isBlank()) {
                return@withContext "Erreur lors de la récupération : contenu de chapitre vide."
            }

            val htmlParagraphs = rawTxt
                .replace("\r\n", "\n")
                .split('\n')
                .map { it.trim().trimStart('\u3000') }
                .filter { it.isNotBlank() }
                .joinToString("") { "<p>$it</p>" }

            ChineseSiteHelpers.cleanChineseChapterText(
                rawHtml = htmlParagraphs,
                novelTitle = novelTitle,
                chapterHeading = chapterHeading
            )
        } catch (e: Exception) {
            "Erreur lors de la récupération : ${e.message}"
        }
    }

    private fun fetchApiJson(
        endpoint: String,
        payloadJson: String,
        origin: String,
        referer: String
    ): JsonObject? {
        val token = buildToken(payloadJson)
        val hosts = (listOf(origin) + apiFallbackHosts).distinct()
        for (host in hosts) {
            val apiUrl = "$host/api/$endpoint?token=$token"
            val body = runCatching {
                val conn = Jsoup.connect(apiUrl)
                    .userAgent(NetworkUtils.DEFAULT_USER_AGENT)
                    .header("Accept", "application/json, text/javascript, */*; q=0.01")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .referrer(referer)
                    .ignoreContentType(true)
                    .timeout(15000)

                NetworkUtils.getCookiesForUrl(apiUrl)?.let { conn.header("Cookie", it) }
                conn.execute().body()
            }.getOrNull()

            if (!body.isNullOrBlank()) {
                val parsed = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
                if (parsed != null) return parsed
            }
        }
        return null
    }

    internal fun buildToken(payloadJson: String): String {
        val md5Bytes = MessageDigest.getInstance("MD5")
            .digest("book@token.html".toByteArray(StandardCharsets.UTF_8))
        val code = md5Bytes.joinToString("") { "%02x".format(it) }
        val ivSpec = IvParameterSpec(code.substring(0, 16).toByteArray(StandardCharsets.UTF_8))
        val keySpec = SecretKeySpec(code.substring(16).toByteArray(StandardCharsets.UTF_8), "AES")
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, ivSpec)
        val encrypted = cipher.doFinal(payloadJson.toByteArray(StandardCharsets.UTF_8))
        val base64 = encodeBase64(encrypted)
        return URLEncoder.encode(base64, "UTF-8")
    }

    private fun encodeBase64(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val sb = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0

            sb.append(alphabet[b0 ushr 2])
            sb.append(alphabet[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            sb.append(if (hasB1) alphabet[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
            sb.append(if (hasB2) alphabet[b2 and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    private fun extractBookId(url: String): String? {
        val noQuery = url.substringBefore('?')
        return hashBookRegex.find(noQuery)?.groupValues?.get(1)
            ?: pathBookRegex.find(extractPath(noQuery))?.groupValues?.get(1)
            ?: Regex("""#/book/(\d+)""").find(noQuery)?.groupValues?.get(1)
    }

    private fun extractPath(url: String): String {
        val noQuery = url.substringBefore('?').substringBefore('#')
        val withoutScheme = noQuery.substringAfter("://", noQuery)
        val slashIdx = withoutScheme.indexOf('/')
        return if (slashIdx >= 0) withoutScheme.substring(slashIdx) else "/"
    }

    private fun extractOrigin(url: String): String {
        val match = Regex("""^(https?://[^/]+)""", RegexOption.IGNORE_CASE).find(url)
        return match?.groupValues?.get(1) ?: "https://92493939.bqg693.cc"
    }

    private fun extractRootDomain(origin: String): String {
        val host = origin.substringAfter("://").substringBefore(':').lowercase()
        val match = Regex("""([\w-]+\.\w+)$""").find(host)
        return match?.groupValues?.get(1) ?: "bqg693.cc"
    }
}
