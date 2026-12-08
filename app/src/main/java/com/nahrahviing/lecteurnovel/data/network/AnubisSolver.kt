package com.nahrahviing.lecteurnovel.data.network

import android.webkit.CookieManager
import com.nahrahviing.lecteurnovel.util.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Résolveur natif du challenge anti-bot Anubis (Proof-of-Work SHA-256), utilisé notamment par
 * `server.elscione.com`.
 *
 * Permet de résoudre le challenge côté Kotlin en quelques dizaines de millisecondes lorsqu'un
 * téléchargement en arrière-plan (WorkManager) rencontre un cookie Anubis absent ou expiré.
 */
object AnubisSolver {

    private val CHALLENGE_JSON_REGEX = Regex(
        """<script[^>]*id=["']anubis_challenge["'][^>]*>(.*?)</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    fun isAnubisChallenge(html: String?): Boolean {
        if (html.isNullOrBlank()) return false
        return html.contains("anubis_challenge", ignoreCase = true) ||
            html.contains("/.within.website/x/cmd/anubis/", ignoreCase = true)
    }

    data class PowSolution(
        val id: String,
        val nonce: Long,
        val hashHex: String,
        val elapsedMs: Long
    )

    /**
     * Calcule la preuve de travail SHA-256 pour un bloc JSON `anubis_challenge`.
     */
    fun solveProofOfWork(challengeJson: String, maxIterations: Long = 5_000_000L): PowSolution? {
        val root = runCatching { Json.parseToJsonElement(challengeJson).jsonObject }.getOrNull() ?: return null
        val challengeObj = root["challenge"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: return null
        val rulesObj = root["rules"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: return null

        val id = challengeObj["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return null
        val randomData = challengeObj["randomData"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return null
        val difficulty = (rulesObj["difficulty"]?.jsonPrimitive?.intOrNull ?: 4).coerceIn(1, 7)

        val fullZeroBytes = difficulty / 2
        val hasHalfByte = (difficulty % 2) == 1
        val digest = MessageDigest.getInstance("SHA-256")
        val startMs = System.currentTimeMillis()

        var nonce = 0L
        while (nonce < maxIterations) {
            val input = "$randomData$nonce".toByteArray(Charsets.UTF_8)
            val hash = digest.digest(input)
            if (matchesLeadingZeroNibbles(hash, fullZeroBytes, hasHalfByte)) {
                val hex = hash.joinToString("") { "%02x".format(it) }
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                return PowSolution(id = id, nonce = nonce, hashHex = hex, elapsedMs = elapsed)
            }
            nonce++
        }
        return null
    }

    /**
     * Résout le challenge Anubis présent dans [challengeHtml] pour [targetUrl] et retourne le cookie
     * d'authentification obtenu (et le synchronise avec [CookieManager] si disponible).
     */
    suspend fun solveAndGetCookie(
        targetUrl: String,
        challengeHtml: String,
        existingCookies: String? = null
    ): String? = withContext(Dispatchers.IO) {
        val jsonText = CHALLENGE_JSON_REGEX.find(challengeHtml)?.groupValues?.get(1)?.trim()
            ?: return@withContext null
        val solution = solveProofOfWork(jsonText) ?: return@withContext null

        val parsed = URL(targetUrl)
        val proto = parsed.protocol.lowercase()
        if (proto != "https" && proto != "http") return@withContext null
        val origin = "$proto://${parsed.host}" +
            if (parsed.port != -1 && parsed.port != parsed.defaultPort) ":${parsed.port}" else ""
        val redir = URLEncoder.encode(targetUrl, "UTF-8")
        val passUrl = "$origin/.within.website/x/cmd/anubis/api/pass-challenge" +
            "?id=${URLEncoder.encode(solution.id, "UTF-8")}" +
            "&response=${solution.hashHex}" +
            "&nonce=${solution.nonce}" +
            "&redir=$redir" +
            "&elapsedTime=${solution.elapsedMs}"

        val conn = (URL(passUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", NetworkUtils.DEFAULT_USER_AGENT)
            setRequestProperty("Referer", targetUrl)
            if (!existingCookies.isNullOrBlank()) {
                setRequestProperty("Cookie", existingCookies)
            }
        }

        try {
            val status = conn.responseCode
            if (status !in 200..399) return@withContext null

            val setCookies = conn.headerFields
                .filterKeys { it.equals("Set-Cookie", ignoreCase = true) }
                .values
                .flatten()

            val cookiePairs = mutableListOf<String>()
            for (header in setCookies) {
                val pair = header.substringBefore(';').trim()
                if (pair.contains('=')) {
                    cookiePairs.add(pair)
                    runCatching {
                        val cm = CookieManager.getInstance()
                        cm.setCookie(origin, header)
                    }
                }
            }
            runCatching { CookieManager.getInstance().flush() }

            if (cookiePairs.isEmpty()) return@withContext null
            cookiePairs.joinToString("; ")
        } finally {
            conn.disconnect()
        }
    }

    private fun matchesLeadingZeroNibbles(
        hash: ByteArray,
        fullZeroBytes: Int,
        hasHalfByte: Boolean
    ): Boolean {
        for (i in 0 until fullZeroBytes) {
            if (hash[i].toInt() != 0) return false
        }
        if (hasHalfByte) {
            if ((hash[fullZeroBytes].toInt() and 0xF0) != 0) return false
        }
        return true
    }
}
