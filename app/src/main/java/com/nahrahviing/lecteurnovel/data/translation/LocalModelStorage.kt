package com.nahrahviing.lecteurnovel.data.translation

import android.content.Context
import android.os.StatFs
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Gère le stockage privé externe des modèles GGUF Hugging Face (`models/`)
 * et des chapitres traduits/lissés hors-ligne (`translated_ai/`, `polished_ai/`).
 * Aucune permission de stockage Android n'est nécessaire.
 */
object LocalModelStorage {

    private const val DIR_MODELS = "models"
    const val DIR_TRANSLATED_AI = "translated_ai"
    const val DIR_POLISHED_AI = "polished_ai"
    private const val SAFETY_MARGIN_BYTES = 500L * 1024L * 1024L // 500 Mo de marge libre minimale
    private const val MIN_VALID_MODEL_BYTES = 50L * 1024L * 1024L
    private val GGUF_MAGIC = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    /**
     * Génère un nom de dossier déterministe et sans collision pour un roman dérivé IA
     * en combinant un slug lisible et un court hash SHA-256 de son URL unique.
     */
    fun buildUniqueNovelFolderSlug(safeTitle: String, uniqueUrl: String): String {
        val cleanBase = safeTitle.trim().ifBlank { "novel" }.take(60)
        val hash = try {
            val bytes = MessageDigest.getInstance("SHA-256")
                .digest(uniqueUrl.toByteArray(Charsets.UTF_8))
            bytes.take(6).joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            uniqueUrl.hashCode().toUInt().toString(16)
        }
        return "${cleanBase}_$hash"
    }

    fun getModelsDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, DIR_MODELS).apply { if (!exists()) mkdirs() }
    }

    fun getTranslatedAiRootDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, DIR_TRANSLATED_AI).apply { if (!exists()) mkdirs() }
    }

    fun getTranslatedNovelDir(context: Context, safeSlug: String): File {
        return File(getTranslatedAiRootDir(context), safeSlug).apply { if (!exists()) mkdirs() }
    }

    fun getPolishedAiRootDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, DIR_POLISHED_AI).apply { if (!exists()) mkdirs() }
    }

    fun getPolishedNovelDir(context: Context, safeSlug: String): File {
        return File(getPolishedAiRootDir(context), safeSlug).apply { if (!exists()) mkdirs() }
    }

    private const val MIN_VALID_ONNX_BYTES = 20L * 1024L * 1024L

    private fun modelExtension(modelId: LocalModelId): String =
        when (LocalModelCatalog.getSpec(modelId).format) {
            LocalModelFormat.GGUF -> "gguf"
            LocalModelFormat.ONNX -> "onnx"
        }

    fun getModelFile(context: Context, modelId: LocalModelId): File =
        File(getModelsDir(context), "${modelId.storageKey}.${modelExtension(modelId)}")

    fun getPartialModelFile(context: Context, modelId: LocalModelId): File =
        File(getModelsDir(context), "${modelId.storageKey}.${modelExtension(modelId)}.part")

    fun getTokenizerFile(context: Context, modelId: LocalModelId): File? {
        val remotePath = LocalModelCatalog.getSpec(modelId).companionTokenizerFilePath ?: return null
        val fileName = remotePath.substringAfterLast('/')
        return File(getModelsDir(context), "${modelId.storageKey}.$fileName")
    }

    fun getPartialTokenizerFile(context: Context, modelId: LocalModelId): File? {
        val tokFile = getTokenizerFile(context, modelId) ?: return null
        return File(tokFile.parentFile, "${tokFile.name}.part")
    }

    fun getMetadataFile(context: Context, modelId: LocalModelId): File =
        File(getModelsDir(context), "${modelId.storageKey}.meta.json")

    fun saveMetadata(context: Context, modelId: LocalModelId, info: HfGgufFileInfo) {
        try {
            getMetadataFile(context, modelId).writeText(json.encodeToString(info), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    fun loadMetadata(context: Context, modelId: LocalModelId): HfGgufFileInfo? {
        val metaFile = getMetadataFile(context, modelId)
        if (!metaFile.exists()) return null
        return try {
            json.decodeFromString<HfGgufFileInfo>(metaFile.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Vérifie que le modèle GGUF est réellement présent, non tronqué et commence par l'en-tête binaire `GGUF`.
     */
    fun isValidGgufFile(file: File, expectedSizeBytes: Long? = null): Boolean {
        if (!file.exists() || !file.isFile) return false
        val len = file.length()
        if (len <= MIN_VALID_MODEL_BYTES) return false
        if (expectedSizeBytes != null && expectedSizeBytes > 0L && len != expectedSizeBytes) {
            return false
        }
        return try {
            val header = ByteArray(4)
            val read = FileInputStream(file).use { it.read(header) }
            read == 4 && header.contentEquals(GGUF_MAGIC)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Vérifie qu'un modèle ONNX quantifié est présent, complet et n'est pas une page HTML/JSON d'erreur.
     */
    fun isValidOnnxFile(file: File, expectedSizeBytes: Long? = null): Boolean {
        if (!file.exists() || !file.isFile) return false
        val len = file.length()
        if (len <= MIN_VALID_ONNX_BYTES) return false
        if (expectedSizeBytes != null && expectedSizeBytes > 0L && len != expectedSizeBytes) {
            return false
        }
        return try {
            val header = ByteArray(16)
            val read = FileInputStream(file).use { it.read(header) }
            if (read < 8) return false
            val prefix = String(header, 0, read, Charsets.US_ASCII).trimStart()
            !prefix.startsWith("<html", ignoreCase = true) &&
                !prefix.startsWith("<!DOC", ignoreCase = true) &&
                !prefix.startsWith("{")
        } catch (_: Exception) {
            false
        }
    }

    fun isModelInstalled(context: Context, modelId: LocalModelId): Boolean {
        val spec = LocalModelCatalog.getSpec(modelId)
        val file = getModelFile(context, modelId)
        val meta = loadMetadata(context, modelId)
        return when (spec.format) {
            LocalModelFormat.GGUF -> isValidGgufFile(file, meta?.sizeBytes)
            LocalModelFormat.ONNX -> {
                val tokFile = getTokenizerFile(context, modelId)
                val tokOk = tokFile == null || (tokFile.exists() && tokFile.isFile && tokFile.length() > 1024L)
                tokOk && isValidOnnxFile(file, meta?.sizeBytes)
            }
        }
    }

    fun getInstalledModelSizeBytes(context: Context, modelId: LocalModelId): Long {
        val file = getModelFile(context, modelId)
        val mainLen = if (file.exists() && file.isFile) file.length() else 0L
        val tokFile = getTokenizerFile(context, modelId)
        val tokLen = if (tokFile != null && tokFile.exists() && tokFile.isFile) tokFile.length() else 0L
        return mainLen + tokLen
    }

    fun getPartialSizeBytes(context: Context, modelId: LocalModelId): Long {
        val file = getPartialModelFile(context, modelId)
        return if (file.exists() && file.isFile) file.length() else 0L
    }

    fun deleteModelFiles(context: Context, modelId: LocalModelId): Long {
        var freed = 0L
        listOfNotNull(
            getModelFile(context, modelId),
            getPartialModelFile(context, modelId),
            getTokenizerFile(context, modelId),
            getPartialTokenizerFile(context, modelId),
            getMetadataFile(context, modelId)
        ).forEach { file ->
            if (file.exists()) {
                freed += file.length()
                file.delete()
            }
        }
        return freed
    }

    fun getAvailableStorageBytes(context: Context): Long {
        return try {
            val dir = getModelsDir(context)
            val stat = StatFs(dir.absolutePath)
            stat.availableBytes
        } catch (_: Exception) {
            0L
        }
    }

    fun hasEnoughSpaceFor(context: Context, remainingBytes: Long): Boolean {
        val available = getAvailableStorageBytes(context)
        return available >= (remainingBytes.coerceAtLeast(0L) + SAFETY_MARGIN_BYTES)
    }

    fun getModelsTotalSizeBytes(context: Context): Long {
        val dir = getModelsDir(context)
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun getTranslatedNovelsTotalSizeBytes(context: Context): Long {
        val dir = getTranslatedAiRootDir(context)
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun getPolishedNovelsTotalSizeBytes(context: Context): Long {
        val dir = getPolishedAiRootDir(context)
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /**
     * Calcule l'empreinte SHA-256 d'un fichier GGUF en streaming (tampon 64 Ko, faible empreinte RAM).
     */
    fun computeSha256(file: File, isCancelled: () -> Boolean = { false }): String? {
        if (!file.exists() || !file.isFile) return null
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                if (isCancelled()) return null
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
