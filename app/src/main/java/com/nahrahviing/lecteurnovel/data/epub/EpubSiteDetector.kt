package com.nahrahviing.lecteurnovel.data.epub

import com.nahrahviing.lecteurnovel.data.network.parsers.CyrisiaParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/**
 * Détecteur unifié de collections / volumes EPUB pour :
 * - `server.elscione.com` (serveur de fichiers h5ai d'archives EPUB)
 * - `cyrisia.com` (Light Novels en EPUB via `/series/...` ou `/read/...epub`)
 * - `staging.ranobe.app` (fiches `/novel/{id}` listant les volumes `/reader/{id}` et lecteur `/reader/{id}`)
 * - Tout autre site exposant des liens directs `.epub`
 */
object EpubSiteDetector {

    private val RANOBE_READER_REGEX = Regex("""/reader/(\d+)(?:[/?#]|$)""", RegexOption.IGNORE_CASE)
    private val RANOBE_NOVEL_REGEX = Regex("""/novel/(\d+)(?:[/?#]|$)""", RegexOption.IGNORE_CASE)
    private val SIZE_TEXT_REGEX = Regex("""(\d+(?:[.,]\d+)?)\s*(ko|kb|mo|mb|go|gb|b)\b""", RegexOption.IGNORE_CASE)

    /**
     * Indique si le navigateur doit inspecter le DOM rendu de [url] à la recherche de volumes EPUB.
     */
    fun shouldInspectPage(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        return lower.contains("server.elscione.com") ||
            lower.contains("elscione.com") ||
            lower.contains("cyrisia.com/series/") ||
            lower.contains("cyrisia.com/read/") ||
            lower.contains("ranobe.app/novel/") ||
            lower.contains("ranobe.app/reader/") ||
            isDirectEpubUrl(url)
    }

    fun isDirectEpubUrl(url: String): Boolean {
        val lowerPath = url.lowercase(Locale.ROOT).substringBefore('?').substringBefore('#')
        if (lowerPath.contains("cyrisia.com/read/")) return false
        return lowerPath.endsWith(".epub")
    }

    /**
     * Détecte une collection de volumes EPUB à partir de l'URL et du HTML rendu par la WebView.
     * [sniffedEpubUrl] est renseigné si la WebView a déjà intercepté l'URL directe du fichier `.epub`
     * (par exemple sur `staging.ranobe.app/reader/26670` ou `cyrisia.com/read/...epub`).
     */
    suspend fun detectCollection(
        url: String,
        html: String?,
        sniffedEpubUrl: String? = null
    ): DetectedEpubCollection? = withContext(Dispatchers.IO) {
        val lower = url.lowercase(Locale.ROOT)
        when {
            lower.contains("cyrisia.com") -> detectCyrisiaLightNovel(url, html, sniffedEpubUrl)
            lower.contains("ranobe.app") -> detectRanobe(url, html, sniffedEpubUrl)
            lower.contains("elscione.com") -> detectElscioneFolder(url, html)
            else -> detectGenericEpubLinks(url, html)
        }
    }

    /**
     * Crée une collection mono-volume lorsqu'un clic direct sur un lien `.epub` est intercepté.
     */
    fun createSingleVolumeCollection(
        epubUrl: String,
        refererUrl: String? = null,
        suggestedFileName: String? = null
    ): DetectedEpubCollection {
        val rawName = suggestedFileName?.takeIf { it.isNotBlank() }
            ?: decodeUrlPart(epubUrl.substringBefore('?').substringBefore('#').substringAfterLast('/'))
        val cleanTitle = cleanVolumeTitle(rawName)
        val seriesTitle = guessSeriesTitleFromVolumeName(cleanTitle)
        return DetectedEpubCollection(
            seriesTitle = seriesTitle,
            sourceUrl = refererUrl?.takeIf { it.isNotBlank() } ?: epubUrl,
            volumes = listOf(
                EpubVolumeCandidate(
                    title = cleanTitle,
                    url = epubUrl,
                    refererUrl = refererUrl,
                    isReaderPage = false,
                    directDownloadUrl = epubUrl
                )
            ),
            sourceSite = extractHost(epubUrl)
        )
    }

    // -------------------------------------------------------------------------
    // 1. server.elscione.com (h5ai)
    // -------------------------------------------------------------------------
    internal fun detectElscioneFolder(url: String, html: String?): DetectedEpubCollection? {
        if (html.isNullOrBlank()) return null
        val doc = Jsoup.parse(html, url)
        val volumes = extractDirectEpubLinksFromDoc(doc, url)
        if (volumes.isEmpty()) return null

        val cleanPath = url.substringBefore('?').substringBefore('#').trimEnd('/')
        val lastFolder = decodeUrlPart(cleanPath.substringAfterLast('/'))
            .takeIf { it.isNotBlank() && !it.equals("Officially Translated Light Novels", ignoreCase = true) }
            ?: guessSeriesTitleFromVolumeName(volumes.first().title)

        return DetectedEpubCollection(
            seriesTitle = lastFolder,
            sourceUrl = cleanPath,
            author = "Elscione Archive",
            volumes = volumes,
            sourceSite = "server.elscione.com"
        )
    }

    // -------------------------------------------------------------------------
    // 2. cyrisia.com (Light Novels .epub)
    // -------------------------------------------------------------------------
    internal fun detectCyrisiaLightNovel(
        url: String,
        html: String?,
        sniffedEpubUrl: String? = null
    ): DetectedEpubCollection? {
        val cleanUrl = url.substringBefore('#').substringBefore('?')
        val rawSlug = CyrisiaParser.extractSeriesSlug(cleanUrl) ?: return null
        val decodedSeries = CyrisiaParser.decodeUrlPart(rawSlug)
        val encodedSeries = CyrisiaParser.encodePathSegment(decodedSeries)

        // Cas A : page lecteur d'un volume EPUB (/read/{series}/{file}.epub)
        val path = CyrisiaParser.extractPath(cleanUrl)
        if (path.startsWith("/read/", ignoreCase = true) &&
            path.lowercase(Locale.ROOT).endsWith(".epub")
        ) {
            val rawFile = CyrisiaParser.decodeUrlPart(path.substringAfterLast('/'))
            val volTitle = cleanVolumeTitle(rawFile)
            val coverUrl = "https://cyrisia.com/api/cover?series=${URLEncoder.encode(decodedSeries, "UTF-8")}&v=${URLEncoder.encode(rawFile, "UTF-8")}"
            return DetectedEpubCollection(
                seriesTitle = decodedSeries,
                sourceUrl = "https://cyrisia.com/series/$encodedSeries",
                author = "Cyrisia",
                coverUrl = coverUrl,
                volumes = listOf(
                    EpubVolumeCandidate(
                        title = volTitle,
                        url = cleanUrl,
                        refererUrl = cleanUrl,
                        isReaderPage = sniffedEpubUrl.isNullOrBlank(),
                        directDownloadUrl = sniffedEpubUrl
                    )
                ),
                sourceSite = "cyrisia.com"
            )
        }

        // Cas B : page série (/series/{series})
        if (!path.startsWith("/series/", ignoreCase = true)) return null

        val parser = CyrisiaParser()
        val apiSeries = parser.fetchSeriesApiMetadata(encodedSeries)
        val volumes = mutableListOf<EpubVolumeCandidate>()
        var title = decodedSeries
        var author = "Cyrisia"
        var synopsis = ""
        val genres = mutableListOf<String>()
        var coverUrl = ""

        if (apiSeries != null) {
            val contentTypeStr = runCatching { (apiSeries["content_type"] as? kotlinx.serialization.json.JsonPrimitive)?.content }.getOrNull()?.lowercase(Locale.ROOT) ?: ""
            val metadata = runCatching { apiSeries["metadata"] as? kotlinx.serialization.json.JsonObject }.getOrNull()
            title = runCatching { (metadata?.get("title_en") as? kotlinx.serialization.json.JsonPrimitive)?.content }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: runCatching { (apiSeries["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: decodedSeries
            author = runCatching { (metadata?.get("author") as? kotlinx.serialization.json.JsonPrimitive)?.content }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Cyrisia"
            synopsis = runCatching { (metadata?.get("synopsis") as? kotlinx.serialization.json.JsonPrimitive)?.content }.getOrNull()?.takeIf { it.isNotBlank() } ?: ""
            val genresArr = runCatching { metadata?.get("genres") as? kotlinx.serialization.json.JsonArray }.getOrNull()
            genresArr?.forEach { elem ->
                val g = runCatching { (elem as? kotlinx.serialization.json.JsonPrimitive)?.content }.getOrNull()?.trim().orEmpty()
                if (g.isNotBlank() && !genres.contains(g)) genres.add(g)
            }

            val volsArr = runCatching { apiSeries["volumes"] as? kotlinx.serialization.json.JsonArray }.getOrNull()
            volsArr?.forEach { elem ->
                val v = elem as? kotlinx.serialization.json.JsonObject ?: return@forEach
                val filename = runCatching { (v["filename"] as? kotlinx.serialization.json.JsonPrimitive)?.content }.getOrNull()?.trim().orEmpty()
                if (!filename.endsWith(".epub", ignoreCase = true)) return@forEach
                val size = runCatching { (v["size_bytes"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() }.getOrNull()?.takeIf { it > 0L }
                val encodedFile = CyrisiaParser.encodePathSegment(filename)
                val readerUrl = "https://cyrisia.com/read/$encodedSeries/$encodedFile"
                if (coverUrl.isBlank()) {
                    coverUrl = "https://cyrisia.com/api/cover?series=${URLEncoder.encode(decodedSeries, "UTF-8")}&v=${URLEncoder.encode(filename, "UTF-8")}"
                }
                volumes.add(
                    EpubVolumeCandidate(
                        title = cleanVolumeTitle(filename),
                        url = readerUrl,
                        sizeBytes = size,
                        refererUrl = cleanUrl,
                        isReaderPage = true
                    )
                )
            }

            // Si c'est clairement un webnovel sans aucun EPUB, retourner null
            if (contentTypeStr == "webnovel" && volumes.isEmpty()) return null
        }

        // Repli HTML si l'API n'a pas renvoyé les volumes (ex: tests hors-ligne)
        if (volumes.isEmpty() && !html.isNullOrBlank()) {
            val doc = Jsoup.parse(html, cleanUrl)
            val seen = HashSet<String>()
            doc.select("a[href]").forEach { a ->
                val abs = a.absUrl("href").ifBlank { a.attr("href") }.trim()
                val absPath = abs.substringBefore('?').substringBefore('#')
                if (absPath.endsWith(".epub", ignoreCase = true) && seen.add(abs)) {
                    val label = a.text().trim().ifBlank {
                        cleanVolumeTitle(CyrisiaParser.decodeUrlPart(absPath.substringAfterLast('/')))
                    }
                    volumes.add(
                        EpubVolumeCandidate(
                            title = label,
                            url = abs,
                            refererUrl = cleanUrl,
                            isReaderPage = abs.lowercase(Locale.ROOT).contains("/read/")
                        )
                    )
                }
            }
            if (coverUrl.isBlank()) {
                coverUrl = doc.selectFirst("img[src*='/api/cover']")?.absUrl("src") ?: ""
            }
            doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }?.let { title = it }
        }

        if (volumes.isEmpty()) return null

        val sortedVolumes = volumes.sortedWith(compareBy(EpubImporter.naturalStringComparator()) { it.title })
        return DetectedEpubCollection(
            seriesTitle = title,
            sourceUrl = cleanUrl,
            author = author,
            coverUrl = coverUrl,
            synopsis = synopsis,
            genres = genres,
            volumes = sortedVolumes,
            sourceSite = "cyrisia.com"
        )
    }

    // -------------------------------------------------------------------------
    // 3. staging.ranobe.app (/novel/{id} et /reader/{id})
    // -------------------------------------------------------------------------
    internal fun detectRanobe(
        url: String,
        html: String?,
        sniffedEpubUrl: String? = null
    ): DetectedEpubCollection? {
        if (html.isNullOrBlank()) return null
        val doc = Jsoup.parse(html, url)

        // Ignorer la page de connexion /auth
        if (url.lowercase(Locale.ROOT).contains("/auth")) return null

        // Cas A : page lecteur (/reader/{volumeId})
        if (RANOBE_READER_REGEX.containsMatchIn(url)) {
            val header = doc.selectFirst("header")
            val headerParagraphs = header?.select("p")
                ?.map { it.text().trim() }
                ?.filter { it.isNotBlank() }
                ?: emptyList()

            val volumeTitle = headerParagraphs.getOrNull(0)
                ?: doc.title().takeIf { it.isNotBlank() && !it.startsWith("Ranobe") }
                ?: "Volume Ranobe"
            val seriesTitle = headerParagraphs.getOrNull(1)
                ?: guessSeriesTitleFromVolumeName(volumeTitle)

            val novelBackLink = header?.selectFirst("a[href*='/novel/']")
                ?.absUrl("href")?.ifBlank { null }
            val sourceUrl = novelBackLink ?: url.substringBefore('?').substringBefore('#')

            val cleanReaderUrl = url.substringBefore('?').substringBefore('#')
            val volume = EpubVolumeCandidate(
                title = volumeTitle,
                url = cleanReaderUrl,
                refererUrl = cleanReaderUrl,
                isReaderPage = sniffedEpubUrl.isNullOrBlank(),
                directDownloadUrl = sniffedEpubUrl
            )

            return DetectedEpubCollection(
                seriesTitle = seriesTitle,
                sourceUrl = sourceUrl,
                author = "Ranobe",
                volumes = listOf(volume),
                sourceSite = "staging.ranobe.app"
            )
        }

        // Cas B : fiche roman (/novel/{seriesId}) listant tous les volumes (/reader/{id})
        if (RANOBE_NOVEL_REGEX.containsMatchIn(url)) {
            val seriesTitle = doc.selectFirst("main h1, article h1, h1")?.text()?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("Ranobe", ignoreCase = true) }
                ?: doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
                    ?.substringBefore(" - Ranobe")?.takeIf { it.isNotBlank() }
                ?: "Light Novel Ranobe"

            val coverUrl = doc.select("main img, article img").firstOrNull { img ->
                val src = img.absUrl("src").ifBlank { img.attr("src") }
                src.isNotBlank() && !src.contains("favicon") && !src.contains("/icons/")
            }?.let { it.absUrl("src").ifBlank { it.attr("src") } } ?: ""

            val synopsis = doc.select("main p, article p")
                .map { it.text().trim() }
                .firstOrNull { it.length >= 60 } ?: ""

            val volumes = mutableListOf<EpubVolumeCandidate>()
            val seenReaderIds = HashSet<String>()

            doc.select("a[href*='/reader/']").forEach { a ->
                val absUrl = a.absUrl("href").ifBlank { a.attr("href") }.trim()
                    .substringBefore('?').substringBefore('#')
                val match = RANOBE_READER_REGEX.find(absUrl) ?: return@forEach
                val readerId = match.groupValues[1]
                if (!seenReaderIds.add(readerId)) return@forEach

                val rawText = a.text().trim()
                val label = when {
                    rawText.isNotBlank() && !rawText.equals("Read", ignoreCase = true) &&
                        !rawText.equals("Continue", ignoreCase = true) &&
                        !rawText.equals("Start reading", ignoreCase = true) -> rawText
                    else -> {
                        val cardText = a.parent()?.text()?.trim()
                            ?.replace(Regex("\\b(Read|Continue|Start reading)\\b", RegexOption.IGNORE_CASE), "")
                            ?.trim()
                        if (!cardText.isNullOrBlank() && cardText.length <= 120) cardText
                        else "$seriesTitle — Vol. ${volumes.size + 1}"
                    }
                }

                volumes.add(
                    EpubVolumeCandidate(
                        title = label,
                        url = absUrl,
                        refererUrl = url,
                        isReaderPage = true
                    )
                )
            }

            if (volumes.isEmpty()) return null

            val sorted = volumes.sortedWith(compareBy(EpubImporter.naturalStringComparator()) { it.title })
            return DetectedEpubCollection(
                seriesTitle = seriesTitle,
                sourceUrl = url.substringBefore('?').substringBefore('#'),
                author = "Ranobe",
                coverUrl = coverUrl,
                synopsis = synopsis,
                volumes = sorted,
                sourceSite = "staging.ranobe.app"
            )
        }

        return null
    }

    // -------------------------------------------------------------------------
    // 4. Générique (toute page contenant des liens .epub)
    // -------------------------------------------------------------------------
    private fun detectGenericEpubLinks(url: String, html: String?): DetectedEpubCollection? {
        if (html.isNullOrBlank()) return null
        val doc = Jsoup.parse(html, url)
        val volumes = extractDirectEpubLinksFromDoc(doc, url)
        if (volumes.isEmpty()) return null
        val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: guessSeriesTitleFromVolumeName(volumes.first().title)
        return DetectedEpubCollection(
            seriesTitle = title,
            sourceUrl = url.substringBefore('?').substringBefore('#'),
            volumes = volumes,
            sourceSite = extractHost(url)
        )
    }

    private fun extractDirectEpubLinksFromDoc(doc: Document, pageUrl: String): List<EpubVolumeCandidate> {
        val volumes = mutableListOf<EpubVolumeCandidate>()
        val seenUrls = HashSet<String>()

        doc.select("a[href]").forEach { a ->
            val absUrl = a.absUrl("href").ifBlank { a.attr("href") }.trim()
            if (absUrl.isBlank() || absUrl.startsWith("javascript:", ignoreCase = true)) return@forEach
            val pathNoQuery = absUrl.substringBefore('?').substringBefore('#')
            if (!pathNoQuery.endsWith(".epub", ignoreCase = true)) return@forEach
            if (!seenUrls.add(absUrl)) return@forEach

            val decodedFile = decodeUrlPart(pathNoQuery.substringAfterLast('/'))
            val linkText = a.text().trim()
            val rawLabel = if (linkText.isNotBlank() && !linkText.equals("download", ignoreCase = true)) {
                linkText
            } else {
                decodedFile
            }
            val sizeBytes = extractRowSizeBytes(a)

            volumes.add(
                EpubVolumeCandidate(
                    title = cleanVolumeTitle(rawLabel),
                    url = absUrl,
                    sizeBytes = sizeBytes,
                    refererUrl = pageUrl,
                    isReaderPage = false,
                    directDownloadUrl = absUrl
                )
            )
        }

        return volumes.sortedWith(compareBy(EpubImporter.naturalStringComparator()) { it.title })
    }

    private fun extractRowSizeBytes(anchor: org.jsoup.nodes.Element): Long? {
        val row = anchor.closest("li, tr") ?: return null
        val sizeText = row.selectFirst(".size, td.size, span.size")?.text() ?: row.text()
        val match = SIZE_TEXT_REGEX.find(sizeText) ?: return null
        val value = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        return when (match.groupValues[2].lowercase(Locale.ROOT)) {
            "go", "gb" -> (value * 1024 * 1024 * 1024).toLong()
            "mo", "mb" -> (value * 1024 * 1024).toLong()
            "ko", "kb" -> (value * 1024).toLong()
            else -> value.toLong()
        }
    }

    internal fun cleanVolumeTitle(raw: String): String {
        return raw.removeSuffix(".epub").removeSuffix(".EPUB")
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { "Volume EPUB" }
    }

    internal fun guessSeriesTitleFromVolumeName(volumeTitle: String): String {
        val cleaned = volumeTitle
            .replace(Regex("""\s*\[[^\]]*\]\s*"""), " ")
            .replace(Regex("""\s*\([^)]*\)\s*"""), " ")
            .replace(Regex("""(?i)\s*[-–—:,]?\s*(?:vol(?:ume)?\.?|tome|v)\s*\d+(?:\.\d+)?.*$"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '-', '–', ':')
        return cleaned.ifBlank { volumeTitle }
    }

    private fun decodeUrlPart(value: String): String {
        return runCatching {
            URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(value)
    }

    private fun extractHost(url: String): String {
        return url.substringAfter("://", url).substringBefore('/').removePrefix("www.")
    }
}
