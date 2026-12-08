package com.nahrahviing.lecteurnovel.data.translation

import com.nahrahviing.lecteurnovel.data.local.NovelGlossaryEntryEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ExtractedTermDto(
    val source: String = "",
    val fr: String = "",
    val note: String = ""
)

@Serializable
data class Pass1TerminologyDto(
    val do_not_translate: List<String> = emptyList(),
    val complex_terms: List<ExtractedTermDto> = emptyList()
)

data class Pass1TerminologyResult(
    val doNotTranslate: List<String>,
    val complexTerms: List<ExtractedTermDto>
)

data class Pass2ValidationResult(
    val text: String,
    val isReliable: Boolean
)

/**
 * Gabarits de prompts, découpage adaptatif de chapitres et garde-fous qualité pour :
 *  - Pipeline Traduction 3 passes (`LFM2.5-2.6B` → `HY-MT1.5-1.8B` → `LFM2.5-2.6B`)
 *  - Pipeline Lissage monolingue FR 2 passes (`LFM2.5-2.6B` uniquement)
 */
object TranslationPrompts {

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val thinkBlockRegex = Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE)
    // Supprime uniquement une note d'éditeur/traducteur située sur la toute dernière ligne de sortie
    // sans jamais tronquer un paragraphe narratif/LitRPG contenant « Note : » au milieu d'un bloc.
    private val trailingNoteRegex = Regex(
        "\\n+(?:Note(?:\\s+de\\s+l'éditeur|\\s+du\\s+traducteur)?|Remarque|Explication|N\\.B\\.)\\s*:[^\\n]{0,300}$",
        setOf(RegexOption.IGNORE_CASE)
    )

    /**
     * Limites de découpage adaptées à la densité en tokens de chaque langue source :
     * en CJK (chinois/japonais), 1 caractère produit ~2 tokens français en sortie.
     */
    fun recommendedChunkLimits(sourceLang: SourceLanguage?): Pair<Int, Int> = when (sourceLang) {
        SourceLanguage.ZH, SourceLanguage.JA -> 550 to 4
        SourceLanguage.KO -> 750 to 4
        SourceLanguage.EN, null -> 1100 to 5
    }

    /**
     * Limite de caractères de l'extrait Passe 1 calibrée pour tenir confortablement dans
     * une fenêtre de contexte de 4096 tokens (en CJK, ~1.2 à 1.5 token par caractère).
     */
    fun recommendedPass1ExcerptMaxChars(sourceLang: SourceLanguage?): Int = when (sourceLang) {
        SourceLanguage.ZH, SourceLanguage.JA -> 1800
        SourceLanguage.KO -> 2400
        SourceLanguage.EN, null -> 4000
    }

    /**
     * Estime le budget `maxTokens` de sortie en tenant compte du facteur d'expansion CJK → FR.
     */
    fun estimateMaxOutputTokens(
        sourceText: String,
        sourceLang: SourceLanguage?,
        isPolish: Boolean = false
    ): Int {
        val len = sourceText.length.coerceAtLeast(1)
        val estimated = if (isPolish) {
            (len * 0.55).toInt() + 128
        } else {
            when (sourceLang) {
                SourceLanguage.ZH, SourceLanguage.JA -> (len * 2.5).toInt() + 128
                SourceLanguage.KO -> (len * 1.8).toInt() + 128
                SourceLanguage.EN, null -> (len * 0.65).toInt() + 128
            }
        }
        return estimated.coerceIn(384, 2048)
    }

    /**
     * Découpe un chapitre en blocs équilibrés en préservant les frontières de paragraphes,
     * et subdivise automatiquement un paragraphe exceptionnellement long sur ses phrases.
     */
    fun splitIntoChunks(
        content: String,
        sourceLang: SourceLanguage?
    ): List<List<String>> {
        val (maxChars, maxParas) = recommendedChunkLimits(sourceLang)
        return splitIntoChunks(content, maxCharsPerChunk = maxChars, maxParagraphsPerChunk = maxParas)
    }

    fun splitIntoChunks(
        content: String,
        maxCharsPerChunk: Int = 1300,
        maxParagraphsPerChunk: Int = 5
    ): List<List<String>> {
        val rawParagraphs = content
            .replace("\r\n", "\n")
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (rawParagraphs.isEmpty()) return emptyList()

        // Subdiviser les paragraphes démesurés (> 1.35× maxCharsPerChunk) pour éviter tout dépassement de contexte
        val hardSingleLimit = (maxCharsPerChunk * 1.35).toInt().coerceAtLeast(maxCharsPerChunk)
        val paragraphs = rawParagraphs.flatMap { para ->
            if (para.length <= hardSingleLimit) {
                listOf(para)
            } else {
                splitOversizedParagraph(para, maxCharsPerChunk)
            }
        }

        val chunks = mutableListOf<List<String>>()
        val current = mutableListOf<String>()
        var currentLen = 0

        for (para in paragraphs) {
            val wouldExceedChars = current.isNotEmpty() && (currentLen + para.length + 2 > maxCharsPerChunk)
            val wouldExceedParas = current.size >= maxParagraphsPerChunk
            if (wouldExceedChars || wouldExceedParas) {
                chunks.add(current.toList())
                current.clear()
                currentLen = 0
            }
            current.add(para)
            currentLen += para.length + 2
        }
        if (current.isNotEmpty()) {
            chunks.add(current.toList())
        }
        return chunks
    }

    private fun splitOversizedParagraph(paragraph: String, targetSize: Int): List<String> {
        val result = mutableListOf<String>()
        var remaining = paragraph.trim()
        val sentenceEnds = charArrayOf('.', '!', '?', '。', '！', '？', '…', ';')
        while (remaining.length > targetSize) {
            val searchLimit = minOf(remaining.length, targetSize)
            var splitIdx = -1
            for (i in searchLimit - 1 downTo (targetSize / 2).coerceAtLeast(1)) {
                if (remaining[i] in sentenceEnds) {
                    splitIdx = i + 1
                    break
                }
            }
            if (splitIdx <= 0) {
                val spaceIdx = remaining.lastIndexOf(' ', searchLimit - 1)
                splitIdx = if (spaceIdx > targetSize / 3) spaceIdx else searchLimit
            }
            val part = remaining.substring(0, splitIdx).trim()
            if (part.isNotEmpty()) result.add(part)
            remaining = remaining.substring(splitIdx).trim()
        }
        if (remaining.isNotEmpty()) result.add(remaining)
        return result
    }

    /**
     * Échantillonne début + milieu + fin d'un long chapitre afin que la Passe 1 détecte aussi
     * les personnages, lieux et techniques introduits après les 3 200 premiers caractères.
     */
    fun buildMultiZoneExcerpt(chapterText: String, maxChars: Int = 4200): String {
        val normalized = chapterText.trim()
        if (normalized.length <= maxChars) return normalized
        val headLen = (maxChars * 0.45).toInt()
        val midLen = (maxChars * 0.30).toInt()
        val tailLen = maxChars - headLen - midLen
        val midStart = ((normalized.length - midLen) / 2).coerceAtLeast(headLen)
        val tailStart = (normalized.length - tailLen).coerceAtLeast(midStart + midLen)
        return buildString {
            append(normalized.substring(0, headLen).trimEnd())
            append("\n[...]\n")
            append(normalized.substring(midStart, (midStart + midLen).coerceAtMost(normalized.length)).trim())
            append("\n[...]\n")
            append(normalized.substring(tailStart).trimStart())
        }
    }

    /**
     * Vérifie si un terme du glossaire apparaît réellement dans un texte :
     * - Pour les termes en alphabet latin/numérique : utilise des frontières de mots Unicode
     *   (évite que « Qi », « Or » ou « Li » ne matchent dans « qui », « alors », « lire »).
     * - Pour les écritures sans espaces (CJK / Hangul) : recherche exacte de sous-chaîne.
     */
    fun containsGlossaryTerm(text: String, term: String, ignoreCase: Boolean): Boolean {
        val trimmed = term.trim()
        if (trimmed.isEmpty() || text.isEmpty()) return false
        val hasCjkOrHangul = trimmed.any { ch ->
            val code = ch.code
            code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF ||
                code in 0x3040..0x30FF || code in 0xAC00..0xD7AF
        }
        if (hasCjkOrHangul) {
            return text.contains(trimmed, ignoreCase = false)
        }
        val escaped = Regex.escape(trimmed)
        val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
        // Frontières latines/numériques uniquement : bloque « Qi » dans « qui »/« équipe »
        // tout en autorisant les termes latins enchâssés dans du CJK (ex: « 体内的Qi沸腾 »).
        val pattern = Regex("(?<![A-Za-z0-9\\u00C0-\\u024F])$escaped(?![A-Za-z0-9\\u00C0-\\u024F])", options)
        return pattern.containsMatchIn(text)
    }

    private fun selectTopGlossaryMatches(
        glossaryEntries: List<NovelGlossaryEntryEntity>,
        limit: Int,
        matches: (NovelGlossaryEntryEntity) -> Boolean
    ): List<NovelGlossaryEntryEntity> {
        return glossaryEntries
            .asSequence()
            .filter { it.sourceTerm.isNotBlank() && matches(it) }
            .sortedWith(
                compareByDescending<NovelGlossaryEntryEntity> { it.isLockedByUser }
                    .thenByDescending { it.sourceTerm.length }
                    .thenBy { it.sourceTerm }
            )
            .take(limit)
            .toList()
    }

    private fun selectRelevantKnownTermsForPass1(
        excerpt: String,
        existingEntries: List<NovelGlossaryEntryEntity>,
        ignoreCase: Boolean,
        maxTerms: Int = 45,
        maxChars: Int = 700
    ): String {
        if (existingEntries.isEmpty()) return "aucun"
        // Prioriser les termes déjà présents dans l'extrait, puis les entrées verrouillées/longues
        val matched = existingEntries.filter { containsGlossaryTerm(excerpt, it.sourceTerm, ignoreCase) }
        val remainder = existingEntries.filter { it !in matched }
        val ordered = (matched + remainder).take(maxTerms)
        val sb = StringBuilder()
        for (entry in ordered) {
            val pair = "${entry.sourceTerm}=${entry.targetTerm}"
            val sep = if (sb.isEmpty()) "" else ", "
            if (sb.length + sep.length + pair.length > maxChars) break
            sb.append(sep).append(pair)
        }
        return sb.toString().ifBlank { "aucun" }
    }

    // -------------------------------------------------------------------------
    // PASSE 1 : LFM2.5-2.6B — Extraction terminologique & termes intouchables
    // -------------------------------------------------------------------------

    const val PASS1_SYSTEM_PROMPT =
        "Tu es un terminologue littéraire expert en webnovels (chinois, japonais, coréen, anglais vers français). " +
            "Réponds UNIQUEMENT par un objet JSON valide, sans texte avant ni après."

    fun buildPass1TerminologyPrompt(
        sourceLang: SourceLanguage,
        chapterExcerpt: String,
        existingEntries: List<NovelGlossaryEntryEntity>
    ): String {
        val excerptLimit = recommendedPass1ExcerptMaxChars(sourceLang)
        val clippedExcerpt = buildMultiZoneExcerpt(chapterExcerpt, maxChars = excerptLimit)
        val maxKnownTerms = when (sourceLang) {
            SourceLanguage.ZH, SourceLanguage.JA -> 30
            SourceLanguage.KO -> 35
            SourceLanguage.EN -> 45
        }
        val knownTerms = selectRelevantKnownTermsForPass1(
            excerpt = clippedExcerpt,
            existingEntries = existingEntries,
            ignoreCase = sourceLang == SourceLanguage.EN,
            maxTerms = maxKnownTerms
        )

        return buildString {
            appendLine("Langue source : ${sourceLang.frenchLabel} (${sourceLang.code}).")
            appendLine("Termes déjà enregistrés dans la Bible du roman (ne pas répéter) : $knownTerms")
            appendLine()
            appendLine("Analyse l'extrait ci-dessous et extrais uniquement les NOUVEAUX éléments importants :")
            appendLine("1. \"do_not_translate\" : noms propres, sigles, mots étrangers ou notions à conserver tels quels (max 10).")
            appendLine("2. \"complex_terms\" : termes techniques, rangs de cultivation, compétences, titres, lieux ou expressions idiomatiques avec leur traduction française précise (max 12).")
            appendLine()
            appendLine("Format JSON strict attendu :")
            appendLine("""{"do_not_translate": ["..."], "complex_terms": [{"source": "...", "fr": "...", "note": "type/genre"}]}""")
            appendLine()
            appendLine("Extrait du chapitre :")
            append(clippedExcerpt)
        }
    }

    fun parsePass1TerminologyJson(rawOutput: String): Pass1TerminologyResult {
        val withoutThink = rawOutput.replace(thinkBlockRegex, "")
        val cleaned = extractJsonObject(withoutThink) ?: return Pass1TerminologyResult(emptyList(), emptyList())
        return try {
            val dto = lenientJson.decodeFromString<Pass1TerminologyDto>(cleaned)
            val dnt = dto.do_not_translate
                .map { it.trim() }
                .filter { it.length in 2..60 }
                .distinct()
            val terms = dto.complex_terms
                .map { it.copy(source = it.source.trim(), fr = it.fr.trim(), note = it.note.trim()) }
                .filter { it.source.isNotEmpty() && it.fr.isNotEmpty() && it.source.length <= 80 && it.fr.length <= 120 }
                .distinctBy { it.source }
            Pass1TerminologyResult(doNotTranslate = dnt, complexTerms = terms)
        } catch (_: Exception) {
            Pass1TerminologyResult(emptyList(), emptyList())
        }
    }

    // -------------------------------------------------------------------------
    // PASSE 2 : HY-MT1.5-1.8B — Traduction avec intervention terminologique
    // -------------------------------------------------------------------------

    fun buildPass2HyMtPrompt(
        sourceLang: SourceLanguage,
        sourceBlock: String,
        glossaryEntries: List<NovelGlossaryEntryEntity>,
        previousFrenchContext: String = ""
    ): String {
        val ignoreCase = sourceLang == SourceLanguage.EN
        val matchingEntries = selectTopGlossaryMatches(glossaryEntries, limit = 20) { entry ->
            containsGlossaryTerm(sourceBlock, entry.sourceTerm, ignoreCase)
        }

        val contextBlock = previousFrenchContext.trim().takeLast(450)

        return if (sourceLang == SourceLanguage.ZH) {
            buildString {
                if (contextBlock.isNotBlank()) {
                    appendLine(contextBlock)
                    appendLine()
                }
                if (matchingEntries.isNotEmpty()) {
                    appendLine("参考下面的翻译：")
                    matchingEntries.forEach { entry ->
                        val target = if (entry.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE) {
                            entry.sourceTerm
                        } else {
                            entry.targetTerm
                        }
                        appendLine("${entry.sourceTerm} 翻译成 $target")
                    }
                }
                if (contextBlock.isNotBlank()) {
                    appendLine("参考上面的信息，把下面的文本翻译成法语，注意不需要翻译上文，也不要额外解释：")
                } else {
                    appendLine("将以下文本翻译为法语，注意只需要输出翻译后的结果，不要额外解释：")
                }
                append(sourceBlock)
            }
        } else {
            buildString {
                if (contextBlock.isNotBlank()) {
                    appendLine(contextBlock)
                    appendLine()
                }
                if (matchingEntries.isNotEmpty()) {
                    matchingEntries.forEach { entry ->
                        val target = if (entry.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE) {
                            entry.sourceTerm
                        } else {
                            entry.targetTerm
                        }
                        appendLine("Translate ${entry.sourceTerm} into $target")
                    }
                }
                if (contextBlock.isNotBlank()) {
                    appendLine(
                        "Based on the information above, translate the following ${sourceLang.englishName} text into French. " +
                            "Note that you do not need to translate the preceding text or provide any additional explanation:"
                    )
                } else {
                    appendLine(
                        "Translate the following ${sourceLang.englishName} text into French. " +
                            "Note that you only need to output the translated result, not additional explanation:"
                    )
                }
                append(sourceBlock)
            }
        }
    }

    /**
     * Valide le brouillon de Passe 2 (HY-MT1.5) avant de le transmettre à la Passe 3 :
     * détecte sortie vide, boucles de répétition, ou fuite massive de texte non traduit (CJK/Hangul).
     */
    fun validatePass2Translation(
        sourceBlock: String,
        rawTranslated: String,
        sourceLang: SourceLanguage,
        doNotTranslate: Set<String> = emptySet(),
        previousFrenchContext: String = ""
    ): Pass2ValidationResult {
        var cleaned = cleanModelOutput(rawTranslated)
        if (cleaned.isBlank()) {
            return Pass2ValidationResult(text = sourceBlock, isReliable = false)
        }
        cleaned = stripContextOverlap(previousFrenchContext, cleaned)
        if (cleaned.isBlank()) {
            return Pass2ValidationResult(text = sourceBlock, isReliable = false)
        }
        if (hasRepetitionLoop(cleaned)) {
            return Pass2ValidationResult(text = cleaned, isReliable = false)
        }
        cleaned = deduplicateConsecutiveSentences(cleaned, referenceSource = sourceBlock)
        if (sourceLang != SourceLanguage.EN) {
            val strayAsian = countStrayAsianChars(cleaned, doNotTranslate)
            val nonWsLen = cleaned.count { !it.isWhitespace() }.coerceAtLeast(1)
            if (strayAsian > 12 && strayAsian.toDouble() / nonWsLen > 0.25) {
                return Pass2ValidationResult(text = cleaned, isReliable = false)
            }
        }
        return Pass2ValidationResult(text = cleaned, isReliable = true)
    }

    /**
     * Valide un titre traduit en Passe 2 (rejette titre vide, hallucination excessive ou fuite CJK).
     */
    fun validateTranslatedTitle(
        originalTitle: String,
        rawTranslatedTitle: String,
        sourceLang: SourceLanguage,
        doNotTranslate: Set<String> = emptySet()
    ): Pass2ValidationResult {
        val cleaned = cleanModelOutput(rawTranslatedTitle)
            .lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.removePrefix("\"")?.removeSuffix("\"")
            ?.removePrefix("«")?.removeSuffix("»")
            ?.trim()
            .orEmpty()
        if (cleaned.isBlank()) return Pass2ValidationResult(originalTitle, isReliable = false)
        if (cleaned.length > maxOf(140, originalTitle.length * 4 + 30)) {
            return Pass2ValidationResult(originalTitle, isReliable = false)
        }
        if (sourceLang != SourceLanguage.EN && countStrayAsianChars(cleaned, doNotTranslate) > 2) {
            return Pass2ValidationResult(cleaned, isReliable = false)
        }
        return Pass2ValidationResult(cleaned, isReliable = true)
    }

    // -------------------------------------------------------------------------
    // PASSE 3 : LFM2.5-2.6B — Relecture bilingue & fluidification syntaxe FR
    // -------------------------------------------------------------------------

    const val PASS3_SYSTEM_PROMPT =
        "Tu es un éditeur littéraire francophone spécialisé en light novels et webnovels. " +
            "Tu relis une traduction française face à son texte original pour corriger les erreurs de sens " +
            "et rendre la syntaxe française naturelle, fluide et élégante. " +
            "Renvoie UNIQUEMENT le texte français corrigé, sans commentaire, sans introduction, sans guillemets englobants."

    fun buildPass3PolishPrompt(
        sourceLang: SourceLanguage,
        sourceBlock: String,
        pass2FrenchDraft: String,
        glossaryEntries: List<NovelGlossaryEntryEntity>,
        draftIsReliable: Boolean = true
    ): String {
        val ignoreCaseSrc = sourceLang == SourceLanguage.EN
        val matchingEntries = selectTopGlossaryMatches(glossaryEntries, limit = 20) { entry ->
            containsGlossaryTerm(sourceBlock, entry.sourceTerm, ignoreCaseSrc) ||
                (entry.targetTerm.isNotBlank() && containsGlossaryTerm(pass2FrenchDraft, entry.targetTerm, true))
        }

        return buildString {
            appendLine("Consignes strictes :")
            if (draftIsReliable) {
                appendLine("- Corrige toute erreur de traduction, contresens, oubli ou erreur de genre/pronom par rapport à l'original (${sourceLang.frenchLabel}).")
            } else {
                appendLine("- Traduis fidèlement et directement depuis le texte original (${sourceLang.frenchLabel}) vers un français littéraire naturel, sans recopier les défauts éventuels du brouillon.")
            }
            appendLine("- Fluidifie la syntaxe en français littéraire naturel (dialogues avec tirets cadratins « — » ou guillemets français « »).")
            appendLine("- Conserve exactement le même nombre de paragraphes, sans rien résumer ni inventer.")
            if (matchingEntries.isNotEmpty()) {
                appendLine("- Respecte impérativement ce glossaire :")
                matchingEntries.forEach { entry ->
                    if (entry.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE) {
                        appendLine("  • NE PAS TRADUIRE : ${entry.sourceTerm}")
                    } else {
                        val noteSuffix = if (entry.note.isNotBlank()) " (${entry.note})" else ""
                        appendLine("  • ${entry.sourceTerm} → ${entry.targetTerm}$noteSuffix")
                    }
                }
            }
            appendLine()
            appendLine("### Texte original (${sourceLang.code}) :")
            appendLine(sourceBlock)
            if (draftIsReliable && pass2FrenchDraft.isNotBlank()) {
                appendLine()
                appendLine("### Brouillon français (HY-MT1.5) :")
                appendLine(pass2FrenchDraft)
            }
            appendLine()
            appendLine("### Version française finale corrigée et fluide :")
        }
    }

    /**
     * Garde-fou anti-hallucination après la Passe 3 :
     * - Nettoie balises `<think>`, markdown, préambules et remarques finales ;
     * - Détecte les boucles de répétition ;
     * - Vérifie la cohérence de longueur et de structure en paragraphes face au brouillon HY-MT1.5 ;
     * - Vérifie qu'aucun bloc CJK/Hangul non autorisé ne subsiste ;
     * - En cas d'anomalie, bascule sur le brouillon uniquement s'il est lui-même de meilleure qualité.
     */
    fun validateAndFinalizePass3(
        pass2Draft: String,
        pass3Raw: String,
        doNotTranslate: Set<String> = emptySet(),
        draftIsReliable: Boolean = true,
        sourceBlock: String = "",
        previousFrenchContext: String = ""
    ): String {
        val referenceSource = sourceBlock.ifBlank { "" }
        val rawCleanDraft = stripContextOverlap(previousFrenchContext, cleanModelOutput(pass2Draft))
        val rawCleanPass3 = stripContextOverlap(previousFrenchContext, cleanModelOutput(pass3Raw))

        if (rawCleanPass3.isBlank()) return deduplicateConsecutiveSentences(rawCleanDraft, referenceSource)
        if (rawCleanDraft.isBlank()) return deduplicateConsecutiveSentences(rawCleanPass3, referenceSource)

        val pass3Looped = hasRepetitionLoop(rawCleanPass3)
        val draftLooped = hasRepetitionLoop(rawCleanDraft)
        if (pass3Looped) {
            return if (!draftLooped) {
                deduplicateConsecutiveSentences(rawCleanDraft, referenceSource)
            } else {
                deduplicateConsecutiveSentences(rawCleanPass3, referenceSource)
            }
        }

        val cleanedDraft = deduplicateConsecutiveSentences(rawCleanDraft, referenceSource)
        val cleanedPass3 = deduplicateConsecutiveSentences(rawCleanPass3, referenceSource)

        val strayPass3 = countStrayAsianChars(cleanedPass3, doNotTranslate)
        if (strayPass3 > 4) {
            if (draftIsReliable) {
                return cleanedDraft
            }
            val strayDraft = countStrayAsianChars(cleanedDraft, doNotTranslate)
            return if (strayPass3 < strayDraft) cleanedPass3 else cleanedDraft
        }

        // Si le brouillon Passe 2 était lui-même défaillant, on assouplit le ratio contre lui
        if (draftIsReliable) {
            val ratio = cleanedPass3.length.toDouble() / cleanedDraft.length.coerceAtLeast(1).toDouble()
            if (ratio < 0.50 || ratio > 1.75) {
                return cleanedDraft
            }
            if (hasSevereParagraphCollapse(cleanedDraft, cleanedPass3)) {
                return cleanedDraft
            }
        }

        return cleanedPass3
    }

    // -------------------------------------------------------------------------
    // LISSAGE SEUL (roman déjà traduit en FR) : LFM2.5-2.6B uniquement
    // -------------------------------------------------------------------------

    const val POLISH_TERMS_SYSTEM_PROMPT =
        "Tu es un éditeur littéraire francophone spécialisé en webnovels. " +
            "Réponds UNIQUEMENT par un objet JSON valide, sans texte avant ni après."

    fun buildFrenchPolishTermsPrompt(
        chapterExcerpt: String,
        existingEntries: List<NovelGlossaryEntryEntity>
    ): String {
        val clippedExcerpt = buildMultiZoneExcerpt(chapterExcerpt, maxChars = recommendedPass1ExcerptMaxChars(null))
        val knownTerms = selectRelevantKnownTermsForPass1(
            excerpt = clippedExcerpt,
            existingEntries = existingEntries,
            ignoreCase = true
        )

        return buildString {
            appendLine("Texte déjà traduit en français (souvent issu de traduction automatique ou rapide).")
            appendLine("Termes déjà présents dans la Bible du roman (ne pas répéter) : $knownTerms")
            appendLine()
            appendLine("Extrais uniquement les NOUVEAUX éléments importants pour garder une cohérence parfaite lors du lissage :")
            appendLine("1. \"do_not_translate\" : noms de personnages, lieux, sectes, titres ou notions à orthographier exactement de la même manière (max 10).")
            appendLine("2. \"complex_terms\" : termes mal traduits ou incohérents à normaliser en français propre (ex: calque anglais/MTL → forme française naturelle, max 10).")
            appendLine()
            appendLine("Format JSON strict attendu :")
            appendLine("""{"do_not_translate": ["..."], "complex_terms": [{"source": "...", "fr": "...", "note": "type/genre"}]}""")
            appendLine()
            appendLine("Extrait du chapitre :")
            append(clippedExcerpt)
        }
    }

    const val POLISH_ONLY_SYSTEM_PROMPT =
        "Tu es un éditeur littéraire francophone spécialisé en light novels et webnovels. " +
            "On te confie un texte déjà traduit en français mais maladroit, lourd ou issu de traduction automatique. " +
            "Ta mission est de le lisser dans un français littéraire naturel, fluide, grammaticalement irréprochable et agréable à lire, " +
            "sans jamais résumer, couper, censurer ni inventer d'événements. " +
            "Renvoie UNIQUEMENT le texte français lissé, sans commentaire ni introduction."

    fun buildFrenchTitlePolishPrompt(
        originalTitle: String,
        glossaryEntries: List<NovelGlossaryEntryEntity>
    ): String {
        val matchingEntries = glossaryEntries.filter { entry ->
            entry.sourceTerm.isNotBlank() && containsGlossaryTerm(originalTitle, entry.sourceTerm, ignoreCase = true)
        }.take(8)
        return buildString {
            appendLine("Corrige uniquement l'orthographe et la fluidité de ce titre de chapitre en français, sur une seule ligne, sans inventer de sous-titre.")
            if (matchingEntries.isNotEmpty()) {
                appendLine("Glossaire :")
                matchingEntries.forEach { entry ->
                    if (entry.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE) {
                        appendLine("- Conserver : ${entry.sourceTerm}")
                    } else {
                        appendLine("- ${entry.sourceTerm} → ${entry.targetTerm}")
                    }
                }
            }
            appendLine("Titre : $originalTitle")
            append("Titre corrigé :")
        }
    }

    fun validatePolishedTitle(originalTitle: String, rawPolishedTitle: String): String {
        val cleaned = cleanModelOutput(rawPolishedTitle)
            .lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.removePrefix("\"")?.removeSuffix("\"")
            ?.removePrefix("«")?.removeSuffix("»")
            ?.trim()
            .orEmpty()
        if (cleaned.isBlank()) return originalTitle
        // Éviter qu'un titre court (« Chapitre 12 ») ne soit allongé artificiellement par une hallucination
        if (originalTitle.length <= 20 && cleaned.length > originalTitle.length + 25) {
            return originalTitle
        }
        val ratio = cleaned.length.toDouble() / originalTitle.length.coerceAtLeast(1).toDouble()
        if (ratio < 0.45 || ratio > 2.2) return originalTitle
        return cleaned
    }

    fun buildFrenchPolishOnlyPrompt(
        frenchBlock: String,
        glossaryEntries: List<NovelGlossaryEntryEntity>,
        previousFrenchContext: String = ""
    ): String {
        val matchingEntries = selectTopGlossaryMatches(glossaryEntries, limit = 20) { entry ->
            containsGlossaryTerm(frenchBlock, entry.sourceTerm, ignoreCase = true) ||
                (entry.targetTerm.isNotBlank() && containsGlossaryTerm(frenchBlock, entry.targetTerm, ignoreCase = true))
        }

        val contextBlock = previousFrenchContext.trim().takeLast(450)

        return buildString {
            appendLine("Consignes strictes de lissage :")
            appendLine("- Corrige les lourdeurs, calques de traduction automatique, fautes d'orthographe, accords, conjugaisons et confusions de pronoms/genres (il/elle).")
            appendLine("- Fluidifie la syntaxe et les dialogues (tirets cadratins « — » ou guillemets français « ») tout en préservant fidèlement le sens, le ton et les détails.")
            appendLine("- Conserve exactement le même nombre de paragraphes, sans résumer ni ajouter de contenu inventé.")
            if (matchingEntries.isNotEmpty()) {
                appendLine("- Respecte impérativement cette Bible du roman :")
                matchingEntries.forEach { entry ->
                    if (entry.entryType == NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE) {
                        appendLine("  • CONSERVER TEL QUEL : ${entry.sourceTerm}")
                    } else {
                        val noteSuffix = if (entry.note.isNotBlank()) " (${entry.note})" else ""
                        appendLine("  • ${entry.sourceTerm} → ${entry.targetTerm}$noteSuffix")
                    }
                }
            }
            if (contextBlock.isNotBlank()) {
                appendLine()
                appendLine("### Contexte français précédent (pour la continuité des temps et pronoms, ne pas le répéter) :")
                appendLine(contextBlock)
            }
            appendLine()
            appendLine("### Texte français à lisser :")
            appendLine(frenchBlock)
            appendLine()
            appendLine("### Version française lissée :")
        }
    }

    /**
     * Garde-fou qualité après le lissage monolingue FR :
     * rejette toute troncature, boucle de répétition, perte massive de paragraphes ou résidu CJK.
     */
    fun validateAndFinalizeFrenchPolish(
        originalFrench: String,
        polishedRaw: String,
        doNotTranslate: Set<String> = emptySet(),
        previousFrenchContext: String = ""
    ): String {
        val cleanedOriginal = cleanModelOutput(originalFrench)
        val strippedPolished = stripContextOverlap(previousFrenchContext, cleanModelOutput(polishedRaw))

        if (strippedPolished.isBlank()) return cleanedOriginal
        if (cleanedOriginal.isBlank()) return deduplicateConsecutiveSentences(strippedPolished, referenceSource = cleanedOriginal)

        if (hasRepetitionLoop(strippedPolished)) {
            return cleanedOriginal
        }

        val cleanedPolished = deduplicateConsecutiveSentences(strippedPolished, referenceSource = cleanedOriginal)

        val ratio = cleanedPolished.length.toDouble() / cleanedOriginal.length.coerceAtLeast(1).toDouble()
        if (ratio < 0.55 || ratio > 1.65) {
            return cleanedOriginal
        }

        if (hasSevereParagraphCollapse(cleanedOriginal, cleanedPolished)) {
            return cleanedOriginal
        }

        val strayAsianChars = countStrayAsianChars(cleanedPolished, doNotTranslate)
        if (strayAsianChars > 4) {
            return cleanedOriginal
        }

        return cleanedPolished
    }

    /**
     * Supprime un éventuel écho du contexte précédent (1 ou 2 derniers paragraphes ou dernière phrase)
     * recopié par le modèle au tout début du bloc courant.
     */
    fun stripContextOverlap(previousContext: String, currentBlock: String): String {
        val prev = previousContext.trim()
        val curr = currentBlock.trim()
        if (prev.isEmpty() || curr.isEmpty()) return curr

        val prevParas = prev.split(Regex("\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        val currParas = curr.split(Regex("\\n+")).map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        if (prevParas.isEmpty() || currParas.isEmpty()) return curr

        // 1. Retirer jusqu'à 2 paragraphes de tête recopiés depuis la fin du bloc précédent
        val maxCheck = minOf(2, prevParas.size, currParas.size)
        var removedCount = 0
        for (k in maxCheck downTo 1) {
            val tailPrev = prevParas.takeLast(k)
            val headCurr = currParas.take(k)
            val allMatch = tailPrev.indices.all { i ->
                areDuplicateUnits(tailPrev[i], headCurr[i], minNormalizedLen = 12)
            }
            if (allMatch) {
                removedCount = k
                break
            }
        }
        if (removedCount > 0 && removedCount < currParas.size) {
            repeat(removedCount) { currParas.removeAt(0) }
            return currParas.joinToString("\n\n")
        }

        // 2. Sinon, vérifier si la dernière phrase du bloc précédent est répétée en tête du 1er paragraphe
        val lastPrevSentence = splitSentencesPreservingSpans(prevParas.last()).lastOrNull()?.trim().orEmpty()
        val firstCurrSentences = splitSentencesPreservingSpans(currParas.first())
        if (
            lastPrevSentence.isNotEmpty() &&
            firstCurrSentences.size >= 2 &&
            areDuplicateUnits(lastPrevSentence, firstCurrSentences.first(), minNormalizedLen = 14)
        ) {
            val remainingFirstPara = firstCurrSentences.drop(1).joinToString("").trim()
            if (remainingFirstPara.isNotEmpty()) {
                currParas[0] = remainingFirstPara
                return currParas.joinToString("\n\n")
            }
        }

        return curr
    }

    /**
     * Supprime les paragraphes ou phrases identiques qui apparaissent deux fois de suite
     * (artefact courant des petits LLM quantifiés Q4), tout en préservant :
     * - les courtes exclamations stylistiques (« Non ! Non ! », « Vite ! Vite ! ») ;
     * - les répétitions déjà présentes volontairement dans le texte source.
     */
    fun deduplicateConsecutiveSentences(text: String, referenceSource: String = ""): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return trimmed

        // Si le texte source lui-même contient déjà une répétition consécutive intentionnelle, ne pas toucher
        if (referenceSource.isNotBlank() && hasConsecutiveDuplicateUnit(referenceSource)) {
            return trimmed
        }

        val rawParagraphs = trimmed.split(Regex("\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        if (rawParagraphs.isEmpty()) return trimmed

        val dedupedParagraphs = mutableListOf<String>()
        for (para in rawParagraphs) {
            val cleanedPara = deduplicateConsecutiveSentencesInParagraph(para)
            if (cleanedPara.isEmpty()) continue
            val prevPara = dedupedParagraphs.lastOrNull()
            if (prevPara != null && areDuplicateUnits(prevPara, cleanedPara, minNormalizedLen = 12)) {
                continue
            }
            dedupedParagraphs.add(cleanedPara)
        }
        return dedupedParagraphs.joinToString("\n\n").ifBlank { trimmed }
    }

    /**
     * Assemble les blocs traduits/lissés d'un chapitre en retirant tout chevauchement résiduel
     * à la frontière entre deux blocs consécutifs.
     */
    fun joinChunksWithoutOverlap(chunks: List<String>): String {
        if (chunks.isEmpty()) return ""
        val assembled = mutableListOf<String>()
        for (chunk in chunks) {
            val trimmed = chunk.trim()
            if (trimmed.isEmpty()) continue
            val prev = assembled.lastOrNull()
            val cleaned = if (prev != null) {
                stripContextOverlap(prev, trimmed)
            } else {
                trimmed
            }
            if (cleaned.isNotEmpty()) {
                assembled.add(cleaned)
            }
        }
        return assembled.joinToString("\n\n")
    }

    private fun deduplicateConsecutiveSentencesInParagraph(paragraph: String): String {
        val spans = splitSentencesPreservingSpans(paragraph)
        if (spans.size < 2) return paragraph

        val kept = mutableListOf<String>()
        for (span in spans) {
            val prev = kept.lastOrNull()
            if (prev != null && areDuplicateUnits(prev, span, minNormalizedLen = 14)) {
                continue
            }
            kept.add(span)
        }
        return kept.joinToString("").trim()
    }

    private fun hasConsecutiveDuplicateUnit(text: String): Boolean {
        val paragraphs = text.split(Regex("\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        for (i in 1 until paragraphs.size) {
            if (areDuplicateUnits(paragraphs[i - 1], paragraphs[i], minNormalizedLen = 12)) return true
        }
        for (para in paragraphs) {
            val sentences = splitSentencesPreservingSpans(para)
            for (i in 1 until sentences.size) {
                if (areDuplicateUnits(sentences[i - 1], sentences[i], minNormalizedLen = 14)) return true
            }
        }
        return false
    }

    private val sentenceSpanRegex = Regex("""[^.!?。！？…]+(?:[.!?。！？…]+(?:[»"'”’\)\]]+)?|\z)\s*""")

    private fun splitSentencesPreservingSpans(paragraph: String): List<String> {
        val matches = sentenceSpanRegex.findAll(paragraph)
            .map { it.value }
            .filter { it.isNotBlank() }
            .toList()
        return if (matches.isEmpty()) listOf(paragraph) else matches
    }

    private fun normalizeForDedup(unit: String): String {
        return unit
            .lowercase()
            .replace(Regex("""[«»"'“”‘’—–\-]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trimEnd('.', '!', '?', '。', '！', '？', '…', ',', ';', ':')
            .trim()
    }

    private fun areDuplicateUnits(a: String, b: String, minNormalizedLen: Int): Boolean {
        val normA = normalizeForDedup(a)
        val normB = normalizeForDedup(b)
        if (normA.isEmpty() || normB.isEmpty()) return false
        val hasCjk = normA.any { it.code in 0x3040..0x9FFF || it.code in 0xAC00..0xD7AF }
        val minLen = if (hasCjk) minOf(6, minNormalizedLen) else minNormalizedLen
        val wordsA = normA.split(' ').filter { it.isNotBlank() }
        val wordsB = normB.split(' ').filter { it.isNotBlank() }

        // Protéger les exclamations très courtes (« Non ! Non ! », « Cours ! Cours ! »)
        if (!hasCjk && normA.length < minLen && wordsA.size < 3) return false
        if (hasCjk && normA.length < minLen) return false

        if (normA == normB) return true

        // Tolérance légère pour ponctuation/article mineur sur phrases moyennes à longues
        if (!hasCjk && normA.length >= 28 && normB.length >= 28 && wordsA.size >= 5 && wordsB.size >= 5) {
            val minSize = minOf(wordsA.size, wordsB.size).toDouble()
            val maxSize = maxOf(wordsA.size, wordsB.size).toDouble()
            if (minSize / maxSize < 0.85) return false
            val setA = wordsA.toSet()
            val setB = wordsB.toSet()
            val overlap = setA.intersect(setB).size.toDouble()
            val union = setA.union(setB).size.toDouble().coerceAtLeast(1.0)
            if (overlap / union >= 0.90) return true
        }
        return false
    }

    /**
     * Détecte les boucles dégénératives typiques des petits modèles quantifiés Q4 :
     * - même phrase/ligne répétée >= 3 fois ;
     * - même séquence de 6 mots répétée >= 4 fois dans un même bloc.
     */
    fun hasRepetitionLoop(text: String): Boolean {
        if (text.length < 80) return false

        // 1. Répétition de segments séparés par ponctuation ou retours à la ligne
        val segments = text.split(Regex("[.!?。！？\\n]+"))
            .map { it.trim().lowercase() }
            .filter { it.length >= 16 }
        if (segments.size >= 3) {
            val counts = segments.groupingBy { it }.eachCount()
            if (counts.values.any { it >= 3 }) return true
        }

        // 2. Répétition de 5-grammes consécutifs ou fréquents
        val words = text.lowercase()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        if (words.size >= 25) {
            val nGramCounts = mutableMapOf<String, Int>()
            for (i in 0..(words.size - 5)) {
                val gram = "${words[i]} ${words[i + 1]} ${words[i + 2]} ${words[i + 3]} ${words[i + 4]}"
                val next = (nGramCounts[gram] ?: 0) + 1
                if (next >= 4) return true
                nGramCounts[gram] = next
            }
        }
        return false
    }

    private fun hasSevereParagraphCollapse(reference: String, candidate: String): Boolean {
        val refParas = reference.split("\n").count { it.trim().isNotEmpty() }
        if (refParas < 3) return false
        val candParas = candidate.split("\n").count { it.trim().isNotEmpty() }
        return candParas == 1 || candParas < (refParas + 1) / 2
    }

    private fun countStrayAsianChars(text: String, doNotTranslate: Set<String>): Int {
        var stripped = text
        for (term in doNotTranslate) {
            if (term.isNotBlank()) {
                stripped = stripped.replace(term, "")
            }
        }
        return stripped.count { ch ->
            val code = ch.code
            code in 0x4E00..0x9FFF || code in 0x3040..0x30FF || code in 0xAC00..0xD7AF
        }
    }

    fun cleanModelOutput(raw: String): String {
        var text = raw.replace(thinkBlockRegex, "").trim()
        // Supprimer une éventuelle remarque d'éditeur ajoutée après un bloc markdown ou en fin de réponse
        text = text.replace(trailingNoteRegex, "").trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```json")
                .removePrefix("```text")
                .removePrefix("```markdown")
                .removePrefix("```")
            if (text.endsWith("```")) {
                text = text.removeSuffix("```")
            }
            text = text.trim()
        }
        // Supprimer un éventuel préambule court (traduction OU lissage)
        val firstLine = text.substringBefore('\n').trim()
        if (
            firstLine.endsWith(":") &&
            firstLine.length < 85 &&
            (firstLine.contains("traduction", ignoreCase = true) ||
                firstLine.contains("version française", ignoreCase = true) ||
                firstLine.contains("corrigée", ignoreCase = true) ||
                firstLine.contains("lissé", ignoreCase = true) ||
                firstLine.contains("lissée", ignoreCase = true) ||
                firstLine.contains("voici le texte", ignoreCase = true) ||
                firstLine.contains("voici la version", ignoreCase = true))
        ) {
            text = text.substringAfter('\n', "").trim()
        }
        // Re-vérifier après retrait d'un éventuel bloc markdown englobant
        text = text.replace(trailingNoteRegex, "").trim()
        return text
    }

    private fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return raw.substring(start, end + 1)
    }
}
