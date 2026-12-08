package com.nahrahviing.lecteurnovel.util

import android.content.Context
import com.nahrahviing.lecteurnovel.data.translation.LocalModelStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class StorageSummary(
    val downloadedNovelsCount: Int,
    val aiTranslatedNovelsCount: Int = 0,
    val aiPolishedNovelsCount: Int = 0,
    val epubFilesSizeMB: Double,
    val aiTranslatedFilesSizeMB: Double = 0.0,
    val aiPolishedFilesSizeMB: Double = 0.0,
    val localModelsSizeMB: Double = 0.0,
    val cacheSizeMB: Double,
    val totalAppStorageMB: Double
)

object StorageCacheManager {
    suspend fun getStorageSummary(
        context: Context,
        novelsCount: Int,
        aiTranslatedNovelsCount: Int = 0,
        aiPolishedNovelsCount: Int = 0
    ): StorageSummary = withContext(Dispatchers.IO) {
        val formatsDirs = listOf("epubs", "pdfs", "odts", "txts", "imported_epubs")
        var filesSize = 0L
        for (dirName in formatsDirs) {
            val dir = File(context.getExternalFilesDir(null), dirName)
            filesSize += getFolderSize(dir)
        }
        filesSize += getFolderSize(File(context.filesDir, "epub_covers"))

        val dbBase = context.getDatabasePath("chireads_library.db")
        val dbSize = listOf(
            dbBase,
            File("${dbBase.path}-wal"),
            File("${dbBase.path}-shm")
        ).sumOf { if (it.exists() && it.isFile) it.length() else 0L }
        filesSize += dbSize

        val aiTranslatedSize = LocalModelStorage.getTranslatedNovelsTotalSizeBytes(context)
        val aiPolishedSize = LocalModelStorage.getPolishedNovelsTotalSizeBytes(context)
        val localModelsSize = LocalModelStorage.getModelsTotalSizeBytes(context)
        val cacheSize = getFolderSize(context.cacheDir)
        val totalSize = filesSize + aiTranslatedSize + aiPolishedSize + localModelsSize + cacheSize

        StorageSummary(
            downloadedNovelsCount = novelsCount,
            aiTranslatedNovelsCount = aiTranslatedNovelsCount,
            aiPolishedNovelsCount = aiPolishedNovelsCount,
            epubFilesSizeMB = filesSize / (1024.0 * 1024.0),
            aiTranslatedFilesSizeMB = aiTranslatedSize / (1024.0 * 1024.0),
            aiPolishedFilesSizeMB = aiPolishedSize / (1024.0 * 1024.0),
            localModelsSizeMB = localModelsSize / (1024.0 * 1024.0),
            cacheSizeMB = cacheSize / (1024.0 * 1024.0),
            totalAppStorageMB = totalSize / (1024.0 * 1024.0)
        )
    }

    /**
     * Vide le contenu du dossier de cache sur un thread IO sans jamais supprimer le dossier cacheDir lui-même.
     */
    suspend fun clearCache(context: Context) = withContext(Dispatchers.IO) {
        try {
            context.cacheDir.listFiles()?.forEach { child ->
                try {
                    if (child.isDirectory) child.deleteRecursively() else child.delete()
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun getFolderSize(folder: File?): Long {
        if (folder == null || !folder.exists()) return 0L
        var length = 0L
        folder.listFiles()?.forEach { file ->
            length += if (file.isDirectory) getFolderSize(file) else file.length()
        }
        return length
    }
}
