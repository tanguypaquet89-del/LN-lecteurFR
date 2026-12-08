package com.nahrahviing.lecteurnovel.data.search

data class NovelGenreFilter(
    val id: String,
    val name: String,
    val tagUrl: String
)

/**
 * Plateformes officiellement supportées et accessibles via les raccourcis du navigateur intégré.
 * Chaque entrée fournit l'identifiant, le nom affiché, le drapeau représentatif, l'URL d'accueil et la description.
 */
object SupportedPlatforms {
    data class Platform(
        val id: String,
        val name: String,
        val flag: String,
        val homeUrl: String,
        val description: String
    )

    val list = listOf(
        Platform("novelfrance", "NovelFrance", "🇫🇷", "https://novelfrance.fr", "Webnovels et Light Novels en français"),
        Platform("chireads", "ChiReads", "🇨🇳", "https://chireads.com", "Romans chinois et asiatiques traduits"),
        Platform("purrfiction", "Purrfiction", "🐱", "https://purrfiction.io", "Plateforme gratuite de web novels originaux et traduits"),
        Platform("soreyawari", "Soreyawari", "🌸", "https://soreyawari.com", "Light novels japonais et isekai en français"),
        Platform("royalroad", "Royal Road", "👑", "https://www.royalroad.com", "Webnovels et LitRPG originaux"),
        Platform("tradindex", "Trad-Index", "🔍", "https://trad-index.com", "Annuaire et indexeur de webnovels francophones"),
        Platform("69shuba", "69shuba", "🇹🇼", "https://69shuba.tw/quanben/fenlei/3/", "Webnovels chinois complets et en cours sur 69shuba.tw"),
        Platform("uukanshu", "UU看书", "📖", "https://uukanshu.cc/top/allvisit_1.html", "Classements et catalogue de webnovels sur uukanshu.cc"),
        Platform("sobqg", "搜笔趣阁", "📘", "https://www.sobqg.com/", "Catalogue et lecture de webnovels sur sobqg.com"),
        Platform("bqg693", "笔趣阁693", "📱", "https://92493939.bqg693.cc/#/", "Webnovels en lecture rapide sur bqg693.cc"),
        Platform("biqugetw", "笔趣阁TW", "📚", "https://www.biquge.tw/", "Webnovels chinois sur biquge.tw"),
        Platform("cyrisia", "Cyrisia", "🌙", "https://cyrisia.com/", "Web Novels et Light Novels (EPUB) sur cyrisia.com"),
        Platform("elscione", "Elscione LN", "📦", "https://server.elscione.com/Officially%20Translated%20Light%20Novels/", "Archives officielles de Light Novels en EPUB"),
        Platform("ranobe", "Ranobe", "🔖", "https://staging.ranobe.app/browse", "Bibliothèque de Light Novels officiels (compte requis)")
    )
}

object ChiReadsCatalog {
    val genres = listOf(
        NovelGenreFilter("all", "Tous", "https://chireads.com"),
        NovelGenreFilter("action", "Action", "https://chireads.com/tag/action/"),
        NovelGenreFilter("fantasy", "Fantaisie", "https://chireads.com/tag/fantaisie/"),
        NovelGenreFilter("xianxia", "Xianxia / Wuxia", "https://chireads.com/tag/xianxia/"),
        NovelGenreFilter("adventure", "Aventure", "https://chireads.com/tag/aventure/"),
        NovelGenreFilter("romance", "Romance", "https://chireads.com/tag/romance/"),
        NovelGenreFilter("sci-fi", "Science-Fiction", "https://chireads.com/tag/science-fiction/"),
        NovelGenreFilter("mystery", "Mystère", "https://chireads.com/tag/mystere/")
    )
}

object NovelFranceCatalog {
    const val HOME_URL = "https://novelfrance.fr"
    const val BROWSE_URL = "https://novelfrance.fr/browse"

    val genres = listOf(
        NovelGenreFilter("all", "Tous", "https://novelfrance.fr/browse"),
        NovelGenreFilter("aventure", "Aventure", "https://novelfrance.fr/browse?genre=aventure"),
        NovelGenreFilter("fantaisie", "Fantaisie", "https://novelfrance.fr/browse?genre=fantaisie"),
        NovelGenreFilter("litrpg", "LITRPG", "https://novelfrance.fr/browse?genre=litrpg"),
        NovelGenreFilter("romance", "Romance", "https://novelfrance.fr/browse?genre=romance"),
        NovelGenreFilter("action", "Action", "https://novelfrance.fr/browse?genre=action"),
        NovelGenreFilter("tragedie", "Tragédie", "https://novelfrance.fr/browse?genre=trag-die"),
        NovelGenreFilter("sci-fi", "Sci-Fi", "https://novelfrance.fr/browse?genre=sci-fi")
    )
}
