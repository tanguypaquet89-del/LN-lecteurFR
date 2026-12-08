package com.nahrahviing.lecteurnovel.data.util

import android.net.Uri

data class TranslatorCredits(
    val teamName: String,
    val chapterSourceUrl: String?,
    val discordUrl: String?,
    val donationUrl: String?,
    val donationPlatformName: String?,
    val detectedNotes: List<String> = emptyList()
) {
    val hasSupportOptions: Boolean
        get() = !chapterSourceUrl.isNullOrBlank() || !discordUrl.isNullOrBlank() || !donationUrl.isNullOrBlank()
}

object TranslatorCreditHelper {

    private val DISCORD_REGEX = Regex("""https?://(?:www\.)?(?:discord\.gg|discord\.com/invite)/[a-zA-Z0-9_-]+""", RegexOption.IGNORE_CASE)
    
    private val DONATION_PATTERNS = listOf(
        Pair("Tipeee", Regex("""https?://(?:www\.)?tipeee\.com/[a-zA-Z0-9_.-]+""", RegexOption.IGNORE_CASE)),
        Pair("Ko-fi", Regex("""https?://(?:www\.)?ko-fi\.com/[a-zA-Z0-9_.-]+""", RegexOption.IGNORE_CASE)),
        Pair("Patreon", Regex("""https?://(?:www\.)?patreon\.com/[a-zA-Z0-9_.-]+""", RegexOption.IGNORE_CASE)),
        Pair("PayPal", Regex("""https?://(?:www\.)?paypal\.(?:me|com)/[a-zA-Z0-9_.-]+""", RegexOption.IGNORE_CASE)),
        Pair("uTip", Regex("""https?://(?:www\.)?utip\.io/[a-zA-Z0-9_.-]+""", RegexOption.IGNORE_CASE)),
        Pair("Buy Me a Coffee", Regex("""https?://(?:www\.)?buymeacoffee\.com/[a-zA-Z0-9_.-]+""", RegexOption.IGNORE_CASE))
    )

    private val TRANSLATOR_NOTE_MARKERS = listOf(
        "ndt", "[ndt]", "(ndt", "ndt:", "ndt :",
        "note du traducteur", "note de la trad", "note de traduction",
        "mot de la trad", "mot du traducteur", "remerciements"
    )

    fun resolveCredits(
        novelUrl: String?,
        chapterUrl: String?,
        paragraphs: List<String>,
        author: String? = null
    ): TranslatorCredits {
        val targetUrl = chapterUrl ?: novelUrl ?: ""
        val host = try {
            if (targetUrl.startsWith("http")) Uri.parse(targetUrl).host?.lowercase() else null
        } catch (_: Exception) {
            null
        }

        var teamName = when {
            host?.contains("novelfrance") == true -> "Novel France"
            host?.contains("soreyawari") == true -> "Soreyawari"
            host?.contains("chireads") == true -> "ChiReads"
            host?.contains("trad-index") == true -> "Trad-Index"
            host?.contains("purrfiction") == true -> "Purrfiction"
            !host.isNullOrBlank() -> {
                val cleanHost = host.removePrefix("www.").substringBefore(".")
                cleanHost.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
            !author.isNullOrBlank() && author != "Auteur inconnu" -> "Trad. $author"
            else -> "Équipe de Traduction"
        }

        var detectedDiscord: String? = null
        var detectedDonation: String? = null
        var donationPlatformName: String? = null
        val detectedNotes = mutableListOf<String>()

        // 1. Analyse des paragraphes du chapitre pour détecter Discord, dons et NDT
        val fullContent = paragraphs.joinToString("\n")
        
        val discordMatch = DISCORD_REGEX.find(fullContent)
        if (discordMatch != null) {
            detectedDiscord = discordMatch.value
        }

        for ((platform, regex) in DONATION_PATTERNS) {
            val match = regex.find(fullContent)
            if (match != null) {
                detectedDonation = match.value
                donationPlatformName = platform
                break
            }
        }

        // Détection des NDT (Notes du traducteur)
        for (p in paragraphs) {
            val lower = p.lowercase().trim()
            if (TRANSLATOR_NOTE_MARKERS.any { marker -> lower.startsWith(marker) || lower.contains("[$marker]") }) {
                detectedNotes.add(p.trim())
            }
        }

        // 2. Fallbacks réputés pour les équipes connues si non détectés dans le texte du chapitre
        if (detectedDiscord == null) {
            detectedDiscord = when {
                host?.contains("novelfrance") == true -> "https://discord.gg/novelfrance"
                host?.contains("soreyawari") == true -> "https://discord.gg/soreyawari"
                else -> null
            }
        }

        if (detectedDonation == null) {
            if (host?.contains("novelfrance") == true) {
                detectedDonation = "https://novelfrance.fr"
                donationPlatformName = "Site Officiel"
            }
        }

        // Vérifier si l'URL source est valide (http/https) pour être ouverte
        val validChapterUrl = if (chapterUrl?.startsWith("http", ignoreCase = true) == true) chapterUrl
                              else if (novelUrl?.startsWith("http", ignoreCase = true) == true) novelUrl
                              else null

        return TranslatorCredits(
            teamName = teamName,
            chapterSourceUrl = validChapterUrl,
            discordUrl = detectedDiscord,
            donationUrl = detectedDonation,
            donationPlatformName = donationPlatformName,
            detectedNotes = detectedNotes
        )
    }
}
