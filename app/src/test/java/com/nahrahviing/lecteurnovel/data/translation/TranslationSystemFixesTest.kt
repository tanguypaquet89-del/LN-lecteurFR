package com.nahrahviing.lecteurnovel.data.translation

import com.nahrahviing.lecteurnovel.data.backup.BackupManager
import com.nahrahviing.lecteurnovel.data.backup.BackupPreferences
import com.nahrahviing.lecteurnovel.data.local.SavedNovelEntity
import com.nahrahviing.lecteurnovel.data.repository.NovelRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class TranslationSystemFixesTest {

    @Test
    fun buildOfflineChapterFileName_doesNotCollideBetweenIndexZeroAndOne() {
        val file0 = NovelRepository.buildOfflineChapterFileName(0)
        val file1 = NovelRepository.buildOfflineChapterFileName(1)
        val fileNeg = NovelRepository.buildOfflineChapterFileName(-5)

        assertEquals("chapter_0000.txt", file0)
        assertEquals("chapter_0001.txt", file1)
        assertEquals("chapter_0000.txt", fileNeg)
        assertNotEquals(file0, file1)
    }

    @Test
    fun extractSourceUrl_unwrapsNestedPolishAndTranslatePrefixes() {
        val root = "https://example.com/novel/cultivation-king"
        val aiTranslated = SavedNovelEntity.buildAiTranslatedUrl(root)
        val aiPolishedOfTranslated = SavedNovelEntity.buildAiPolishedUrl(aiTranslated)

        assertEquals("ai_polish::ai_fr::$root", aiPolishedOfTranslated)
        assertEquals(root, SavedNovelEntity.extractSourceUrl(aiTranslated))
        assertEquals(root, SavedNovelEntity.extractSourceUrl(aiPolishedOfTranslated))
    }

    @Test
    fun parseAndValidateBackupStream_preservesAiPreferencesAndCanonicalGlossaryData() {
        val payload = """
            {
              "version": 3,
              "exportedAtFormatted": "2026-12-07 10:00:00",
              "novels": [
                {
                  "originalUrl": "ai_polish::ai_fr::https://example.com/n1",
                  "title": "Roman Lissé",
                  "author": "Auteur",
                  "isAiPolished": true,
                  "sourceNovelUrl": "ai_fr::https://example.com/n1",
                  "chapters": [
                    {
                      "chapterIndex": 0,
                      "title": "Prologue",
                      "url": "https://example.com/n1/c0",
                      "isDownloaded": true,
                      "content": "Texte lissé du prologue."
                    },
                    {
                      "chapterIndex": 1,
                      "title": "Chapitre 1",
                      "url": "https://example.com/n1/c1",
                      "isDownloaded": true,
                      "content": "Texte lissé du chapitre 1."
                    }
                  ]
                }
              ],
              "glossaryEntries": [
                {
                  "novelUrl": "ai_polish::ai_fr::https://example.com/n1",
                  "sourceTerm": "Dao",
                  "targetTerm": "Dao",
                  "entryType": "DO_NOT_TRANSLATE",
                  "isLockedByUser": true
                }
              ],
              "preferences": {
                "wifiOnlyModelDownload": false,
                "aiMemoryPolicy": "KEEP_LOADED"
              }
            }
        """.trimIndent()

        val result = BackupManager.parseAndValidateBackupStream(
            ByteArrayInputStream(payload.toByteArray(Charsets.UTF_8))
        )
        assertTrue(result.isValid)
        val backup = result.backup!!
        assertEquals(2, backup.novels.first().chapters.size)
        val prefs = backup.preferences!!
        assertEquals(false, prefs.wifiOnlyModelDownload)
        assertEquals("KEEP_LOADED", prefs.aiMemoryPolicy)
        assertEquals("https://example.com/n1", SavedNovelEntity.extractSourceUrl(backup.glossaryEntries.first().novelUrl))
    }

    @Test
    fun backupPreferences_defaultsMatchSafeOfflineSettings() {
        val defaults = BackupPreferences()
        assertTrue(defaults.wifiOnlyModelDownload)
        assertEquals("AUTO", defaults.aiMemoryPolicy)
    }
}
