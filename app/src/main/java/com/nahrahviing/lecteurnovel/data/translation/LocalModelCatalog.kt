package com.nahrahviing.lecteurnovel.data.translation

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

enum class LocalModelFormat {
    GGUF,
    ONNX
}

enum class LocalModelId(val storageKey: String) {
    HY_MT_1_5_1_8B("hy_mt15_1_8b"),
    LFM_2_5_2_6B("lfm25_2_6b"),
    QUALITY_E5_LITE("quality_e5_small_onnx"),
    QUALITY_LABSE_MAX("quality_labse_onnx");

    val isQualityModel: Boolean
        get() = this == QUALITY_E5_LITE || this == QUALITY_LABSE_MAX

    companion object {
        fun fromStorageKey(key: String?): LocalModelId? = entries.find { it.storageKey == key }
    }
}

enum class QualityModelProfile(
    val storageKey: String,
    val label: String,
    val shortLabel: String,
    val description: String
) {
    AUTO(
        storageKey = "AUTO",
        label = "Auto (meilleur installé)",
        shortLabel = "Auto",
        description = "Utilise LaBSE (Max) s'il est installé, sinon E5-small (Lite), sinon l'audit déterministe gratuit (0 Mo)."
    ),
    MAX_LABSE(
        storageKey = "MAX_LABSE",
        label = "Max • LaBSE",
        shortLabel = "Max",
        description = "Privilégie LaBSE (~475 Mo) entraîné sur paires de traductions pour détecter finement les contresens."
    ),
    LITE_E5(
        storageKey = "LITE_E5",
        label = "Lite • E5-small",
        shortLabel = "Lite",
        description = "Privilégie Multilingual-E5 Small (~120 Mo) pour un contrôle sémantique très rapide et léger."
    ),
    DETERMINISTIC_ONLY(
        storageKey = "DETERMINISTIC_ONLY",
        label = "Déterministe seul",
        shortLabel = "Sans IA",
        description = "Vérification instantanée sans modèle ONNX (glossaire, fuites étrangères, doublons, structure)."
    );

    companion object {
        fun fromStorageKey(key: String?): QualityModelProfile =
            entries.find { it.storageKey == key } ?: AUTO
    }
}

enum class AiMemoryPolicy(val storageKey: String, val label: String, val description: String) {
    AUTO(
        storageKey = "AUTO",
        label = "Automatique (recommandé)",
        description = "Garde le modèle actif entre les lots de 5 chapitres et le décharge uniquement lors d'un changement de modèle ou sous pression RAM"
    ),
    STRICT_SEQUENTIAL(
        storageKey = "STRICT_SEQUENTIAL",
        label = "Déchargement strict",
        description = "Libère la RAM native après chaque sous-lot de 5 chapitres et à chaque changement de modèle (pic RAM minimal)"
    );

    companion object {
        fun fromStorageKey(key: String?): AiMemoryPolicy =
            entries.find { it.storageKey == key } ?: AUTO
    }
}

enum class SourceLanguage(val code: String, val frenchLabel: String, val englishName: String) {
    ZH("ZH", "Chinois", "Chinese"),
    JA("JA", "Japonais", "Japanese"),
    KO("KO", "Coréen", "Korean"),
    EN("EN", "Anglais", "English");

    companion object {
        fun fromCode(code: String?): SourceLanguage? =
            entries.find { it.code.equals(code?.trim(), ignoreCase = true) }
    }
}

data class LocalModelSpec(
    val id: LocalModelId,
    val displayName: String,
    val shortRole: String,
    val description: String,
    val huggingFaceRepoId: String,
    val preferredQuantization: String = "Q4_K_M",
    val fallbackQuantizations: List<String> = listOf("Q4_K_S", "Q4_0", "Q5_K_M", "Q6_K"),
    val estimatedSizeBytes: Long,
    val minRecommendedRamGb: Int,
    val defaultFileName: String,
    val format: LocalModelFormat = LocalModelFormat.GGUF,
    val isRequiredForTranslation: Boolean = true,
    val treeSubPath: String = "",
    val preferredOnnxFileNames: List<String> = emptyList(),
    val companionTokenizerFilePath: String? = null
) {
    val treeApiUrl: String
        get() {
            val cleanSub = treeSubPath.trim('/')
            return if (cleanSub.isEmpty()) {
                "https://huggingface.co/api/models/$huggingFaceRepoId/tree/main"
            } else {
                "https://huggingface.co/api/models/$huggingFaceRepoId/tree/main/$cleanSub"
            }
        }

    val repoWebUrl: String
        get() = "https://huggingface.co/$huggingFaceRepoId"

    fun buildResolveUrl(filePath: String): String {
        val cleanPath = filePath.trimStart('/')
        return "https://huggingface.co/$huggingFaceRepoId/resolve/main/$cleanPath?download=true"
    }
}

@Serializable
data class HfGgufFileInfo(
    val repoId: String,
    val filePath: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String? = null
)

object LocalModelCatalog {

    val hyMtSpec = LocalModelSpec(
        id = LocalModelId.HY_MT_1_5_1_8B,
        displayName = "HY-MT1.5 1.8B",
        shortRole = "Traduction (Passe 2)",
        description = "Modèle officiel Tencent spécialisé en traduction ZH / JA / KO / EN → FR avec intervention terminologique.",
        huggingFaceRepoId = "tencent/HY-MT1.5-1.8B-GGUF",
        preferredQuantization = "Q4_K_M",
        estimatedSizeBytes = 1_150_000_000L,
        minRecommendedRamGb = 4,
        defaultFileName = "HY-MT1.5-1.8B-Q4_K_M.gguf",
        format = LocalModelFormat.GGUF,
        isRequiredForTranslation = true
    )

    val lfmSpec = LocalModelSpec(
        id = LocalModelId.LFM_2_5_2_6B,
        displayName = "LFM2.5 2.6B",
        shortRole = "Terminologie & Syntaxe FR (Passes 1 & 3)",
        description = "Modèle officiel Liquid AI chargé de repérer les termes complexes/intouchables et de fluidifier la syntaxe française.",
        huggingFaceRepoId = "LiquidAI/LFM2.5-2.6B-GGUF",
        preferredQuantization = "Q4_K_M",
        estimatedSizeBytes = 1_680_000_000L,
        minRecommendedRamGb = 6,
        defaultFileName = "LFM2.5-2.6B-Q4_K_M.gguf",
        format = LocalModelFormat.GGUF,
        isRequiredForTranslation = true
    )

    val e5LiteSpec = LocalModelSpec(
        id = LocalModelId.QUALITY_E5_LITE,
        displayName = "Multilingual-E5 Small (Lite)",
        shortRole = "Qualité sémantique (Passe 4 • Lite)",
        description = "Encodeur ONNX léger (100 langues) vérifiant rapidement la fidélité sémantique entre l'original et la traduction FR.",
        huggingFaceRepoId = "Xenova/multilingual-e5-small",
        preferredQuantization = "INT8",
        fallbackQuantizations = emptyList(),
        estimatedSizeBytes = 120_000_000L,
        minRecommendedRamGb = 3,
        defaultFileName = "model_quantized.onnx",
        format = LocalModelFormat.ONNX,
        isRequiredForTranslation = false,
        treeSubPath = "onnx",
        preferredOnnxFileNames = listOf(
            "onnx/model_quantized.onnx",
            "onnx/model_int8.onnx",
            "onnx/model_uint8.onnx",
            "onnx/model_q4.onnx",
            "onnx/model.onnx"
        ),
        companionTokenizerFilePath = "tokenizer.json"
    )

    val labseMaxSpec = LocalModelSpec(
        id = LocalModelId.QUALITY_LABSE_MAX,
        displayName = "LaBSE (Max)",
        shortRole = "Qualité sémantique (Passe 4 • Max)",
        description = "Encodeur Google entraîné sur des paires de traductions (109 langues) pour une détection fine des contresens et omissions.",
        huggingFaceRepoId = "Xenova/LaBSE",
        preferredQuantization = "INT8",
        fallbackQuantizations = emptyList(),
        estimatedSizeBytes = 475_000_000L,
        minRecommendedRamGb = 4,
        defaultFileName = "model_quantized.onnx",
        format = LocalModelFormat.ONNX,
        isRequiredForTranslation = false,
        treeSubPath = "onnx",
        preferredOnnxFileNames = listOf(
            "onnx/model_quantized.onnx",
            "onnx/model_int8.onnx",
            "onnx/model_uint8.onnx",
            "onnx/model_q4.onnx",
            "onnx/model.onnx"
        ),
        companionTokenizerFilePath = "vocab.txt"
    )

    val coreTranslationSpecs: List<LocalModelSpec> = listOf(hyMtSpec, lfmSpec)
    val qualitySpecs: List<LocalModelSpec> = listOf(e5LiteSpec, labseMaxSpec)
    val allSpecs: List<LocalModelSpec> = coreTranslationSpecs + qualitySpecs

    fun getSpec(id: LocalModelId): LocalModelSpec = when (id) {
        LocalModelId.HY_MT_1_5_1_8B -> hyMtSpec
        LocalModelId.LFM_2_5_2_6B -> lfmSpec
        LocalModelId.QUALITY_E5_LITE -> e5LiteSpec
        LocalModelId.QUALITY_LABSE_MAX -> labseMaxSpec
    }

    private val parserJson = Json { ignoreUnknownKeys = true }
    private val splitGgufRegex = Regex("-\\d{5}-of-\\d{5}\\.gguf$", RegexOption.IGNORE_CASE)
    private val extremeLowQuantRegex = Regex("(?:^|[-_.])(?:IQ1|IQ2|Q1|Q2)(?:[_.-]|\\.gguf$)", RegexOption.IGNORE_CASE)

    /**
     * Point d'entrée unifié : sélectionne le meilleur fichier `.gguf` ou `.onnx` selon le format du modèle.
     */
    fun resolveBestModelEntry(spec: LocalModelSpec, treeJson: String): HfGgufFileInfo? = when (spec.format) {
        LocalModelFormat.GGUF -> resolveBestGgufEntry(spec, treeJson)
        LocalModelFormat.ONNX -> resolveBestOnnxEntry(spec, treeJson)
    }

    /**
     * Analyse la réponse JSON de l'API Hugging Face `/api/models/{repoId}/tree/main`
     * pour trouver le fichier `.gguf` correspondant à la quantisation demandée, ainsi que
     * sa taille exacte et son empreinte SHA-256 LFS.
     */
    fun resolveBestGgufEntry(spec: LocalModelSpec, treeJson: String): HfGgufFileInfo? {
        val rootArray: JsonArray = try {
            parserJson.parseToJsonElement(treeJson).jsonArray
        } catch (_: Exception) {
            return null
        }

        val candidates = rootArray.mapNotNull { elem ->
            val obj: JsonObject = try {
                elem.jsonObject
            } catch (_: Exception) {
                return@mapNotNull null
            }
            val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "file"
            val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (type != "file" || !path.endsWith(".gguf", ignoreCase = true)) {
                return@mapNotNull null
            }
            // Exclure les fichiers mmproj (vision), imatrix (calibration) et GGUF multi-parties (-00001-of-00002)
            if (
                path.contains("mmproj", ignoreCase = true) ||
                path.contains("imatrix", ignoreCase = true) ||
                splitGgufRegex.containsMatchIn(path)
            ) {
                return@mapNotNull null
            }
            val lfsObj = obj["lfs"] as? JsonObject
            val size = lfsObj?.get("size")?.jsonPrimitive?.longOrNull
                ?: obj["size"]?.jsonPrimitive?.longOrNull
                ?: spec.estimatedSizeBytes
            val sha256 = lfsObj?.get("oid")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.length == 64 }

            HfGgufFileInfo(
                repoId = spec.huggingFaceRepoId,
                filePath = path,
                downloadUrl = spec.buildResolveUrl(path),
                sizeBytes = size,
                sha256 = sha256
            )
        }

        if (candidates.isEmpty()) return null

        val orderedPrefs = listOf(spec.preferredQuantization) + spec.fallbackQuantizations
        for (quant in orderedPrefs) {
            val match = candidates.firstOrNull { candidate ->
                candidate.filePath.contains(quant, ignoreCase = true)
            }
            if (match != null) return match
        }

        // Éviter de tomber sur des quantisations extrêmes IQ1/IQ2/Q2 inutilisables sur petits modèles
        val usableFallback = candidates.filterNot { extremeLowQuantRegex.containsMatchIn(it.filePath) }
        return (usableFallback.ifEmpty { candidates }).minByOrNull { it.sizeBytes }
    }

    /**
     * Analyse `/api/models/{repoId}/tree/main/onnx` pour sélectionner le meilleur fichier `.onnx`
     * quantifié INT8 autonome (sans fichiers `.onnx_data` externes).
     */
    fun resolveBestOnnxEntry(spec: LocalModelSpec, treeJson: String): HfGgufFileInfo? {
        val rootArray: JsonArray = try {
            parserJson.parseToJsonElement(treeJson).jsonArray
        } catch (_: Exception) {
            return null
        }

        val candidates = rootArray.mapNotNull { elem ->
            val obj: JsonObject = try {
                elem.jsonObject
            } catch (_: Exception) {
                return@mapNotNull null
            }
            val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "file"
            val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (type != "file" || !path.endsWith(".onnx", ignoreCase = true)) {
                return@mapNotNull null
            }
            val lfsObj = obj["lfs"] as? JsonObject
            val size = lfsObj?.get("size")?.jsonPrimitive?.longOrNull
                ?: obj["size"]?.jsonPrimitive?.longOrNull
                ?: spec.estimatedSizeBytes
            val sha256 = lfsObj?.get("oid")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.length == 64 }

            HfGgufFileInfo(
                repoId = spec.huggingFaceRepoId,
                filePath = path,
                downloadUrl = spec.buildResolveUrl(path),
                sizeBytes = size,
                sha256 = sha256
            )
        }

        if (candidates.isEmpty()) return null

        for (preferred in spec.preferredOnnxFileNames) {
            val exact = candidates.firstOrNull {
                it.filePath.equals(preferred, ignoreCase = true) ||
                    it.filePath.endsWith("/${preferred.substringAfterLast('/')}", ignoreCase = true)
            }
            if (exact != null) return exact
        }

        val quantized = candidates.firstOrNull {
            it.filePath.contains("quantized", ignoreCase = true) ||
                it.filePath.contains("int8", ignoreCase = true) ||
                it.filePath.contains("uint8", ignoreCase = true)
        }
        return quantized ?: candidates.minByOrNull { it.sizeBytes }
    }
}

/**
 * Détection hors-ligne ultra-rapide de la langue source (ZH / JA / KO / EN) par répartition Unicode.
 */
object LanguageDetector {

    fun detectSourceLanguage(sampleText: String): SourceLanguage {
        if (sampleText.isBlank()) return SourceLanguage.EN

        var hanCount = 0
        var kanaCount = 0
        var hangulCount = 0
        var latinCount = 0

        val limit = minOf(sampleText.length, 4000)
        for (i in 0 until limit) {
            val code = sampleText[i].code
            when {
                code in 0x3040..0x309F || code in 0x30A0..0x30FF -> kanaCount++
                code in 0xAC00..0xD7AF || code in 0x1100..0x11FF || code in 0x3130..0x318F -> hangulCount++
                code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF -> hanCount++
                code in 0x0041..0x005A || code in 0x0061..0x007A -> latinCount++
            }
        }

        return when {
            kanaCount >= 8 || (kanaCount > 0 && kanaCount * 3 >= hanCount) -> SourceLanguage.JA
            hangulCount >= 12 && hangulCount >= hanCount -> SourceLanguage.KO
            hanCount >= 12 && hanCount > latinCount / 2 -> SourceLanguage.ZH
            else -> SourceLanguage.EN
        }
    }
}
