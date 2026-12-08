package com.nahrahviing.lecteurnovel.data.translation

import com.nahrahviing.lecteurnovel.data.backup.BackupManager
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalModelCatalogTest {

    @Test
    fun `resolveBestGgufEntry selects Q4_K_M and extracts LFS sha256 and size`() {
        val sha = "a".repeat(64)
        val treeJson = """
            [
              {"type":"file","path":"README.md","size":1024},
              {"type":"file","path":"LFM2.5-2.6B-mmproj-F16.gguf","size":500000000},
              {"type":"file","path":"LFM2.5-2.6B-Q8_0.gguf","size":2800000000},
              {
                "type":"file",
                "path":"LFM2.5-2.6B-Q4_K_M.gguf",
                "size":1680000000,
                "lfs":{"oid":"$sha","size":1681234567}
              }
            ]
        """.trimIndent()

        val info = LocalModelCatalog.resolveBestGgufEntry(LocalModelCatalog.lfmSpec, treeJson)
        assertNotNull(info)
        assertEquals("LFM2.5-2.6B-Q4_K_M.gguf", info!!.filePath)
        assertEquals(1681234567L, info.sizeBytes)
        assertEquals(sha, info.sha256)
        assertEquals(
            "https://huggingface.co/LiquidAI/LFM2.5-2.6B-GGUF/resolve/main/LFM2.5-2.6B-Q4_K_M.gguf?download=true",
            info.downloadUrl
        )
    }

    @Test
    fun `resolveBestGgufEntry falls back cleanly when preferred quantization is absent`() {
        val treeJson = """
            [
              {"type":"file","path":"hy-mt1.5-1.8b-q6_k.gguf","size":1450000000},
              {"type":"file","path":"hy-mt1.5-1.8b-q4_0.gguf","size":1050000000}
            ]
        """.trimIndent()

        val info = LocalModelCatalog.resolveBestGgufEntry(LocalModelCatalog.hyMtSpec, treeJson)
        assertNotNull(info)
        assertEquals("hy-mt1.5-1.8b-q4_0.gguf", info!!.filePath)
        assertTrue(info.downloadUrl.startsWith("https://huggingface.co/tencent/HY-MT1.5-1.8B-GGUF/resolve/main/"))
    }

    @Test
    fun `resolveBestGgufEntry returns null on invalid json or no gguf`() {
        assertNull(LocalModelCatalog.resolveBestGgufEntry(LocalModelCatalog.hyMtSpec, "not-json"))
        assertNull(
            LocalModelCatalog.resolveBestGgufEntry(
                LocalModelCatalog.hyMtSpec,
                """[{"type":"file","path":"README.md","size":100}]"""
            )
        )
    }

    @Test
    fun `LanguageDetector identifies Chinese, Japanese, Korean, and English accurately`() {
        assertEquals(
            SourceLanguage.ZH,
            LanguageDetector.detectSourceLanguage("天地灵气汇聚于丹田之中，混元珠微微震动，少年睁开了双眼。")
        )
        assertEquals(
            SourceLanguage.JA,
            LanguageDetector.detectSourceLanguage("異世界に転生した少年は、静かな森の中で目を覚ました。魔法の力が体に満ちている。")
        )
        assertEquals(
            SourceLanguage.KO,
            LanguageDetector.detectSourceLanguage("던전의 문이 열리자 차가운 마력이 쏟아져 나왔다. 헌터들은 무기를 꺼내 들었다.")
        )
        assertEquals(
            SourceLanguage.EN,
            LanguageDetector.detectSourceLanguage("The young cultivator opened his eyes and felt the ancient aura surging through his meridians.")
        )
    }

    @Test
    fun `SavedNovelEntity AI URL helpers are idempotent and reversible`() {
        val original = "https://example.com/novel/immortal-path"
        val aiUrl = SavedNovelEntity.buildAiTranslatedUrl(original)
        assertEquals("ai_fr://example.com/novel/immortal-path".replace("://", "::https://"), aiUrl)
        assertEquals(aiUrl, SavedNovelEntity.buildAiTranslatedUrl(aiUrl))
        assertEquals(original, SavedNovelEntity.extractSourceUrl(aiUrl))
    }

    @Test
    fun `buildUniqueNovelFolderSlug avoids collisions for same title on different sites`() {
        val slugA = LocalModelStorage.buildUniqueNovelFolderSlug("Martial_God", "ai_fr::https://site-a.com/martial-god")
        val slugB = LocalModelStorage.buildUniqueNovelFolderSlug("Martial_God", "ai_fr::https://site-b.com/martial-god")
        assertEquals(slugA, LocalModelStorage.buildUniqueNovelFolderSlug("Martial_God", "ai_fr::https://site-a.com/martial-god"))
        assertNotEquals(slugA, slugB)
        assertTrue(slugA.startsWith("Martial_God_"))
    }

    @Test
    fun `isValidGgufFile rejects missing or tiny or non-gguf files`() {
        val tempFile = File.createTempFile("fake_model_", ".gguf")
        try {
            tempFile.writeText("<html>404 Not Found</html>")
            assertFalse(LocalModelStorage.isValidGgufFile(tempFile))
            assertFalse(LocalModelStorage.isValidGgufFile(File(tempFile.parentFile, "does_not_exist.gguf")))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `resolveBestGgufEntry excludes split shards, imatrix, and extreme low-bit fallbacks`() {
        val treeJson = """
            [
              {"type":"file","path":"model-00001-of-00002.gguf","size":900000000},
              {"type":"file","path":"model-imatrix.gguf","size":50000000},
              {"type":"file","path":"model-IQ1_M.gguf","size":600000000},
              {"type":"file","path":"model-Q2_K.gguf","size":750000000},
              {"type":"file","path":"model-Q3_K_M.gguf","size":1100000000}
            ]
        """.trimIndent()

        val info = LocalModelCatalog.resolveBestGgufEntry(LocalModelCatalog.lfmSpec, treeJson)
        assertNotNull(info)
        assertEquals("model-Q3_K_M.gguf", info!!.filePath)
    }

    @Test
    fun `LlmSamplingParams presets match HY-MT and LFM2_5 recommendations`() {
        assertEquals(0.7f, LlmSamplingParams.HY_MT_TRANSLATION.temperature)
        assertEquals(0.6f, LlmSamplingParams.HY_MT_TRANSLATION.topP)
        assertEquals(20, LlmSamplingParams.HY_MT_TRANSLATION.topK)

        assertEquals(0.1f, LlmSamplingParams.LFM_STRUCTURED_POLISH.temperature)
        assertEquals(0.85f, LlmSamplingParams.LFM_STRUCTURED_POLISH.topP)
        assertEquals(50, LlmSamplingParams.LFM_STRUCTURED_POLISH.topK)
    }

    @Test
    fun `BackupManager parses v3 backup with AI chapter content and glossary entries`() {
        val json = """
            {
              "version": 3,
              "exportedAtFormatted": "2026-11-30 12:00:00",
              "novels": [
                {
                  "originalUrl": "ai_fr::https://example.com/n1",
                  "title": "Mon Roman",
                  "author": "Auteur",
                  "isAiTranslated": true,
                  "sourceNovelUrl": "https://example.com/n1",
                  "sourceLanguage": "ZH",
                  "chapters": [
                    {
                      "chapterIndex": 0,
                      "title": "Chapitre 1",
                      "url": "https://example.com/n1/c1",
                      "isDownloaded": true,
                      "content": "Texte traduit en français sauvegardé."
                    }
                  ]
                }
              ],
              "glossaryEntries": [
                {
                  "novelUrl": "https://example.com/n1",
                  "sourceTerm": "筑基期",
                  "targetTerm": "Stade de Fondation",
                  "entryType": "GLOSSARY",
                  "isLockedByUser": true
                }
              ]
            }
        """.trimIndent()

        val result = BackupManager.parseAndValidateBackupJson(json)
        assertTrue(result.isValid)
        val backup = result.backup!!
        assertEquals(1, backup.novels.size)
        assertEquals("Texte traduit en français sauvegardé.", backup.novels.first().chapters.first().content)
        assertEquals(1, backup.glossaryEntries.size)
        assertEquals("Stade de Fondation", backup.glossaryEntries.first().targetTerm)
        assertTrue(backup.glossaryEntries.first().isLockedByUser)
    }
}
