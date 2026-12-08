package com.nahrahviing.lecteurnovel.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Entrée de la "Bible du roman" (glossaire ou terme à ne pas traduire) partagée entre le roman
 * original et sa version traduite par IA.
 */
@Entity(
    tableName = "novel_glossary",
    indices = [
        Index(value = ["novelUrl"]),
        Index(value = ["novelUrl", "sourceTerm"], unique = true)
    ]
)
data class NovelGlossaryEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val novelUrl: String,
    val sourceTerm: String,
    val targetTerm: String,
    val entryType: String = TYPE_GLOSSARY,
    val note: String = "",
    val sourceLanguage: String = "AUTO",
    val isLockedByUser: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val TYPE_GLOSSARY = "GLOSSARY"
        const val TYPE_DO_NOT_TRANSLATE = "DO_NOT_TRANSLATE"
    }
}

/**
 * État persistant d'un job de traduction locale en 3 passes (LFM2.5 -> HY-MT1.5 -> LFM2.5)
 * permettant la reprise exacte sur coupure, pause ou déchargement mémoire.
 */
@Entity(
    tableName = "translation_jobs",
    indices = [
        Index(value = ["sourceNovelUrl"]),
        Index(value = ["sourceNovelUrl", "chapterIndex"], unique = true)
    ]
)
data class ChapterTranslationJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceNovelUrl: String,
    val translatedNovelUrl: String,
    val chapterIndex: Int,
    val sourceLanguage: String,
    val status: String = STATUS_QUEUED,
    val currentPass: Int = 0,
    val completedChunks: Int = 0,
    val totalChunks: Int = 0,
    val pass2DraftContent: String = "",
    val errorMessage: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_PASS1_TERMS = "PASS1_TERMS"
        const val STATUS_PASS2_TRANSLATE = "PASS2_TRANSLATE"
        const val STATUS_PASS3_POLISH = "PASS3_POLISH"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_PAUSED = "PAUSED"
        const val STATUS_FAILED = "FAILED"
    }
}
