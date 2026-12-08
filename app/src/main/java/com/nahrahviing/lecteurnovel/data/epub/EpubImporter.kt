package com.nahrahviing.lecteurnovel.data.epub

import android.content.Context
import com.nahrahviing.lecteurnovel.data.util.NovelContentCleaner
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Lecteur / importateur natif de fichiers EPUB (EPUB 2 & EPUB 3).
 *
 * Extrait les métadonnées (titre, auteur, synopsis, genres, langue), la couverture éventuelle,
 * la table des matières (NAV EPUB 3 et NCX EPUB 2) ainsi que l'ensemble des chapitres du spine
 * sous forme de texte propre directement lisible dans le lecteur de l'application.
 */
object EpubImporter {

    private data class ManifestItem(
        val id: String,
        val href: String,
        val fullPath: String,
        val mediaType: String,
        val properties: String
    )

    private val NON_STORY_TITLES = setOf(
        "cover", "couverture", "title page", "titlepage", "page de titre",
        "table of contents", "contents", "toc", "sommaire", "table des matières",
        "copyright", "colophon", "credits", "imprint", "halftitle", "half title",
        "frontmatter", "navigation", "newsletter", "yen press", "seven seas", "j-novel club"
    )

    private val NATURAL_NUMBER_REGEX = Regex("""(\d+|\D+)""")

    internal const val MAX_TEXT_ENTRY_BYTES = 10 * 1024 * 1024 // 10 Mo max par fichier XML/XHTML
    internal const val MAX_COVER_ENTRY_BYTES = 15 * 1024 * 1024 // 15 Mo max pour l'image de couverture
    internal const val MAX_TOTAL_UNCOMPRESSED_BYTES = 150L * 1024L * 1024L // 150 Mo cumulés max par EPUB

    fun parseEpubFile(
        epubFile: File,
        fallbackTitle: String = "Light Novel",
        maxEntryBytes: Int = MAX_TEXT_ENTRY_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES
    ): ParsedEpubBook {
        require(epubFile.exists() && epubFile.length() > 0L) {
            "Fichier EPUB introuvable ou vide."
        }

        ZipFile(epubFile).use { zip ->
            val entriesByPath = linkedMapOf<String, ZipEntry>()
            val entriesByLowerPath = hashMapOf<String, ZipEntry>()
            val enumeration = zip.entries()
            while (enumeration.hasMoreElements()) {
                val entry = enumeration.nextElement()
                if (entry.isDirectory) continue
                val normalized = normalizeZipPath(entry.name) ?: continue
                entriesByPath[normalized] = entry
                entriesByLowerPath[normalized.lowercase(Locale.ROOT)] = entry
            }

            fun findEntry(path: String): ZipEntry? {
                val norm = normalizeZipPath(path) ?: return null
                entriesByPath[norm]?.let { return it }
                entriesByLowerPath[norm.lowercase(Locale.ROOT)]?.let { return it }
                val decoded = runCatching { URLDecoder.decode(norm, "UTF-8") }.getOrNull()
                if (!decoded.isNullOrBlank() && decoded != norm) {
                    val decodedNorm = normalizeZipPath(decoded)
                    if (decodedNorm != null) {
                        entriesByPath[decodedNorm]?.let { return it }
                        entriesByLowerPath[decodedNorm.lowercase(Locale.ROOT)]?.let { return it }
                    }
                }
                return null
            }

            var totalBytesRead = 0L

            fun readBytes(path: String, entryLimit: Int = maxEntryBytes): ByteArray? {
                val entry = findEntry(path) ?: return null
                if (entry.size > entryLimit.toLong()) {
                    throw IllegalArgumentException(
                        "Entrée EPUB trop volumineuse (${entry.name}) : limite de ${entryLimit / (1024 * 1024)} Mo dépassée."
                    )
                }
                return zip.getInputStream(entry).use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1024)
                    var entryBytes = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        entryBytes += read
                        totalBytesRead += read
                        if (entryBytes > entryLimit.toLong()) {
                            throw IllegalArgumentException(
                                "Entrée EPUB trop volumineuse (${entry.name}) : limite de taille dépassée."
                            )
                        }
                        if (totalBytesRead > maxTotalBytes) {
                            throw IllegalArgumentException(
                                "Archive EPUB trop volumineuse après décompression (limite de sécurité atteinte)."
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                }
            }

            fun readText(path: String): String? {
                val bytes = readBytes(path, maxEntryBytes) ?: return null
                return bytes.toString(Charsets.UTF_8)
            }

            // 1. Localiser le fichier OPF via META-INF/container.xml
            val opfPath = locateOpfPath(readText("META-INF/container.xml"), entriesByPath.keys)
            val opfBaseDir = opfPath?.substringBeforeLast('/', "") ?: ""

            var title = cleanTitleFallback(fallbackTitle)
            var author = "Auteur inconnu"
            var synopsis = ""
            val genres = mutableListOf<String>()
            var language: String? = null
            var coverBytes: ByteArray? = null
            var coverExt = "jpg"
            val manifestById = linkedMapOf<String, ManifestItem>()
            val spineIds = mutableListOf<String>()
            var ncxId: String? = null
            var coverMetaId: String? = null

            if (opfPath != null) {
                val opfXml = readText(opfPath)
                if (!opfXml.isNullOrBlank()) {
                    val opfDoc = Jsoup.parse(opfXml, "", Parser.xmlParser())

                    opfDoc.selectFirst("dc|title, title")?.text()?.trim()
                        ?.takeIf { it.isNotBlank() }?.let { title = it }

                    val creators = opfDoc.select("dc|creator, creator")
                        .map { it.text().trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
                    if (creators.isNotEmpty()) {
                        author = creators.joinToString(", ")
                    }

                    opfDoc.selectFirst("dc|description, description")?.text()?.trim()
                        ?.takeIf { it.isNotBlank() }?.let { rawDesc ->
                            synopsis = NovelContentCleaner.cleanToPlainText(rawDesc, title)
                        }

                    opfDoc.select("dc|subject, subject").forEach { el ->
                        val g = el.text().trim()
                        if (g.isNotBlank() && !genres.contains(g)) {
                            genres.add(g)
                        }
                    }

                    language = opfDoc.selectFirst("dc|language, language")?.text()?.trim()
                        ?.takeIf { it.isNotBlank() }

                    coverMetaId = opfDoc.select("meta[name=cover]")
                        .firstOrNull()?.attr("content")?.trim()
                        ?.takeIf { it.isNotBlank() }

                    opfDoc.select("manifest > item").forEach { item ->
                        val id = item.attr("id").trim()
                        val href = item.attr("href").trim()
                        if (id.isNotBlank() && href.isNotBlank()) {
                            val resolved = resolveRelativePath(opfBaseDir, href)
                            manifestById[id] = ManifestItem(
                                id = id,
                                href = href,
                                fullPath = resolved,
                                mediaType = item.attr("media-type").trim().lowercase(Locale.ROOT),
                                properties = item.attr("properties").trim().lowercase(Locale.ROOT)
                            )
                        }
                    }

                    val spineEl = opfDoc.selectFirst("spine")
                    ncxId = spineEl?.attr("toc")?.trim()?.takeIf { it.isNotBlank() }
                    opfDoc.select("spine > itemref").forEach { ref ->
                        val idref = ref.attr("idref").trim()
                        val linear = ref.attr("linear").trim()
                        if (idref.isNotBlank() && !linear.equals("no", ignoreCase = true)) {
                            spineIds.add(idref)
                        }
                    }
                }
            }

            // 2. Extraire la couverture
            val coverItem = manifestById.values.firstOrNull {
                it.properties.split(Regex("\\s+")).contains("cover-image")
            } ?: coverMetaId?.let { manifestById[it] }
                ?: manifestById.values.firstOrNull {
                    it.mediaType.startsWith("image/") &&
                        (it.id.contains("cover", ignoreCase = true) || it.href.contains("cover", ignoreCase = true))
                }

            if (coverItem != null) {
                val bytes = runCatching { readBytes(coverItem.fullPath, MAX_COVER_ENTRY_BYTES) }.getOrNull()
                if (bytes != null && bytes.size > 100) {
                    coverBytes = bytes
                    coverExt = guessImageExtension(coverItem.mediaType, coverItem.fullPath)
                }
            }

            // 3. Construire la table des titres (EPUB 3 NAV + EPUB 2 NCX)
            val tocTitleByPath = linkedMapOf<String, String>()
            val navItem = manifestById.values.firstOrNull {
                it.properties.split(Regex("\\s+")).contains("nav")
            }
            if (navItem != null) {
                val navHtml = readText(navItem.fullPath)
                if (!navHtml.isNullOrBlank()) {
                    parseNavToc(navHtml, navItem.fullPath.substringBeforeLast('/', ""), tocTitleByPath)
                }
            }
            val ncxItem = ncxId?.let { manifestById[it] }
                ?: manifestById.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
                ?: entriesByPath.keys.firstOrNull { it.endsWith(".ncx", ignoreCase = true) }?.let {
                    ManifestItem("ncx", it, it, "application/x-dtbncx+xml", "")
                }
            if (ncxItem != null) {
                val ncxXml = readText(ncxItem.fullPath)
                if (!ncxXml.isNullOrBlank()) {
                    parseNcxToc(ncxXml, ncxItem.fullPath.substringBeforeLast('/', ""), tocTitleByPath)
                }
            }

            // 4. Extraire les chapitres selon le spine (ou repli par ordre naturel des XHTML)
            val orderedPaths: List<String> = if (spineIds.isNotEmpty()) {
                spineIds.mapNotNull { id ->
                    val item = manifestById[id]
                    if (item != null && !item.properties.split(Regex("\\s+")).contains("nav")) {
                        item.fullPath
                    } else null
                }
            } else {
                entriesByPath.keys
                    .filter { path ->
                        val lower = path.lowercase(Locale.ROOT)
                        (lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm")) &&
                            !lower.contains("nav.") && !lower.endsWith("/nav.xhtml")
                    }
                    .sortedWith(naturalPathComparator())
            }

            val chapters = mutableListOf<ParsedEpubChapter>()
            val allFallbackCandidates = mutableListOf<ParsedEpubChapter>()

            for (docPath in orderedPaths) {
                val htmlContent = readText(docPath) ?: continue
                val extracted = extractChapterFromXhtml(
                    xhtml = htmlContent,
                    docPath = docPath,
                    tocTitleByPath = tocTitleByPath,
                    bookTitle = title
                ) ?: continue

                allFallbackCandidates.add(extracted)

                if (!shouldSkipFrontMatter(extracted.title, docPath, extracted.content)) {
                    chapters.add(extracted)
                }
            }

            val finalChapters = if (chapters.isNotEmpty()) chapters else allFallbackCandidates
            val numberedChapters = finalChapters.mapIndexed { idx, ch ->
                val cleanTitle = ch.title.ifBlank { "Chapitre ${idx + 1}" }
                ch.copy(title = cleanTitle)
            }

            return ParsedEpubBook(
                title = title,
                author = author,
                synopsis = synopsis,
                genres = genres,
                language = language,
                coverBytes = coverBytes,
                coverExtension = coverExt,
                chapters = numberedChapters
            )
        }
    }

    fun saveCoverLocally(
        context: Context,
        coverBytes: ByteArray,
        extension: String,
        uniqueKey: String
    ): String {
        val coversDir = File(context.filesDir, "epub_covers")
        if (!coversDir.exists()) coversDir.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(uniqueKey.toByteArray(Charsets.UTF_8))
            .take(12)
            .joinToString("") { "%02x".format(it) }
        val safeExt = extension.filter { it.isLetterOrDigit() }.ifBlank { "jpg" }
        val file = File(coversDir, "cover_$digest.$safeExt")
        file.writeBytes(coverBytes)
        return "file://${file.absolutePath}"
    }

    private fun locateOpfPath(containerXml: String?, allPaths: Set<String>): String? {
        if (!containerXml.isNullOrBlank()) {
            val doc = Jsoup.parse(containerXml, "", Parser.xmlParser())
            val fullPath = doc.selectFirst("rootfile[full-path]")?.attr("full-path")?.trim()
            if (!fullPath.isNullOrBlank()) {
                return normalizeZipPath(fullPath)
            }
        }
        return allPaths.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
    }

    private fun parseNavToc(navHtml: String, navBaseDir: String, outMap: MutableMap<String, String>) {
        val doc = Jsoup.parse(navHtml)
        val nav = doc.selectFirst("nav[epub|type=toc], nav[role=doc-toc], nav#toc, nav") ?: doc
        nav.select("a[href]").forEach { a ->
            val label = a.text().trim()
            val href = a.attr("href").trim().substringBefore('#')
            if (label.isNotBlank() && href.isNotBlank()) {
                val resolved = resolveRelativePath(navBaseDir, href).lowercase(Locale.ROOT)
                outMap.putIfAbsent(resolved, label)
            }
        }
    }

    private fun parseNcxToc(ncxXml: String, ncxBaseDir: String, outMap: MutableMap<String, String>) {
        val doc = Jsoup.parse(ncxXml, "", Parser.xmlParser())
        doc.select("navPoint").forEach { navPoint ->
            val label = navPoint.selectFirst("> navLabel > text, navLabel text")?.text()?.trim() ?: ""
            val src = navPoint.selectFirst("> content, content")?.attr("src")?.trim()?.substringBefore('#') ?: ""
            if (label.isNotBlank() && src.isNotBlank()) {
                val resolved = resolveRelativePath(ncxBaseDir, src).lowercase(Locale.ROOT)
                outMap.putIfAbsent(resolved, label)
            }
        }
    }

    private fun extractChapterFromXhtml(
        xhtml: String,
        docPath: String,
        tocTitleByPath: Map<String, String>,
        bookTitle: String
    ): ParsedEpubChapter? {
        val doc = Jsoup.parse(xhtml)
        val body = doc.body() ?: return null

        val lowerKey = docPath.lowercase(Locale.ROOT)
        val tocTitle = tocTitleByPath[lowerKey]
        val headingTitle = body.selectFirst("h1, h2, h3, .chapter-title, .title")?.text()?.trim()
            ?.takeIf { it.length in 1..160 }
        val headTitle = doc.title().trim()
            .takeIf { it.isNotBlank() && !it.equals(bookTitle, ignoreCase = true) && !it.equals("unknown", ignoreCase = true) }

        val resolvedTitle = tocTitle ?: headingTitle ?: headTitle ?: ""

        val cloned = body.clone()
        cloned.select("script, style, svg, nav, audio, video").remove()

        // Extraire le texte en préservant la structure par paragraphes
        val text = extractReadableText(cloned, bookTitle, resolvedTitle)
        if (text.isBlank()) return null

        return ParsedEpubChapter(
            title = resolvedTitle,
            href = docPath,
            content = text
        )
    }

    private fun extractReadableText(
        body: org.jsoup.nodes.Element,
        bookTitle: String,
        chapterTitle: String
    ): String {
        val blocks = body.select("p, h1, h2, h3, h4, blockquote, li, pre")
        val raw = if (blocks.isNotEmpty()) {
            val sb = StringBuilder()
            for (block in blocks) {
                // Éviter les doublons si un <p> est imbriqué dans un <blockquote> ou <li>
                if (block.tagName() in setOf("blockquote", "li") && block.select("p").isNotEmpty()) {
                    continue
                }
                val html = block.html()
                    .replace(Regex("(?i)<br\\s*/?>"), "\n")
                val cleanedBlock = Jsoup.parse(html).text().replace('\u00A0', ' ').trim()
                if (cleanedBlock.isNotBlank()) {
                    sb.append(cleanedBlock).append("\n\n")
                }
            }
            sb.toString()
        } else {
            NovelContentCleaner.cleanToPlainText(body.html(), bookTitle)
        }

        val paragraphs = NovelContentCleaner.formatToParagraphs(raw, bookTitle).toMutableList()
        // Retirer le premier paragraphe s'il répète exactement le titre du chapitre
        if (paragraphs.size > 1 && chapterTitle.isNotBlank() &&
            paragraphs.first().equals(chapterTitle.trim(), ignoreCase = true)
        ) {
            paragraphs.removeAt(0)
        }
        return paragraphs.joinToString("\n\n")
    }

    private fun shouldSkipFrontMatter(title: String, docPath: String, content: String): Boolean {
        val lowerTitle = title.trim().lowercase(Locale.ROOT)
        val fileName = docPath.substringAfterLast('/').substringBeforeLast('.').lowercase(Locale.ROOT)
        val isShort = content.length < 300
        if (content.length < 25) return true
        if (isShort && (lowerTitle in NON_STORY_TITLES ||
                fileName in setOf("cover", "title", "titlepage", "toc", "nav", "copyright", "colophon", "insert", "halftitle"))
        ) {
            return true
        }
        return false
    }

    private fun cleanTitleFallback(raw: String): String {
        return raw.substringBeforeLast(".epub", raw)
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { "Light Novel" }
    }

    private fun guessImageExtension(mediaType: String, path: String): String {
        return when {
            mediaType.contains("png") || path.endsWith(".png", ignoreCase = true) -> "png"
            mediaType.contains("webp") || path.endsWith(".webp", ignoreCase = true) -> "webp"
            mediaType.contains("gif") || path.endsWith(".gif", ignoreCase = true) -> "gif"
            else -> "jpg"
        }
    }

    internal fun resolveRelativePath(baseDir: String, relativeHref: String): String {
        val cleaned = relativeHref.substringBefore('#').substringBefore('?')
        val decoded = runCatching { URLDecoder.decode(cleaned, "UTF-8") }.getOrDefault(cleaned)
        val combined = if (baseDir.isBlank() || decoded.startsWith("/")) {
            decoded.trimStart('/')
        } else {
            "$baseDir/$decoded"
        }
        return normalizeZipPath(combined) ?: combined.trimStart('/')
    }

    internal fun normalizeZipPath(rawPath: String): String? {
        val segments = rawPath.replace('\\', '/').split('/')
        val stack = ArrayDeque<String>()
        for (segment in segments) {
            when {
                segment.isEmpty() || segment == "." -> continue
                segment == ".." -> {
                    if (stack.isEmpty()) return null
                    stack.removeLast()
                }
                else -> stack.addLast(segment)
            }
        }
        return if (stack.isEmpty()) null else stack.joinToString("/")
    }

    fun naturalStringComparator(): Comparator<String> = Comparator { a, b ->
        val tokensA = NATURAL_NUMBER_REGEX.findAll(a.lowercase(Locale.ROOT)).map { it.value }.toList()
        val tokensB = NATURAL_NUMBER_REGEX.findAll(b.lowercase(Locale.ROOT)).map { it.value }.toList()
        val count = minOf(tokensA.size, tokensB.size)
        for (i in 0 until count) {
            val ta = tokensA[i]
            val tb = tokensB[i]
            if (ta == tb) continue
            val na = ta.toLongOrNull()
            val nb = tb.toLongOrNull()
            val cmp = if (na != null && nb != null) na.compareTo(nb) else ta.compareTo(tb)
            if (cmp != 0) return@Comparator cmp
        }
        tokensA.size.compareTo(tokensB.size)
    }

    private fun naturalPathComparator(): Comparator<String> = naturalStringComparator()
}
