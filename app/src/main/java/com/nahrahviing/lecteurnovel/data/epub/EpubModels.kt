package com.nahrahviing.lecteurnovel.data.epub

import kotlinx.serialization.Serializable

/**
 * Représente un volume EPUB téléchargeable détecté sur un site (Elscione, Cyrisia LN, Ranobe, etc.).
 */
@Serializable
data class EpubVolumeCandidate(
    val title: String,
    val url: String,
    val sizeBytes: Long? = null,
    val refererUrl: String? = null,
    val isReaderPage: Boolean = false,
    val directDownloadUrl: String? = null
)

/**
 * Collection d'un ou plusieurs volumes EPUB détectés sur la page courante du navigateur.
 */
data class DetectedEpubCollection(
    val seriesTitle: String,
    val sourceUrl: String,
    val author: String = "",
    val coverUrl: String = "",
    val synopsis: String = "",
    val genres: List<String> = emptyList(),
    val volumes: List<EpubVolumeCandidate>,
    val sourceSite: String = ""
)

/**
 * Mode d'organisation choisi par l'utilisateur lors de l'import de volumes EPUB.
 */
enum class EpubImportGrouping {
    /** Regroupe tous les volumes sélectionnés dans une seule entrée de la bibliothèque. */
    MERGE_INTO_ONE_NOVEL,

    /** Crée un livre indépendant dans la bibliothèque pour chaque volume EPUB importé. */
    SEPARATE_NOVEL_PER_VOLUME
}

data class ParsedEpubChapter(
    val title: String,
    val href: String,
    val content: String
)

data class ParsedEpubBook(
    val title: String,
    val author: String,
    val synopsis: String,
    val genres: List<String>,
    val language: String?,
    val coverBytes: ByteArray?,
    val coverExtension: String,
    val chapters: List<ParsedEpubChapter>
)
