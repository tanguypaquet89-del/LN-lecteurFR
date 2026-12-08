package com.nahrahviing.lecteurnovel.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "saved_novels")
data class SavedNovelEntity(
    @PrimaryKey val originalUrl: String,
    val title: String,
    val author: String,
    val coverUrl: String,
    val synopsis: String,
    val genres: String,
    val totalChapters: Int,
    val lastReadChapterIndex: Int = 0,
    val lastReadPosition: Int = 0,
    val category: String = "Général",
    val isFavorite: Boolean = false,
    val epubFilePath: String? = null,
    val exportMode: String = "SINGLE_EPUB", // "SINGLE_EPUB", "SEPARATE_CHAPTERS" or "ONLINE_STREAM"
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long = System.currentTimeMillis(),
    val isAiTranslated: Boolean = false,
    val isAiPolished: Boolean = false,
    val sourceNovelUrl: String? = null,
    val sourceLanguage: String? = null
) {
    val isAiDerived: Boolean
        get() = isAiTranslated || isAiPolished

    companion object {
        const val AI_TRANSLATED_URL_PREFIX = "ai_fr::"
        const val AI_POLISHED_URL_PREFIX = "ai_polish::"

        fun buildAiTranslatedUrl(sourceUrl: String): String {
            return if (sourceUrl.startsWith(AI_TRANSLATED_URL_PREFIX)) {
                sourceUrl
            } else {
                "$AI_TRANSLATED_URL_PREFIX${extractSourceUrl(sourceUrl)}"
            }
        }

        fun buildAiPolishedUrl(sourceUrl: String): String {
            return if (sourceUrl.startsWith(AI_POLISHED_URL_PREFIX)) {
                sourceUrl
            } else {
                "$AI_POLISHED_URL_PREFIX${sourceUrl.removePrefix(AI_POLISHED_URL_PREFIX)}"
            }
        }

        fun extractSourceUrl(url: String): String {
            return url
                .removePrefix(AI_POLISHED_URL_PREFIX)
                .removePrefix(AI_TRANSLATED_URL_PREFIX)
        }
    }
}

@Entity(
    tableName = "chapters",
    indices = [Index(value = ["novelUrl", "chapterIndex"], unique = true)]
)
data class ChapterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val novelUrl: String,
    val chapterIndex: Int,
    val title: String,
    val url: String,
    val content: String,
    val isDownloaded: Boolean = true,
    val filePath: String? = null,
    val qualityScore: Int? = null,
    val qualitySummary: String? = null
)

/**
 * Projection légère d'un chapitre sans la colonne `content` afin d'éviter de charger
 * plusieurs mégaoctets de texte en RAM pour la table des matières.
 */
data class ChapterSummary(
    val id: Long,
    val novelUrl: String,
    val chapterIndex: Int,
    val title: String,
    val url: String,
    val isDownloaded: Boolean,
    val filePath: String?,
    val qualityScore: Int? = null,
    val qualitySummary: String? = null
)

/**
 * Projection légère donnant le nombre de chapitres téléchargés par roman pour la bibliothèque.
 */
data class NovelDownloadedCount(
    val novelUrl: String,
    val downloadedCount: Int
)
