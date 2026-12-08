package com.nahrahviing.lecteurnovel.data.epub

import android.content.Context
import com.nahrahviing.lecteurnovel.data.network.AnubisSolver
import com.nahrahviing.lecteurnovel.data.network.parsers.CyrisiaParser
import com.nahrahviing.lecteurnovel.util.NetworkUtils
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.jsoup.Jsoup
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * Téléchargeur robuste de fichiers `.epub` distants.
 *
 * Gère automatiquement :
 * - Les cookies de session partagés avec la WebView (`CookieManager`)
 * - Le challenge anti-bot Anubis SHA-256 (`server.elscione.com`)
 * - Les redirections HTTP/HTTPS cross-host (sans fuite de cookies sur un domaine tiers signé S3/R2)
 * - La résolution des pages lecteurs `epub.js` (`staging.ranobe.app/reader/{id}` et `cyrisia.com/read/...epub`)
 * - La vérification de la signature ZIP (`PK\x03\x04`)
 */
object EpubRemoteDownloader {

    private val CYRISIA_EPUB_PATH_REGEX = Regex(
        """(["'])((?:https?://[^"']+)?/(?:bibi-bookshelf|bookshelf|api/[^"']*)/[^"']+\.epub(?:\?[^"']*)?)\1""",
        RegexOption.IGNORE_CASE
    )

    suspend fun downloadVolumeEpub(
        context: Context,
        volume: EpubVolumeCandidate,
        seriesTitle: String,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        val outDir = File(context.getExternalFilesDir(null), "imported_epubs")
        if (!outDir.exists()) outDir.mkdirs()

        val safeSeries = EpubGenerator.getSafeTitle(seriesTitle)
        val safeVol = EpubGenerator.getSafeTitle(volume.title)
        val hash = sha256ShortHex(volume.url)
        val destFile = File(outDir, "${safeSeries}_${safeVol}_$hash.epub")
        val tempFile = File(outDir, "${destFile.name}.part")

        var targetUrl = volume.directDownloadUrl?.takeIf { it.isNotBlank() } ?: volume.url
        var referer = volume.refererUrl ?: volume.url
        var extraHeaders = emptyMap<String, String>()

        // Si le lien pointe vers une page lecteur (ex: Ranobe /reader/26670 ou Cyrisia /read/...epub),
        // résoudre l'URL réelle du fichier binaire EPUB avant le téléchargement.
        if (volume.isReaderPage || targetUrl.lowercase(Locale.ROOT).contains("cyrisia.com/read/") ||
            targetUrl.lowercase(Locale.ROOT).contains("ranobe.app/reader/")
        ) {
            val resolved = resolveReaderPageToEpubUrl(targetUrl, referer)
                ?: throw IllegalStateException(
                    "Impossible de récupérer le lien EPUB depuis la page lecteur. Vérifiez que vous êtes bien connecté dans le navigateur."
                )
            targetUrl = resolved.epubUrl
            referer = resolved.refererUrl
            extraHeaders = resolved.requestHeaders
        }

        var overrideCookie: String? = null
        var attempt = 0
        var lastError: Throwable? = null
        val maxAttempts = 3

        while (attempt < maxAttempts) {
            attempt++
            yield()
            if (isCancelled()) throw CancellationException("Import EPUB annulé")

            try {
                val result = streamToFile(
                    initialUrl = targetUrl,
                    referer = referer,
                    extraHeaders = extraHeaders,
                    overrideCookie = overrideCookie,
                    tempFile = tempFile,
                    isCancelled = isCancelled,
                    onProgress = onProgress
                )

                when (result) {
                    is StreamResult.Success -> {
                        if (destFile.exists()) destFile.delete()
                        if (!tempFile.renameTo(destFile)) {
                            tempFile.copyTo(destFile, overwrite = true)
                            tempFile.delete()
                        }
                        return@withContext destFile
                    }
                    is StreamResult.AnubisChallenge -> {
                        val solvedCookie = AnubisSolver.solveAndGetCookie(
                            targetUrl = result.challengeUrl,
                            challengeHtml = result.html,
                            existingCookies = NetworkUtils.getCookiesForUrl(result.challengeUrl)
                        )
                        if (!solvedCookie.isNullOrBlank()) {
                            overrideCookie = solvedCookie
                            continue
                        }
                        throw IllegalStateException("Challenge anti-bot Anubis non résolu pour ${volume.title}.")
                    }
                    is StreamResult.HtmlFallback -> {
                        if (WebViewHtmlFetcher.looksLikeBotChallenge(result.html)) {
                            // Challenge Cloudflare (ex: server.elscione.com) : ouvrir le dossier parent
                            // dans la WebView pour obtenir et flusher les cookies cf_clearance, puis retenter.
                            val challengePageUrl = referer.takeIf { it.startsWith("http", ignoreCase = true) }
                                ?: targetUrl
                            val solvedHtml = WebViewHtmlFetcher.fetchHtml(challengePageUrl)
                            val refreshedCookies = NetworkUtils.getCookiesForUrl(targetUrl)
                                ?: NetworkUtils.getCookiesForUrl(challengePageUrl)
                            if (!refreshedCookies.isNullOrBlank()) {
                                overrideCookie = mergeCookies(overrideCookie, refreshedCookies)
                            }
                            if (!solvedHtml.isNullOrBlank() && !WebViewHtmlFetcher.looksLikeBotChallenge(solvedHtml)) {
                                continue
                            }
                            throw IllegalStateException(
                                "Protection anti-bot Cloudflare active sur ce serveur. Ouvrez d'abord la page dans le navigateur intégré puis réessayez."
                            )
                        }
                        // Si le serveur a renvoyé une page HTML lecteur (ex: epub.js), tenter une résolution WebView
                        val resolved = WebViewHtmlFetcher.resolveEpubUrl(targetUrl)
                        if (resolved != null && resolved.epubUrl != targetUrl) {
                            targetUrl = resolved.epubUrl
                            referer = resolved.refererUrl
                            extraHeaders = resolved.requestHeaders
                            continue
                        }
                        throw IllegalStateException("Le serveur n'a pas renvoyé un fichier EPUB valide (session expirée ou accès restreint).")
                    }
                }
            } catch (e: CancellationException) {
                tempFile.delete()
                throw e
            } catch (e: Exception) {
                tempFile.delete()
                lastError = e
                if (attempt >= maxAttempts) break
            }
        }

        throw lastError ?: IllegalStateException("Échec du téléchargement EPUB pour ${volume.title}.")
    }

    private suspend fun resolveReaderPageToEpubUrl(
        readerUrl: String,
        referer: String
    ): WebViewHtmlFetcher.ResolvedEpubTarget? {
        val lower = readerUrl.lowercase(Locale.ROOT)

        // 1. Optimisation Cyrisia : extraire directement l'URL EPUB depuis le HTML de /read/...epub
        if (lower.contains("cyrisia.com/read/")) {
            val cyrisiaCandidate = tryResolveCyrisiaEpubFromHtml(readerUrl, referer)
            if (cyrisiaCandidate != null) return cyrisiaCandidate
        }

        // 2. Résolution universelle via WebView hors-écran (Ranobe /reader/{id}, Cyrisia fallback, etc.)
        return WebViewHtmlFetcher.resolveEpubUrl(readerUrl)
    }

    private fun tryResolveCyrisiaEpubFromHtml(
        readerUrl: String,
        referer: String
    ): WebViewHtmlFetcher.ResolvedEpubTarget? {
        return runCatching {
            val conn = Jsoup.connect(readerUrl)
                .userAgent(NetworkUtils.DEFAULT_USER_AGENT)
                .referrer(referer)
                .ignoreContentType(true)
                .ignoreHttpErrors(true)
                .timeout(15_000)
            NetworkUtils.getCookiesForUrl(readerUrl)?.let { conn.header("Cookie", it) }
            val resp = conn.execute()
            if (resp.statusCode() !in 200..299) return null
            val body = resp.body()
            val match = CYRISIA_EPUB_PATH_REGEX.find(body)
            if (match != null) {
                val raw = match.groupValues[2]
                val full = if (raw.startsWith("http", ignoreCase = true)) raw else "https://cyrisia.com$raw"
                return WebViewHtmlFetcher.ResolvedEpubTarget(
                    epubUrl = full,
                    refererUrl = readerUrl
                )
            }

            // Repli standard Cyrisia : /bibi-bookshelf/{series}/{file}
            val path = CyrisiaParser.extractPath(readerUrl)
            val suffix = path.removePrefix("/read/").trimStart('/')
            if (suffix.isNotBlank() && suffix.lowercase(Locale.ROOT).endsWith(".epub")) {
                return WebViewHtmlFetcher.ResolvedEpubTarget(
                    epubUrl = "https://cyrisia.com/bibi-bookshelf/$suffix",
                    refererUrl = readerUrl
                )
            }
            null
        }.getOrNull()
    }

    private sealed class StreamResult {
        object Success : StreamResult()
        data class AnubisChallenge(val challengeUrl: String, val html: String) : StreamResult()
        data class HtmlFallback(val html: String) : StreamResult()
    }

    private suspend fun streamToFile(
        initialUrl: String,
        referer: String,
        extraHeaders: Map<String, String>,
        overrideCookie: String?,
        tempFile: File,
        isCancelled: () -> Boolean,
        onProgress: suspend (Long, Long) -> Unit
    ): StreamResult {
        val initialHost = runCatching { URL(initialUrl).host.lowercase(Locale.ROOT) }.getOrDefault("")
        var currentUrl = initialUrl
        var redirects = 0

        while (redirects < 8) {
            yield()
            if (isCancelled()) throw CancellationException("Import EPUB annulé")

            val parsedUrl = URL(currentUrl)
            val protocol = parsedUrl.protocol.lowercase(Locale.ROOT)
            if (protocol != "https" && protocol != "http") {
                throw SecurityException("Protocole réseau non autorisé : $protocol")
            }
            val currentHost = parsedUrl.host.lowercase(Locale.ROOT)
            val sameHost = currentHost == initialHost || currentHost.endsWith(".$initialHost")

            val conn = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 25_000
                readTimeout = 45_000
                setRequestProperty("User-Agent", NetworkUtils.DEFAULT_USER_AGENT)
                setRequestProperty("Accept", "application/epub+zip, application/octet-stream, */*;q=0.8")
                if (sameHost) {
                    setRequestProperty("Referer", referer)
                    extraHeaders.forEach { (k, v) ->
                        if (!k.equals("Host", ignoreCase = true) && !k.equals("Cookie", ignoreCase = true)) {
                            setRequestProperty(k, v)
                        }
                    }
                    val mergedCookie = mergeCookies(NetworkUtils.getCookiesForUrl(currentUrl), overrideCookie)
                    if (!mergedCookie.isNullOrBlank()) {
                        setRequestProperty("Cookie", mergedCookie)
                    }
                }
            }

            try {
                val status = conn.responseCode
                if (status in 300..399) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("Redirection sans en-tête Location (HTTP $status)")
                    val nextUrl = URL(parsedUrl, location)
                    val nextProto = nextUrl.protocol.lowercase(Locale.ROOT)
                    if (nextProto != "https" && nextProto != "http") {
                        throw SecurityException("Redirection vers protocole non autorisé : $nextProto")
                    }
                    if (protocol == "https" && nextProto == "http") {
                        throw SecurityException("Rétrogradation HTTPS → HTTP refusée lors de la redirection.")
                    }
                    currentUrl = nextUrl.toString()
                    redirects++
                    continue
                }

                val contentType = conn.contentType?.lowercase(Locale.ROOT) ?: ""
                val isErrorStatus = status !in 200..299
                val stream = if (isErrorStatus) conn.errorStream else conn.inputStream
                    ?: throw IllegalStateException("Réponse vide du serveur (HTTP $status)")

                BufferedInputStream(stream, 16 * 1024).use { input ->
                    input.mark(64 * 1024)
                    val probe = ByteArray(4096)
                    val probeRead = input.read(probe)
                    if (probeRead <= 0) {
                        throw IllegalStateException("Fichier téléchargé vide (HTTP $status)")
                    }

                    val isZip = probeRead >= 4 &&
                        probe[0] == 0x50.toByte() &&
                        probe[1] == 0x4B.toByte() &&
                        (probe[2] == 0x03.toByte() || probe[2] == 0x05.toByte())

                    if (!isZip || isErrorStatus) {
                        input.reset()
                        val textSample = readUpTo(input, 128 * 1024).toString(Charsets.UTF_8)
                        if (AnubisSolver.isAnubisChallenge(textSample)) {
                            return StreamResult.AnubisChallenge(currentUrl, textSample)
                        }
                        if (contentType.contains("text/html") || textSample.trimStart().startsWith("<")) {
                            return StreamResult.HtmlFallback(textSample)
                        }
                        throw IllegalStateException("Réponse inattendue du serveur (HTTP $status, $contentType)")
                    }

                    // Fichier ZIP/EPUB valide : écrire sur disque en streaming
                    input.reset()
                    val totalBytes = conn.contentLengthLong
                    var downloaded = 0L
                    var lastReported = 0L

                    FileOutputStream(tempFile).use { out ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (isCancelled()) throw CancellationException("Import EPUB annulé")
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            if (downloaded - lastReported >= 128 * 1024) {
                                lastReported = downloaded
                                onProgress(downloaded, totalBytes)
                            }
                        }
                        out.flush()
                    }
                    onProgress(downloaded, if (totalBytes > 0L) totalBytes else downloaded)
                    return StreamResult.Success
                }
            } finally {
                conn.disconnect()
            }
        }

        throw IllegalStateException("Trop de redirections lors du téléchargement de l'EPUB.")
    }

    private fun mergeCookies(base: String?, extra: String?): String? {
        if (base.isNullOrBlank()) return extra?.takeIf { it.isNotBlank() }
        if (extra.isNullOrBlank()) return base
        val map = linkedMapOf<String, String>()
        for (source in listOf(base, extra)) {
            source.split(';').forEach { part ->
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0) {
                    map[trimmed.substring(0, eq).trim()] = trimmed.substring(eq + 1).trim()
                }
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun readUpTo(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buffer.size, maxBytes - total)
            val read = input.read(buffer, 0, toRead)
            if (read < 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun sha256ShortHex(value: String): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .take(6)
            .joinToString("") { "%02x".format(it) }
    }
}
