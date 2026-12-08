package com.nahrahviing.lecteurnovel.data.translation

import com.nahrahviing.lecteurnovel.data.local.NovelGlossaryEntryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationPromptsTest {

    @Test
    fun splitIntoChunks_preservesParagraphsAndRespectsLimits() {
        val content = (1..12).joinToString("\n\n") { idx ->
            "Paragraphe numéro $idx contenant un texte narratif suffisamment long pour tester le découpage."
        }
        val chunks = TranslationPrompts.splitIntoChunks(
            content = content,
            maxCharsPerChunk = 300,
            maxParagraphsPerChunk = 4
        )
        assertTrue(chunks.size >= 3)
        assertTrue(chunks.all { it.size <= 4 })
        assertEquals(12, chunks.sumOf { it.size })
    }

    @Test
    fun parsePass1TerminologyJson_handlesFencedJsonAndDeduplicates() {
        val raw = """
            Voici le résultat :
            ```json
            {
              "do_not_translate": ["Qi", "Qi", "a", "Mana Core"],
              "complex_terms": [
                {"source": "筑基期", "fr": "Stade de Fondation", "note": "rang de cultivation"},
                {"source": "筑基期", "fr": "Doublon ignoré", "note": ""},
                {"source": "宗门", "fr": "Secte", "note": "organisation"}
              ]
            }
            ```
        """.trimIndent()

        val result = TranslationPrompts.parsePass1TerminologyJson(raw)
        assertEquals(listOf("Qi", "Mana Core"), result.doNotTranslate)
        assertEquals(2, result.complexTerms.size)
        assertEquals("Stade de Fondation", result.complexTerms.first().fr)
        assertEquals("Secte", result.complexTerms[1].fr)
    }

    @Test
    fun buildPass2HyMtPrompt_usesOfficialChineseTemplateAndFiltersRelevantGlossary() {
        val glossary = listOf(
            NovelGlossaryEntryEntity(
                novelUrl = "https://example.com/n1",
                sourceTerm = "筑基期",
                targetTerm = "Stade de Fondation",
                entryType = NovelGlossaryEntryEntity.TYPE_GLOSSARY
            ),
            NovelGlossaryEntryEntity(
                novelUrl = "https://example.com/n1",
                sourceTerm = "Qi",
                targetTerm = "Qi",
                entryType = NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE
            ),
            NovelGlossaryEntryEntity(
                novelUrl = "https://example.com/n1",
                sourceTerm = "AbsentTerm",
                targetTerm = "Terme Absent",
                entryType = NovelGlossaryEntryEntity.TYPE_GLOSSARY
            )
        )

        val prompt = TranslationPrompts.buildPass2HyMtPrompt(
            sourceLang = SourceLanguage.ZH,
            sourceBlock = "他终于突破到了筑基期，体内的Qi沸腾不已。",
            glossaryEntries = glossary,
            previousFrenchContext = "Il médita toute la nuit dans la grotte silencieuse."
        )

        assertTrue(prompt.contains("参考下面的翻译："))
        assertTrue(prompt.contains("筑基期 翻译成 Stade de Fondation"))
        assertTrue(prompt.contains("Qi 翻译成 Qi"))
        assertFalse(prompt.contains("AbsentTerm"))
        assertTrue(prompt.contains("参考上面的信息，把下面的文本翻译成法语"))
        assertTrue(prompt.contains("Il médita toute la nuit"))

        // Sans contexte précédent, le gabarit direct officiel est utilisé
        val promptNoContext = TranslationPrompts.buildPass2HyMtPrompt(
            sourceLang = SourceLanguage.ZH,
            sourceBlock = "他终于突破到了筑基期。",
            glossaryEntries = glossary,
            previousFrenchContext = ""
        )
        assertTrue(promptNoContext.contains("将以下文本翻译为法语"))
    }

    @Test
    fun buildPass2HyMtPrompt_usesEnglishWrapperForJapaneseAndEnglish() {
        val glossary = listOf(
            NovelGlossaryEntryEntity(
                novelUrl = "https://example.com/n2",
                sourceTerm = "魔力",
                targetTerm = "mana",
                entryType = NovelGlossaryEntryEntity.TYPE_GLOSSARY
            )
        )
        val prompt = TranslationPrompts.buildPass2HyMtPrompt(
            sourceLang = SourceLanguage.JA,
            sourceBlock = "彼の魔力が静かに溢れ出した。",
            glossaryEntries = glossary
        )
        assertTrue(prompt.contains("Translate 魔力 into mana"))
        assertTrue(prompt.contains("Translate the following Japanese text into French"))
    }

    @Test
    fun splitIntoChunks_adaptsLimitsForCjkAndSplitsOversizedParagraph() {
        val cjkContent = (1..10).joinToString("\n\n") { "他盘膝坐下，静静运转体内的混元灵诀，感受到丹田之中逐渐汇聚起澎湃的灵气。".repeat(3) }
        val cjkChunks = TranslationPrompts.splitIntoChunks(cjkContent, SourceLanguage.ZH)
        assertTrue(cjkChunks.size >= 3)
        assertTrue(cjkChunks.all { it.size <= 4 })

        val giantParagraph = (1..30).joinToString(" ") { "Cette phrase narrative illustre un paragraphe très long sans saut de ligne." }
        val splitGiant = TranslationPrompts.splitIntoChunks(giantParagraph, maxCharsPerChunk = 400, maxParagraphsPerChunk = 4)
        assertTrue(splitGiant.size >= 4)
        assertTrue(splitGiant.flatten().all { it.length <= 450 })
    }

    @Test
    fun estimateMaxOutputTokens_givesLargerBudgetForCjkExpansion() {
        val cjkSample = "灵气复苏之后少年踏上了修仙之路。".repeat(25) // 400 chars
        val enSample = "The young man stepped onto the path. ".repeat(11) // ~407 chars
        val cjkTokens = TranslationPrompts.estimateMaxOutputTokens(cjkSample, SourceLanguage.ZH, isPolish = false)
        val enTokens = TranslationPrompts.estimateMaxOutputTokens(enSample, SourceLanguage.EN, isPolish = false)
        assertTrue("Expected CJK token budget ($cjkTokens) > EN token budget ($enTokens)", cjkTokens > enTokens)
    }

    @Test
    fun buildMultiZoneExcerpt_samplesHeadMiddleAndTail() {
        val head = "DEBUT_CHAPITRE " + "a".repeat(2500)
        val mid = " MILIEU_PERSONNAGE_X "
        val tail = "b".repeat(2500) + " FIN_TECHNIQUE_Y"
        val excerpt = TranslationPrompts.buildMultiZoneExcerpt(head + mid + tail, maxChars = 1000)
        assertTrue(excerpt.contains("DEBUT_CHAPITRE"))
        assertTrue(excerpt.contains("MILIEU_PERSONNAGE_X"))
        assertTrue(excerpt.contains("FIN_TECHNIQUE_Y"))
        assertTrue(excerpt.contains("[...]"))
    }

    @Test
    fun containsGlossaryTerm_respectsWordBoundariesForLatinAndExactForCjk() {
        assertTrue(TranslationPrompts.containsGlossaryTerm("Il concentra son Qi dans ses méridiens.", "Qi", ignoreCase = true))
        assertFalse(TranslationPrompts.containsGlossaryTerm("L'homme qui marchait dans l'équipe.", "Qi", ignoreCase = true))
        assertFalse(TranslationPrompts.containsGlossaryTerm("Il devait lire ce livre alors qu'il pleuvait.", "Li", ignoreCase = true))
        assertTrue(TranslationPrompts.containsGlossaryTerm("Maître Li ouvrit les yeux.", "Li", ignoreCase = true))
        assertTrue(TranslationPrompts.containsGlossaryTerm("他终于突破到了筑基期。", "筑基期", ignoreCase = false))
    }

    @Test
    fun validatePass2Translation_flagsStrayCjkAndRepetitionLoopsAsUnreliable() {
        val clean = TranslationPrompts.validatePass2Translation(
            sourceBlock = "他睁开了双眼。",
            rawTranslated = "Il ouvrit les yeux.",
            sourceLang = SourceLanguage.ZH
        )
        assertTrue(clean.isReliable)
        assertEquals("Il ouvrit les yeux.", clean.text)

        val leaked = TranslationPrompts.validatePass2Translation(
            sourceBlock = "他终于突破到了筑基期，体内的灵气沸腾不已，周围的空气都开始剧烈震动起来。",
            rawTranslated = "Il a percé 他终于突破到了筑基期体内的灵气沸腾不已周围的空气都开始剧烈震动起来。",
            sourceLang = SourceLanguage.ZH
        )
        assertFalse(leaked.isReliable)

        val looped = TranslationPrompts.validatePass2Translation(
            sourceBlock = "He walked down the road.",
            rawTranslated = "Il marcha lentement sur la route sombre. Il marcha lentement sur la route sombre. Il marcha lentement sur la route sombre.",
            sourceLang = SourceLanguage.EN
        )
        assertFalse(looped.isReliable)
    }

    @Test
    fun hasRepetitionLoop_detectsDegenerativeRepeatsWithoutFalsePositives() {
        val normal = "Lin Feng avança dans la cour silencieuse. Le vent d'automne soulevait quelques feuilles mortes autour de ses bottes. Il leva les yeux vers la tour centrale."
        assertFalse(TranslationPrompts.hasRepetitionLoop(normal))

        val sentenceLoop = "Il frappa l'épée contre le bouclier de pierre.\nIl frappa l'épée contre le bouclier de pierre.\nIl frappa l'épée contre le bouclier de pierre."
        assertTrue(TranslationPrompts.hasRepetitionLoop(sentenceLoop))
    }

    @Test
    fun validateAndFinalizePass3_acceptsCleanFrenchAndFallsBackOnAnomalies() {
        val draft = "Il franchit finalement le seuil du Stade de Fondation, tandis que son Qi grondait dans ses méridiens."

        val goodPass3 = "<think>vérification syntaxe</think>\n```text\nVersion française corrigée :\nIl franchit enfin le seuil du Stade de Fondation, tandis que son Qi grondait dans ses méridiens.\n```\nNote : j'ai fluidifié la phrase."
        val validatedGood = TranslationPrompts.validateAndFinalizePass3(
            pass2Draft = draft,
            pass3Raw = goodPass3,
            doNotTranslate = setOf("Qi")
        )
        assertEquals(
            "Il franchit enfin le seuil du Stade de Fondation, tandis que son Qi grondait dans ses méridiens.",
            validatedGood
        )

        // Truncated pass 3 falls back to Pass 2 draft
        val truncatedPass3 = "Il franchit."
        assertEquals(draft, TranslationPrompts.validateAndFinalizePass3(draft, truncatedPass3))

        // Unauthorized CJK leakage falls back to Pass 2 draft
        val cjkLeakPass3 = "Il franchit finalement le seuil du 筑基期体内的力量沸腾不已 dans ses méridiens."
        assertEquals(draft, TranslationPrompts.validateAndFinalizePass3(draft, cjkLeakPass3))

        // Whitelisted CJK do-not-translate term is allowed
        val whitelistedPass3 = "Il franchit enfin le seuil du 筑基期, tandis que son Qi grondait dans ses méridiens."
        assertEquals(
            whitelistedPass3,
            TranslationPrompts.validateAndFinalizePass3(
                pass2Draft = draft,
                pass3Raw = whitelistedPass3,
                doNotTranslate = setOf("筑基期", "Qi")
            )
        )

        // Severe paragraph collapse falls back to Pass 2 draft
        val multiParaDraft = "Premier paragraphe assez détaillé.\n\nDeuxième paragraphe avec dialogue.\n\nTroisième paragraphe de conclusion.\n\nQuatrième paragraphe final."
        val collapsedPass3 = "Premier paragraphe assez détaillé. Deuxième paragraphe avec dialogue. Troisième paragraphe de conclusion. Quatrième paragraphe final."
        assertEquals(multiParaDraft, TranslationPrompts.validateAndFinalizePass3(multiParaDraft, collapsedPass3))
    }

    @Test
    fun buildFrenchPolishOnlyPrompt_includesMatchingGlossaryAndRollingContext() {
        val glossary = listOf(
            NovelGlossaryEntryEntity(
                novelUrl = "https://example.com/fr-novel",
                sourceTerm = "Lin Feng",
                targetTerm = "Lin Feng",
                entryType = NovelGlossaryEntryEntity.TYPE_DO_NOT_TRANSLATE
            ),
            NovelGlossaryEntryEntity(
                novelUrl = "https://example.com/fr-novel",
                sourceTerm = "Cultivation Base",
                targetTerm = "niveau de cultivation",
                entryType = NovelGlossaryEntryEntity.TYPE_GLOSSARY
            ),
            NovelGlossaryEntryEntity(
                novelUrl = "https://example.com/fr-novel",
                sourceTerm = "TermeNonPresent",
                targetTerm = "Ignoré",
                entryType = NovelGlossaryEntryEntity.TYPE_GLOSSARY
            )
        )

        val prompt = TranslationPrompts.buildFrenchPolishOnlyPrompt(
            frenchBlock = "Lin Feng regardait son Cultivation Base monter très rapidement dans la salle.",
            glossaryEntries = glossary,
            previousFrenchContext = "La nuit était tombée sur la secte du Lotus Blanc."
        )

        assertTrue(prompt.contains("CONSERVER TEL QUEL : Lin Feng"))
        assertTrue(prompt.contains("Cultivation Base → niveau de cultivation"))
        assertFalse(prompt.contains("TermeNonPresent"))
        assertTrue(prompt.contains("La nuit était tombée sur la secte du Lotus Blanc."))
    }

    @Test
    fun validateAndFinalizeFrenchPolish_acceptsGoodRewriteAndProtectsAgainstTruncationAndPreamble() {
        val original = "Il a couru très vite vers la porte de la ville, son cœur battait fort et il ne savait pas quoi faire ensuite."
        val polished = "Voici le texte lissé :\nIl courut à toute allure vers la porte de la cité, le cœur battant la chamade, incapable de décider de la suite.\n\nRemarque : style amélioré."

        val result = TranslationPrompts.validateAndFinalizeFrenchPolish(
            originalFrench = original,
            polishedRaw = polished
        )
        assertEquals(
            "Il courut à toute allure vers la porte de la cité, le cœur battant la chamade, incapable de décider de la suite.",
            result
        )

        // Truncated output falls back safely to original French
        assertEquals(
            original,
            TranslationPrompts.validateAndFinalizeFrenchPolish(original, "Il courut.")
        )
    }

    @Test
    fun validatePolishedTitle_protectsShortTitlesAndCleansFormatting() {
        assertEquals(
            "Chapitre 12 : L'Éveil du Lotus",
            TranslationPrompts.validatePolishedTitle(
                originalTitle = "Chapitre 12 : L'eveil du lotus",
                rawPolishedTitle = "« Chapitre 12 : L'Éveil du Lotus »"
            )
        )
        // Rejects hallucinated subtitle added to a short title
        assertEquals(
            "Chapitre 12",
            TranslationPrompts.validatePolishedTitle(
                originalTitle = "Chapitre 12",
                rawPolishedTitle = "Chapitre 12 : La grande bataille finale de l'empereur céleste contre les ténèbres"
            )
        )
    }

    @Test
    fun aiPolishedUrlHelpers_buildAndExtractCleanly() {
        val rawUrl = "https://chireads.com/novel/mon-roman-fr"
        val polishedUrl = com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity.buildAiPolishedUrl(rawUrl)
        assertEquals("ai_polish::$rawUrl", polishedUrl)
        assertEquals(
            polishedUrl,
            com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity.buildAiPolishedUrl(polishedUrl)
        )
        assertEquals(
            rawUrl,
            com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity.extractSourceUrl(polishedUrl)
        )
    }

    @Test
    fun cleanModelOutput_preservesMidChunkLitRpgNoteWhileStrippingTrailingEditorNote() {
        val litRpgText = "Système : Niveau supérieur !\nNote : +5 Force, +3 Agilité.\n\nLin Feng sourit en observant sa nouvelle fiche de statut."
        assertEquals(litRpgText, TranslationPrompts.cleanModelOutput(litRpgText))

        val withTrailingMeta = "Il rengaina son épée lentement.\n\nNote : j'ai fluidifié la tournure finale."
        assertEquals("Il rengaina son épée lentement.", TranslationPrompts.cleanModelOutput(withTrailingMeta))
    }

    @Test
    fun recommendedPass1ExcerptMaxChars_boundsCjkPromptsSafely() {
        val zhMax = TranslationPrompts.recommendedPass1ExcerptMaxChars(SourceLanguage.ZH)
        val enMax = TranslationPrompts.recommendedPass1ExcerptMaxChars(SourceLanguage.EN)
        assertTrue(zhMax <= 2000)
        assertTrue(zhMax < enMax)

        val longZhChapter = "修仙者在苍茫山脉中发现了一座古老的遗迹，里面封印着上古剑魂。".repeat(250)
        val prompt = TranslationPrompts.buildPass1TerminologyPrompt(
            sourceLang = SourceLanguage.ZH,
            chapterExcerpt = longZhChapter,
            existingEntries = emptyList()
        )
        assertTrue("Pass 1 CJK prompt should stay well within 4096-token budget (len=${prompt.length})", prompt.length < 3200)
    }

    @Test
    fun validateTranslatedTitle_acceptsCleanFrenchAndRejectsCjkLeakOrHallucination() {
        val ok = TranslationPrompts.validateTranslatedTitle(
            originalTitle = "第12章 筑基突破",
            rawTranslatedTitle = "« Chapitre 12 : Percée du Stade de Fondation »",
            sourceLang = SourceLanguage.ZH
        )
        assertTrue(ok.isReliable)
        assertEquals("Chapitre 12 : Percée du Stade de Fondation", ok.text)

        val cjkLeak = TranslationPrompts.validateTranslatedTitle(
            originalTitle = "第12章 筑基突破",
            rawTranslatedTitle = "Chapitre 12 筑基突破成功",
            sourceLang = SourceLanguage.ZH
        )
        assertFalse(cjkLeak.isReliable)

        val oversized = TranslationPrompts.validateTranslatedTitle(
            originalTitle = "Chapter 1",
            rawTranslatedTitle = "Chapitre 1 : " + "très long texte halluciné ".repeat(15),
            sourceLang = SourceLanguage.EN
        )
        assertFalse(oversized.isReliable)
        assertEquals("Chapter 1", oversized.text)
    }

    @Test
    fun pass3_withUnreliableDraft_omitsBrokenDraftInPromptAndPrefersCleanerPass3() {
        val brokenDraft = "Il a percé 他终于突破到了筑基期体内的灵气沸腾不已周围的空气都开始剧烈震动起来。"
        val prompt = TranslationPrompts.buildPass3PolishPrompt(
            sourceLang = SourceLanguage.ZH,
            sourceBlock = "他终于突破到了筑基期，体内的灵气沸腾不已，周围的空气都开始剧烈震动起来。",
            pass2FrenchDraft = brokenDraft,
            glossaryEntries = emptyList(),
            draftIsReliable = false
        )
        assertFalse("Broken Pass 2 draft must not be injected when draftIsReliable=false", prompt.contains("Brouillon français (HY-MT1.5)"))

        val cleanPass3 = "Il atteignit enfin le Stade de Fondation, son qi spirituel bouillonnant tandis que l'air autour de lui vibrait violemment."
        val finalized = TranslationPrompts.validateAndFinalizePass3(
            pass2Draft = brokenDraft,
            pass3Raw = cleanPass3,
            draftIsReliable = false
        )
        assertEquals(cleanPass3, finalized)
    }

    @Test
    fun glossarySelection_prioritizesUserLockedAndLongerCompoundTerms() {
        val entries = (1..25).map { idx ->
            NovelGlossaryEntryEntity(
                novelUrl = "https://example.com/n1",
                sourceTerm = "Term$idx",
                targetTerm = "Terme$idx",
                entryType = NovelGlossaryEntryEntity.TYPE_GLOSSARY,
                isLockedByUser = false
            )
        } + listOf(
            NovelGlossaryEntryEntity(
                novelUrl = "https://example.com/n1",
                sourceTerm = "Grand Celestial Dragon Sword",
                targetTerm = "Grande Épée du Dragon Céleste",
                entryType = NovelGlossaryEntryEntity.TYPE_GLOSSARY,
                isLockedByUser = true
            )
        )
        val sourceBlock = (1..25).joinToString(" ") { "Term$it" } + " Grand Celestial Dragon Sword"
        val prompt = TranslationPrompts.buildPass2HyMtPrompt(
            sourceLang = SourceLanguage.EN,
            sourceBlock = sourceBlock,
            glossaryEntries = entries
        )
        assertTrue(prompt.contains("Translate Grand Celestial Dragon Sword into Grande Épée du Dragon Céleste"))
    }

    @Test
    fun deduplicateConsecutiveSentences_removesDoubledSentenceAndParagraphButPreservesShortExclamations() {
        val doubledSentence =
            "Il serra son épée et fixa l'horizon sombre. Il serra son épée et fixa l'horizon sombre. Soudain, un éclair zébra le ciel."
        assertEquals(
            "Il serra son épée et fixa l'horizon sombre. Soudain, un éclair zébra le ciel.",
            TranslationPrompts.deduplicateConsecutiveSentences(doubledSentence, referenceSource = "He gripped his sword and stared at the dark horizon. Suddenly, lightning split the sky.")
        )

        val doubledParagraph =
            "Le vent glacial balayait la cour du temple.\n\nLe vent glacial balayait la cour du temple.\n\nLin Feng franchit le portail."
        assertEquals(
            "Le vent glacial balayait la cour du temple.\n\nLin Feng franchit le portail.",
            TranslationPrompts.deduplicateConsecutiveSentences(doubledParagraph, referenceSource = "The icy wind swept across the temple courtyard.\n\nLin Feng crossed the gate.")
        )

        val shortExclamation = "— Non ! Non ! Recule tout de suite !"
        assertEquals(
            shortExclamation,
            TranslationPrompts.deduplicateConsecutiveSentences(shortExclamation, referenceSource = "\"No! No! Step back immediately!\"")
        )

        // Répétition volontaire présente dans la source : préservée intacte
        val intentionalRepeat = "Le tambour résonna dans la nuit. Le tambour résonna dans la nuit."
        assertEquals(
            intentionalRepeat,
            TranslationPrompts.deduplicateConsecutiveSentences(
                intentionalRepeat,
                referenceSource = "The drum echoed in the night. The drum echoed in the night."
            )
        )
    }

    @Test
    fun stripContextOverlap_andJoinChunks_removeEchoedParagraphOrLeadingSentence() {
        val chunk1 = "Il ouvrit lentement la lourde porte en bois.\n\nLe couloir plongé dans la pénombre semblait interminable."
        val chunk2WithEchoPara = "Le couloir plongé dans la pénombre semblait interminable.\n\nUn bruit sourd résonna derrière lui."
        assertEquals(
            "Un bruit sourd résonna derrière lui.",
            TranslationPrompts.stripContextOverlap(chunk1, chunk2WithEchoPara)
        )

        val chunk2WithEchoSentence = "Le couloir plongé dans la pénombre semblait interminable. Un bruit sourd résonna derrière lui."
        assertEquals(
            "Un bruit sourd résonna derrière lui.",
            TranslationPrompts.stripContextOverlap(chunk1, chunk2WithEchoSentence)
        )

        val joined = TranslationPrompts.joinChunksWithoutOverlap(listOf(chunk1, chunk2WithEchoPara))
        assertEquals(
            "Il ouvrit lentement la lourde porte en bois.\n\nLe couloir plongé dans la pénombre semblait interminable.\n\nUn bruit sourd résonna derrière lui.",
            joined
        )
    }

    @Test
    fun validatePass2AndPass3_stripDoubledSentenceAndContextEcho() {
        val prevCtx = "Le vieil homme hocha lentement la tête."
        val pass2 = TranslationPrompts.validatePass2Translation(
            sourceBlock = "He drew his blade and stepped forward into the mist.",
            rawTranslated = "Le vieil homme hocha lentement la tête.\n\nIl dégaina sa lame et avança dans la brume. Il dégaina sa lame et avança dans la brume.",
            sourceLang = SourceLanguage.EN,
            previousFrenchContext = prevCtx
        )
        assertTrue(pass2.isReliable)
        assertEquals("Il dégaina sa lame et avança dans la brume.", pass2.text)

        val pass3 = TranslationPrompts.validateAndFinalizePass3(
            pass2Draft = "Il dégaina sa lame et avança dans la brume.",
            pass3Raw = "Il dégaina sa lame d'un geste vif et s'enfonça dans la brume. Il dégaina sa lame d'un geste vif et s'enfonça dans la brume.",
            sourceBlock = "He drew his blade and stepped forward into the mist.",
            previousFrenchContext = prevCtx
        )
        assertEquals("Il dégaina sa lame d'un geste vif et s'enfonça dans la brume.", pass3)
    }
}

