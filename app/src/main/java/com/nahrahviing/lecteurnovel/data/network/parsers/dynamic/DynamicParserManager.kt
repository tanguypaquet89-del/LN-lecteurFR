package com.nahrahviing.lecteurnovel.data.network.parsers.dynamic

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.URI
import kotlin.math.abs

object DynamicParserManager {

    private val _parsersConfig = MutableStateFlow<List<DynamicParserConfig>>(emptyList())
    val parsersConfig: StateFlow<List<DynamicParserConfig>> = _parsersConfig.asStateFlow()

    private var cachedParsers = listOf<DynamicNovelParser>()

    private val SAFE_ID_REGEX = Regex("[^a-zA-Z0-9_-]")
    private val NESTED_QUANTIFIER_REGEX = Regex("""\([^)]*[+*][^)]*\)[+*?]""")
    private const val MAX_PATTERN_LENGTH = 256

    fun isValidParserBaseUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return false
        return runCatching {
            val uri = URI(trimmed)
            uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
        }.getOrDefault(false)
    }

    fun isSafeRegexPattern(pattern: String): Boolean {
        if (pattern.isBlank() || pattern.length > MAX_PATTERN_LENGTH) return false
        if (NESTED_QUANTIFIER_REGEX.containsMatchIn(pattern)) return false
        return runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.isSuccess
    }

    /**
     * Nettoie un identifiant de parseur pour empêcher toute traversée de répertoire ou caractère invalide.
     */
    fun sanitizeParserId(rawId: String): String {
        val cleaned = rawId.trim().replace(SAFE_ID_REGEX, "_").trim('_').take(64)
        return cleaned.ifBlank { "parser_${abs(rawId.hashCode())}" }
    }

    /**
     * Résout le fichier cible dans [customDir] en vérifiant strictement son chemin canonique.
     */
    fun resolveSafeParserFile(customDir: File, rawId: String): File? {
        if (rawId.isBlank() || rawId.contains("..") || rawId.contains('/') || rawId.contains('\\')) {
            return null
        }
        val safeId = sanitizeParserId(rawId)
        if (safeId != rawId.trim()) {
            return null
        }
        val canonicalDir = customDir.canonicalFile
        val target = File(canonicalDir, "$safeId.json").canonicalFile
        val prefix = canonicalDir.path.trimEnd(File.separatorChar) + File.separator
        return if (target.path.startsWith(prefix)) target else null
    }

    fun init(context: Context) {
        val configs = mutableListOf<DynamicParserConfig>()

        // 1. Charger les parseurs intégrés de base depuis les assets
        try {
            val assetFiles = context.assets.list("parsers") ?: emptyArray()
            for (fileName in assetFiles) {
                if (fileName.endsWith(".json")) {
                    try {
                        val jsonStr = context.assets.open("parsers/$fileName").bufferedReader().use { it.readText() }
                        val config = DynamicParserConfig.fromJson(jsonStr, isCustom = false)
                        configs.add(config)
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }

        // 2. Charger les parseurs personnalisés ou modifiés sauvegardés localement
        try {
            val customDir = File(context.filesDir, "custom_parsers")
            if (customDir.exists()) {
                val files = customDir.listFiles { _, name -> name.endsWith(".json") } ?: emptyArray()
                for (file in files) {
                    try {
                        val jsonStr = file.readText()
                        val customConfig = DynamicParserConfig.fromJson(jsonStr, isCustom = true)
                        val safeConfig = customConfig.copy(id = sanitizeParserId(customConfig.id))
                        val existingIdx = configs.indexOfFirst { it.id == safeConfig.id }
                        if (existingIdx >= 0) {
                            configs[existingIdx] = safeConfig
                        } else {
                            configs.add(safeConfig)
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }

        updateParsersList(configs)
    }

    private fun updateParsersList(configs: List<DynamicParserConfig>) {
        _parsersConfig.value = configs
        cachedParsers = configs.map { DynamicNovelParser(it) }
    }

    fun getParsers(): List<DynamicNovelParser> = cachedParsers

    fun getParserForUrl(url: String): DynamicNovelParser? {
        return cachedParsers.firstOrNull { it.isNovelUrl(url) }
            ?: cachedParsers.firstOrNull { it.canParse(url) }
    }

    fun importParser(context: Context, jsonStr: String): Result<DynamicParserConfig> {
        return try {
            val parsed = DynamicParserConfig.fromJson(jsonStr, isCustom = true)
            if (parsed.baseUrl.isBlank() || parsed.name.isBlank()) {
                return Result.failure(IllegalArgumentException("Le parseur doit au moins définir un 'name' et une 'baseUrl'."))
            }
            if (!isValidParserBaseUrl(parsed.baseUrl)) {
                return Result.failure(IllegalArgumentException("L'adresse 'baseUrl' doit être une URL HTTPS valide."))
            }
            val invalidPattern = (parsed.novelUrlPatterns + parsed.novelUrlExcludePatterns)
                .firstOrNull { !isSafeRegexPattern(it) }
            if (invalidPattern != null) {
                return Result.failure(IllegalArgumentException("Motif d'URL invalide ou trop complexe : $invalidPattern"))
            }

            val safeId = sanitizeParserId(parsed.id)
            val config = parsed.copy(id = safeId)

            val customDir = File(context.filesDir, "custom_parsers")
            if (!customDir.exists()) {
                customDir.mkdirs()
            }

            val file = resolveSafeParserFile(customDir, safeId)
                ?: return Result.failure(SecurityException("Identifiant de parseur invalide."))

            file.writeText(config.toJson())

            val current = _parsersConfig.value.toMutableList()
            val existingIdx = current.indexOfFirst { it.id == config.id }
            if (existingIdx >= 0) {
                current[existingIdx] = config
            } else {
                current.add(config)
            }
            updateParsersList(current)

            Result.success(config)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun deleteCustomParser(context: Context, id: String): Boolean {
        val customDir = File(context.filesDir, "custom_parsers")
        val file = resolveSafeParserFile(customDir, id) ?: return false
        if (file.exists()) {
            file.delete()
        }

        // Recharger depuis les assets de base
        init(context)
        return true
    }

    fun resetToDefaults(context: Context) {
        val customDir = File(context.filesDir, "custom_parsers")
        if (customDir.exists()) {
            customDir.deleteRecursively()
        }
        init(context)
    }
}
