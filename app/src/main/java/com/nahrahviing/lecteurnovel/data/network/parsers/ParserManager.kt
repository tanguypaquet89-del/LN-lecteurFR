package com.nahrahviing.lecteurnovel.data.network.parsers

import com.nahrahviing.lecteurnovel.data.model.NovelInfo
import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicParserManager

/**
 * Orchestrateur central des parseurs de sites webnovels.
 *
 * Architecture hybride (ordre de priorité) :
 * 1. Parseurs dynamiques personnalisés importés par l'utilisateur (`isCustom == true`) :
 *    permettent de surcharger ou d'ajouter une source sans recompiler l'application.
 * 2. Parseurs statiques natifs ([SiteParser]) : implémentations Kotlin dédiées pour les plateformes
 *    nécessitant une logique d'API, de déchiffrement, de pagination ou de nettoyage anti-scraping.
 * 3. Parseurs dynamiques intégrés depuis les assets (`isCustom == false`) :
 *    prennent en charge les sources additionnelles configurées en JSON (ex: WuxiaWorld).
 */
object ParserManager {
    /**
     * Liste ordonnée des parseurs statiques natifs.
     */
    private val staticParsers = listOf(
        NovelFranceParser(),
        PurrfictionParser(),
        TradIndexParser(),
        ChiReadsParser(),
        SoreyawariParser(),
        RoyalRoadParser(),
        SixNineShubaParser(),
        UukanshuParser(),
        SobqgParser(),
        Bqg693Parser(),
        BiqugeTwParser(),
        CyrisiaParser()
    )

    /**
     * Détermine si l'URL courante correspond à une fiche descriptive de roman
     * (pour afficher le bouton flottant "Télécharger / Lire le roman").
     */
    fun isNovelPage(url: String): Boolean {
        val dynamic = DynamicParserManager.getParsers()

        // 1. Parseurs personnalisés utilisateur (prioritaires s'ils reconnaissent le domaine)
        val customMatch = dynamic.firstOrNull { it.config.isCustom && runCatching { it.canParse(url) }.getOrDefault(false) }
        if (customMatch != null) return runCatching { customMatch.isNovelUrl(url) }.getOrDefault(false)

        // 2. Parseurs statiques natifs
        val staticMatch = staticParsers.firstOrNull { runCatching { it.canParse(url) }.getOrDefault(false) }
        if (staticMatch != null) return runCatching { staticMatch.isNovelUrl(url) }.getOrDefault(false)

        // 3. Parseurs dynamiques intégrés (assets)
        return dynamic.any { !it.config.isCustom && runCatching { it.isNovelUrl(url) }.getOrDefault(false) }
    }

    /**
     * Extrait les métadonnées complètes et la liste des chapitres d'un roman.
     */
    suspend fun extractNovel(url: String, html: String? = null): NovelInfo? {
        val dynamic = DynamicParserManager.getParsers()

        // 1. Parseur dynamique personnalisé (utilisateur)
        val customDynamic = dynamic.firstOrNull { it.config.isCustom && it.isNovelUrl(url) }
            ?: dynamic.firstOrNull { it.config.isCustom && it.canParse(url) }
        if (customDynamic != null) {
            val res = customDynamic.extractNovel(url, html)
            if (res != null) return res
        }

        // 2. Parseur statique natif
        val staticParser = staticParsers.firstOrNull { it.isNovelUrl(url) }
            ?: staticParsers.firstOrNull { it.canParse(url) }
        if (staticParser != null) {
            val res = staticParser.extractNovel(url, html)
            if (res != null) return res
        }

        // 3. Parseur dynamique intégré (assets)
        val builtInDynamic = dynamic.firstOrNull { !it.config.isCustom && it.isNovelUrl(url) }
            ?: dynamic.firstOrNull { !it.config.isCustom && it.canParse(url) }
        return builtInDynamic?.extractNovel(url, html)
    }

    /**
     * Télécharge et nettoie le texte d'un chapitre individuel.
     */
    suspend fun fetchChapterContent(url: String, novelTitle: String): String {
        val dynamic = DynamicParserManager.getParsers()

        // 1. Parseur dynamique personnalisé (utilisateur)
        val customDynamic = dynamic.firstOrNull { it.config.isCustom && it.canParse(url) }
        if (customDynamic != null) {
            val content = customDynamic.fetchChapterContent(url, novelTitle)
            if (content.isNotBlank() && !content.trimStart().startsWith("Erreur", ignoreCase = true)) {
                return content
            }
        }

        // 2. Parseur statique natif
        val staticParser = staticParsers.firstOrNull { it.canParse(url) }
        if (staticParser != null) {
            val content = staticParser.fetchChapterContent(url, novelTitle)
            if (content.isNotBlank() && !content.trimStart().startsWith("Erreur", ignoreCase = true)) {
                return content
            }
        }

        // 3. Parseur dynamique intégré (assets)
        val builtInDynamic = dynamic.firstOrNull { !it.config.isCustom && it.canParse(url) }
        if (builtInDynamic != null) {
            return builtInDynamic.fetchChapterContent(url, novelTitle)
        }

        return staticParser?.fetchChapterContent(url, novelTitle)
            ?: "Erreur: Aucun parseur trouvé pour cette URL."
    }
}
