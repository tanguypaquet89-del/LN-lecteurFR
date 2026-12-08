package com.nahrahviing.lecteurnovel.data.translation

import com.nahrahviing.lecteurnovel.data.local.NovelGlossaryEntryEntity

data class ChunkQualityReport(
    val totalScore: Int,
    val deterministicScore: Int,
    val semanticScore: Int? = null,
    val semanticModelName: String? = null,
    val issues: List<String> = emptyList()
) {
    val needsRepair: Boolean
        get() = totalScore < REPAIR_THRESHOLD || issues.any { it.startsWith("CRITIQUE:") }

    companion object {
        const val REPAIR_THRESHOLD = 72
    }
}

data class ChapterQualityReport(
    val score: Int,
    val summary: String,
    val repairedChunksCount: Int = 0
)

/**
 * Évaluateur qualité de Passe 4 combinant :
 * 1. Audit déterministe instantané (respect glossaire, fuites CJK/Hangul, structure paragraphes,
 *    ratio longueur, boucles ou artefacts résiduels).
 * 2. Score sémantique optionnel issu d'ONNX Runtime (**LaBSE Max** ou **Multilingual-E5 Lite**).
 * 3. Génération d'un prompt de rattrapage chirurgical ciblé uniquement si un bloc passe sous le seuil.
 */
object TranslationQualityEvaluator {

    private val artifactRegex = Regex("""(?:</?think>|```|\bNote\s*:\s*j'ai\b)""", RegexOption.IGNORE_CASE)

    fun evaluateDeterministic(
        sourceBlock: String,
        frenchBlock: String,
        sourceLang: SourceLanguage?,
        glossaryEntries: List<NovelGlossaryEntryEntity>
    ): ChunkQualityReport {
        val issues = mutableListOf<String>()
        var score = 100

        val srcTrim = sourceBlock.trim()
        val frTrim = frenchBlock.trim()
        if (frTrim.isEmpty()) {
            return ChunkQualityReport(
                totalScore = 0,
                deterministicScore = 0,
                issues = listOf("CRITIQUE: Bloc traduit vide")
            )
        }

        // 1. Fuites de caractères CJK/Hangul non autorisés
        val doNotTranslate = glossaryEntries
            .filter { it.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE }
            .map { it.sourceTerm }
            .toSet()

        if (sourceLang != SourceLanguage.EN) {
            val strayAsian = countStrayAsianChars(frTrim, doNotTranslate)
            if (strayAsian > 6) {
                score -= 38
                issues.add("CRITIQUE: Caractères asiatiques non traduits ($strayAsian car.)")
            } else if (strayAsian > 0) {
                score -= 14
                issues.add("Résidus de caractères étrangers ($strayAsian car.)")
            }
        }

        // 2. Boucle de répétition dégénérative
        if (TranslationPrompts.hasRepetitionLoop(frTrim)) {
            score -= 40
            issues.add("CRITIQUE: Boucle de répétition détectée")
        }

        // 3. Artefacts IA (<think>, blocs markdown)
        if (artifactRegex.containsMatchIn(frTrim)) {
            score -= 18
            issues.add("Artefacts de sortie IA détectés")
        }

        // 4. Respect des termes du glossaire présents dans le bloc source
        val ignoreCaseSrc = sourceLang == SourceLanguage.EN || sourceLang == null
        val matchedGlossary = glossaryEntries.filter { entry ->
            entry.sourceTerm.isNotBlank() &&
                TranslationPrompts.containsGlossaryTerm(srcTrim, entry.sourceTerm, ignoreCase = ignoreCaseSrc)
        }
        val missingTerms = mutableListOf<String>()
        for (entry in matchedGlossary) {
            val expected = if (entry.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE) {
                entry.sourceTerm
            } else {
                entry.targetTerm
            }.trim()
            if (expected.isNotBlank() && !TranslationPrompts.containsGlossaryTerm(frTrim, expected, ignoreCase = true)) {
                missingTerms.add("${entry.sourceTerm} → $expected")
                score -= if (entry.isLockedByUser) 14 else 7
            }
        }
        if (missingTerms.isNotEmpty()) {
            val preview = missingTerms.take(3).joinToString(", ")
            issues.add("Glossaire non respecté : $preview")
        }

        // 5. Ratio de longueur plausible selon la langue source
        if (srcTrim.length >= 40) {
            val ratio = frTrim.length.toDouble() / srcTrim.length.toDouble()
            val (minRatio, maxRatio) = when (sourceLang) {
                SourceLanguage.ZH -> 1.15 to 5.5
                SourceLanguage.JA -> 0.90 to 4.8
                SourceLanguage.KO -> 0.85 to 4.2
                SourceLanguage.EN, null -> 0.65 to 1.65
            }
            if (ratio < minRatio * 0.72) {
                score -= 28
                issues.add("CRITIQUE: Traduction potentiellement tronquée")
            } else if (ratio < minRatio) {
                score -= 12
                issues.add("Texte traduit légèrement court par rapport à l'original")
            } else if (ratio > maxRatio) {
                score -= 16
                issues.add("Texte traduit anormalement long (ajout possible)")
            }
        }

        // 6. Préservation des paragraphes
        val srcParas = srcTrim.split("\n").count { it.trim().isNotEmpty() }
        val frParas = frTrim.split("\n").count { it.trim().isNotEmpty() }
        if (srcParas >= 3 && frParas < (srcParas + 1) / 2) {
            score -= 15
            issues.add("Paragraphes fusionnés ($frParas au lieu de $srcParas)")
        }

        val finalDet = score.coerceIn(0, 100)
        return ChunkQualityReport(
            totalScore = finalDet,
            deterministicScore = finalDet,
            issues = issues
        )
    }

    /**
     * Fusionne le score déterministe et le score sémantique ONNX (LaBSE / E5-small).
     * Pondération : 55 % sémantique (alignement de sens) + 45 % déterministe (glossaire, structure, propreté),
     * avec plafonnement si un défaut critique est détecté.
     */
    fun combineScores(
        deterministic: ChunkQualityReport,
        semantic: SemanticSimilarityResult?
    ): ChunkQualityReport {
        if (semantic == null) return deterministic

        val modelLabel = when (semantic.modelId) {
            LocalModelId.QUALITY_LABSE_MAX -> "LaBSE"
            LocalModelId.QUALITY_E5_LITE -> "E5-Lite"
            else -> "ONNX"
        }
        val combinedIssues = deterministic.issues.toMutableList()
        if (semantic.scoreOutOf100 < 58) {
            combinedIssues.add("CRITIQUE: Écart sémantique important ($modelLabel : ${semantic.scoreOutOf100}/100)")
        } else if (semantic.scoreOutOf100 < 72) {
            combinedIssues.add("Fidélité sémantique fragile ($modelLabel : ${semantic.scoreOutOf100}/100)")
        }

        var blended = (deterministic.deterministicScore * 0.45 + semantic.scoreOutOf100 * 0.55).toInt()
        if (deterministic.deterministicScore < 50 || semantic.scoreOutOf100 < 50) {
            blended = minOf(blended, minOf(deterministic.deterministicScore, semantic.scoreOutOf100) + 12)
        }

        return ChunkQualityReport(
            totalScore = blended.coerceIn(0, 100),
            deterministicScore = deterministic.deterministicScore,
            semanticScore = semantic.scoreOutOf100,
            semanticModelName = modelLabel,
            issues = combinedIssues
        )
    }

    /**
     * Agrège les rapports de tous les blocs d'un chapitre en un score global et un résumé concis.
     */
    fun summarizeChapter(
        chunkReports: List<ChunkQualityReport>,
        repairedCount: Int
    ): ChapterQualityReport {
        if (chunkReports.isEmpty()) {
            return ChapterQualityReport(score = 100, summary = "Vérifié", repairedChunksCount = 0)
        }
        val avg = chunkReports.map { it.totalScore }.average().toInt().coerceIn(0, 100)
        val semanticModel = chunkReports.firstNotNullOfOrNull { it.semanticModelName }
        val distinctIssues = chunkReports
            .flatMap { it.issues }
            .map { it.removePrefix("CRITIQUE:").trim() }
            .distinct()

        val engineTag = semanticModel ?: "Audit"
        val repairTag = if (repairedCount > 0) " • $repairedCount bloc(s) corrigé(s)" else ""
        val issueTag = if (distinctIssues.isEmpty()) {
            "Aucun défaut détecté"
        } else {
            distinctIssues.take(2).joinToString(" ; ")
        }
        return ChapterQualityReport(
            score = avg,
            summary = "$engineTag $avg/100$repairTag • $issueTag",
            repairedChunksCount = repairedCount
        )
    }

    /**
     * Prompt chirurgical de Passe 4 utilisé uniquement pour corriger un bloc mal noté par LaBSE / E5 / audit.
     */
    fun buildTargetedRepairPrompt(
        sourceLang: SourceLanguage?,
        sourceBlock: String,
        currentFrenchBlock: String,
        issues: List<String>,
        glossaryEntries: List<NovelGlossaryEntryEntity>
    ): String {
        val ignoreCaseSrc = sourceLang == SourceLanguage.EN || sourceLang == null
        val matchingEntries = glossaryEntries.filter { entry ->
            entry.sourceTerm.isNotBlank() &&
                TranslationPrompts.containsGlossaryTerm(sourceBlock, entry.sourceTerm, ignoreCaseSrc)
        }.take(20)

        return buildString {
            appendLine("Un contrôle qualité a détecté des défauts précis sur cette traduction française. Corrige UNIQUEMENT ces problèmes tout en gardant un français littéraire fluide et fidèle.")
            appendLine()
            appendLine("Défauts détectés à corriger impérativement :")
            issues.take(5).forEach { issue ->
                appendLine("- ${issue.removePrefix("CRITIQUE:").trim()}")
            }
            if (matchingEntries.isNotEmpty()) {
                appendLine()
                appendLine("Glossaire obligatoire :")
                matchingEntries.forEach { entry ->
                    if (entry.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE) {
                        appendLine("• CONSERVER TEL QUEL : ${entry.sourceTerm}")
                    } else {
                        appendLine("• ${entry.sourceTerm} → ${entry.targetTerm}")
                    }
                }
            }
            appendLine()
            if (sourceLang != null) {
                appendLine("### Texte original (${sourceLang.frenchLabel}) :")
            } else {
                appendLine("### Texte français original :")
            }
            appendLine(sourceBlock)
            appendLine()
            appendLine("### Version française actuelle à corriger :")
            appendLine(currentFrenchBlock)
            appendLine()
            appendLine("### Version française finale corrigée (sans commentaire ni préambule) :")
        }
    }

    private fun countStrayAsianChars(text: String, doNotTranslate: Set<String>): Int {
        var stripped = text
        for (term in doNotTranslate) {
            if (term.isNotBlank()) stripped = stripped.replace(term, "")
        }
        return stripped.count { ch ->
            val code = ch.code
            code in 0x4E00..0x9FFF || code in 0x3040..0x30FF || code in 0xAC00..0xD7AF
        }
    }
}
