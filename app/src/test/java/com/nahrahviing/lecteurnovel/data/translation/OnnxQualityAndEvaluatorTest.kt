package com.nahrahviing.lecteurnovel.data.translation

import com.nahrahviing.lecteurnovel.data.local.NovelGlossaryEntryEntity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnnxQualityAndEvaluatorTest {

    @Test
    fun `BertWordPieceTokenizer splits CJK, punctuation, and WordPiece subwords while preserving case`() {
        val vocab = mapOf(
            "[PAD]" to 0,
            "[UNK]" to 100,
            "[CLS]" to 101,
            "[SEP]" to 102,
            "Bonjour" to 200,
            "," to 201,
            "cultiv" to 202,
            "##ateur" to 203,
            "天" to 204,
            "地" to 205
        )
        val tokenizer = BertWordPieceTokenizer(vocab, doLowerCase = false)
        val encoded = tokenizer.encode("Bonjour, cultivateur 天地", maxLength = 32)

        assertArrayEquals(
            longArrayOf(101L, 200L, 201L, 202L, 203L, 204L, 205L, 102L),
            encoded.inputIds
        )
        assertArrayEquals(LongArray(8) { 1L }, encoded.attentionMask)
        assertArrayEquals(LongArray(8) { 0L }, encoded.tokenTypeIds)
    }

    @Test
    fun `BertWordPieceTokenizer truncates cleanly at maxLength keeping CLS and SEP`() {
        val vocab = mapOf(
            "[UNK]" to 100,
            "[CLS]" to 101,
            "[SEP]" to 102,
            "un" to 10,
            "deux" to 11,
            "trois" to 12,
            "quatre" to 13
        )
        val tokenizer = BertWordPieceTokenizer(vocab, doLowerCase = false)
        val encoded = tokenizer.encode("un deux trois quatre", maxLength = 4)

        assertEquals(4, encoded.inputIds.size)
        assertEquals(101L, encoded.inputIds.first())
        assertEquals(102L, encoded.inputIds.last())
        assertArrayEquals(longArrayOf(101L, 10L, 11L, 102L), encoded.inputIds)
    }

    @Test
    fun `UnigramJsonTokenizer parses tokenizer json and applies exact Viterbi with query prefix`() {
        val tokenizerJson = """
            {
              "added_tokens": [
                {"id": 0, "content": "<s>"},
                {"id": 2, "content": "</s>"},
                {"id": 3, "content": "<unk>"}
              ],
              "model": {
                "type": "Unigram",
                "unk_id": 3,
                "vocab": [
                  ["<s>", 0.0],
                  ["<pad>", 0.0],
                  ["</s>", 0.0],
                  ["<unk>", 0.0],
                  ["\u2581query", -2.0],
                  [":", -1.5],
                  ["\u2581épée", -1.2],
                  ["\u2581é", -5.0],
                  ["pée", -5.0],
                  ["\u2581céleste", -1.4]
                ]
              }
            }
        """.trimIndent()

        val tokenizer = UnigramJsonTokenizer.fromTokenizerJsonString(tokenizerJson, textPrefix = "query: ")
        val encoded = tokenizer.encode("épée céleste", maxLength = 32)

        // <s> (0), ▁query (4), : (5), ▁épée (6), ▁céleste (9), </s> (2)
        assertArrayEquals(longArrayOf(0L, 4L, 5L, 6L, 9L, 2L), encoded.inputIds)
        assertArrayEquals(LongArray(6) { 1L }, encoded.attentionMask)
    }

    @Test
    fun `OnnxSemanticScorer cosineSimilarity and calibration behave as expected`() {
        val identical = OnnxSemanticScorer.cosineSimilarity(floatArrayOf(1f, 0f, 0f), floatArrayOf(1f, 0f, 0f))
        val orthogonal = OnnxSemanticScorer.cosineSimilarity(floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f))
        assertEquals(1f, identical, 0.0001f)
        assertEquals(0f, orthogonal, 0.0001f)

        assertEquals(100, OnnxSemanticScorer.calibrateCosineToScore(LocalModelId.QUALITY_LABSE_MAX, 0.90f))
        assertEquals(0, OnnxSemanticScorer.calibrateCosineToScore(LocalModelId.QUALITY_LABSE_MAX, 0.35f))
        val midLabse = OnnxSemanticScorer.calibrateCosineToScore(LocalModelId.QUALITY_LABSE_MAX, 0.65f)
        assertTrue("Expected mid LaBSE score around 50, got $midLabse", midLabse in 45..55)

        assertEquals(100, OnnxSemanticScorer.calibrateCosineToScore(LocalModelId.QUALITY_E5_LITE, 0.95f))
        assertEquals(0, OnnxSemanticScorer.calibrateCosineToScore(LocalModelId.QUALITY_E5_LITE, 0.60f))
    }

    @Test
    fun `LocalModelCatalog resolves ONNX quantized model and companion tokenizer URLs`() {
        val treeJson = """
            [
              {"type":"file","path":"onnx/model.onnx","size":1880000000},
              {"type":"file","path":"onnx/model_quantized.onnx","size":475000000,"lfs":{"oid":"${"b".repeat(64)}","size":475123456}}
            ]
        """.trimIndent()

        val resolved = LocalModelCatalog.resolveBestModelEntry(LocalModelCatalog.labseMaxSpec, treeJson)
        assertNotNull(resolved)
        assertEquals("onnx/model_quantized.onnx", resolved!!.filePath)
        assertEquals(475123456L, resolved.sizeBytes)
        assertEquals(
            "https://huggingface.co/Xenova/LaBSE/resolve/main/onnx/model_quantized.onnx?download=true",
            resolved.downloadUrl
        )
        assertEquals(
            "https://huggingface.co/api/models/Xenova/LaBSE/tree/main/onnx",
            LocalModelCatalog.labseMaxSpec.treeApiUrl
        )
        assertEquals(
            "https://huggingface.co/Xenova/LaBSE/resolve/main/vocab.txt?download=true",
            LocalModelCatalog.labseMaxSpec.buildResolveUrl(LocalModelCatalog.labseMaxSpec.companionTokenizerFilePath!!)
        )
        assertEquals(2, LocalModelCatalog.coreTranslationSpecs.size)
        assertEquals(2, LocalModelCatalog.qualitySpecs.size)
        assertEquals(4, LocalModelCatalog.allSpecs.size)
    }

    @Test
    fun `TranslationQualityEvaluator scores clean translation high and flags CJK leak or glossary miss`() {
        val glossary = listOf(
            NovelGlossaryEntryEntity(
                novelUrl = "https://example.com/n1",
                sourceTerm = "筑基期",
                targetTerm = "Stade de Fondation",
                entryType = NovelGlossaryEntryEntity.TYPE_GLOSSARY,
                isLockedByUser = true
            )
        )
        val source = "少年突破到了筑基期，体内的灵气如江河般奔涌不息。\n\n他缓缓睁开双眼，露出一抹淡然的笑意。"
        val cleanFrench = "Le jeune homme venait de franchir le Stade de Fondation, et l'énergie spirituelle déferlait en lui comme un fleuve impétueux.\n\nIl ouvrit lentement les yeux et esquissa un sourire serein."

        val cleanReport = TranslationQualityEvaluator.evaluateDeterministic(
            sourceBlock = source,
            frenchBlock = cleanFrench,
            sourceLang = SourceLanguage.ZH,
            glossaryEntries = glossary
        )
        assertTrue("Clean translation should score >= 95, got ${cleanReport.totalScore}", cleanReport.totalScore >= 95)
        assertFalse(cleanReport.needsRepair)

        val brokenFrench = "Le jeune homme a percé 少年突破到了筑基期体内的灵气 sans aucune explication."
        val brokenReport = TranslationQualityEvaluator.evaluateDeterministic(
            sourceBlock = source,
            frenchBlock = brokenFrench,
            sourceLang = SourceLanguage.ZH,
            glossaryEntries = glossary
        )
        assertTrue("Broken translation must need repair (score=${brokenReport.totalScore})", brokenReport.needsRepair)
        assertTrue(brokenReport.issues.any { it.startsWith("CRITIQUE:") })
        assertTrue(brokenReport.issues.any { it.contains("Glossaire") })

        val prompt = TranslationQualityEvaluator.buildTargetedRepairPrompt(
            sourceLang = SourceLanguage.ZH,
            sourceBlock = source,
            currentFrenchBlock = brokenFrench,
            issues = brokenReport.issues,
            glossaryEntries = glossary
        )
        assertTrue(prompt.contains("Stade de Fondation"))
        assertTrue(prompt.contains("Défauts détectés"))
    }

    @Test
    fun `combineScores blends semantic and deterministic scores and summarizes chapter`() {
        val det = ChunkQualityReport(totalScore = 96, deterministicScore = 96)
        val goodSem = SemanticSimilarityResult(
            modelId = LocalModelId.QUALITY_LABSE_MAX,
            cosineSimilarity = 0.84f,
            scoreOutOf100 = 91
        )
        val combinedGood = TranslationQualityEvaluator.combineScores(det, goodSem)
        assertEquals("LaBSE", combinedGood.semanticModelName)
        assertTrue(combinedGood.totalScore in 90..95)
        assertFalse(combinedGood.needsRepair)

        val badSem = SemanticSimilarityResult(
            modelId = LocalModelId.QUALITY_LABSE_MAX,
            cosineSimilarity = 0.50f,
            scoreOutOf100 = 40
        )
        val combinedBad = TranslationQualityEvaluator.combineScores(det, badSem)
        assertTrue("Low semantic score must trigger repair, got ${combinedBad.totalScore}", combinedBad.needsRepair)
        assertTrue(combinedBad.totalScore <= 52)

        val summary = TranslationQualityEvaluator.summarizeChapter(listOf(combinedGood), repairedCount = 1)
        assertTrue(summary.summary.contains("LaBSE"))
        assertTrue(summary.summary.contains("1 bloc(s) corrigé(s)"))
    }
}
