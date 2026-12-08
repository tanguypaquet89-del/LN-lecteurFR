package com.nahrahviing.lecteurnovel

import com.nahrahviing.lecteurnovel.data.backup.BackupManager
import com.nahrahviing.lecteurnovel.data.local.DailyReadingEntity
import com.nahrahviing.lecteurnovel.data.util.ReadingStatsCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class BackupAndStatsTest {

    @Test
    fun parseAndValidateBackupJson_acceptsValidBackupV2() {
        val validJson = """
            {
              "version": 2,
              "appName": "LN lecteurFR",
              "exportedAtTimestamp": 1730000000000,
              "exportedAtFormatted": "2025-10-27 12:00:00",
              "totalNovelsCount": 1,
              "novels": [
                {
                  "originalUrl": "https://example.com/novel-1",
                  "title": "Chroniques de l'Aube",
                  "author": "Auteur Test",
                  "totalChapters": 42
                }
              ],
              "bookmarks": [
                {
                  "novelUrl": "https://example.com/novel-1",
                  "chapterIndex": 3,
                  "chapterTitle": "Chapitre 4",
                  "snippet": "Extrait marquant",
                  "scrollPosition": 12
                }
              ],
              "readingStats": [
                {
                  "novelUrl": "https://example.com/novel-1",
                  "totalReadingTimeMinutes": 95,
                  "chaptersCompleted": 10,
                  "maxChapterReached": 9
                }
              ],
              "dailyReading": [
                {
                  "dateIso": "2025-10-27",
                  "minutesRead": 30,
                  "chaptersRead": 3
                }
              ]
            }
        """.trimIndent()

        val result = BackupManager.parseAndValidateBackupJson(validJson)

        assertTrue(result.isValid)
        assertNotNull(result.backup)
        assertEquals(1, result.novelsCount)
        assertEquals(1, result.bookmarksCount)
        assertEquals(1, result.readingStatsCount)
        assertEquals("2025-10-27 12:00:00", result.exportedDateFormatted)
        assertEquals(1, result.backup!!.dailyReading.size)
    }

    @Test
    fun parseAndValidateBackupJson_rejectsEmptyAndMalformedPayloads() {
        val emptyResult = BackupManager.parseAndValidateBackupJson("{}")
        assertFalse(emptyResult.isValid)

        val malformedResult = BackupManager.parseAndValidateBackupJson("{not valid json")
        assertFalse(malformedResult.isValid)
    }

    @Test
    fun buildLast7DaysActivity_normalizesBarsAndOrdersChronologically() {
        val nowMs = fixedDateMillis(2025, Calendar.MAY, 10)
        val entries = listOf(
            DailyReadingEntity(dateIso = "2025-05-08", minutesRead = 20, chaptersRead = 1),
            DailyReadingEntity(dateIso = "2025-05-10", minutesRead = 40, chaptersRead = 3)
        )

        val bars = ReadingStatsCalculator.buildLast7DaysActivity(entries, nowMs)

        assertEquals(7, bars.size)
        assertEquals("2025-05-04", bars.first().dateIso)
        assertEquals("2025-05-10", bars.last().dateIso)
        assertEquals(0f, bars[0].normalizedRatio, 0.001f)
        assertEquals(0.5f, bars[4].normalizedRatio, 0.001f)
        assertEquals(1.0f, bars[6].normalizedRatio, 0.001f)
    }

    @Test
    fun calculateCurrentStreakDays_handlesActiveYesterdayBrokenAndEmptyStreaks() {
        val nowMs = fixedDateMillis(2025, Calendar.MAY, 10)

        assertEquals(0, ReadingStatsCalculator.calculateCurrentStreakDays(emptyList(), nowMs))

        val streakIncludingToday = listOf(
            DailyReadingEntity("2025-05-10", minutesRead = 15, chaptersRead = 1),
            DailyReadingEntity("2025-05-09", minutesRead = 10, chaptersRead = 1),
            DailyReadingEntity("2025-05-08", minutesRead = 5, chaptersRead = 0)
        )
        assertEquals(3, ReadingStatsCalculator.calculateCurrentStreakDays(streakIncludingToday, nowMs))

        val streakActiveViaYesterday = listOf(
            DailyReadingEntity("2025-05-09", minutesRead = 12, chaptersRead = 1),
            DailyReadingEntity("2025-05-08", minutesRead = 8, chaptersRead = 1)
        )
        assertEquals(2, ReadingStatsCalculator.calculateCurrentStreakDays(streakActiveViaYesterday, nowMs))

        val brokenStreak = listOf(
            DailyReadingEntity("2025-05-10", minutesRead = 10, chaptersRead = 1),
            DailyReadingEntity("2025-05-08", minutesRead = 10, chaptersRead = 1)
        )
        assertEquals(1, ReadingStatsCalculator.calculateCurrentStreakDays(brokenStreak, nowMs))

        val expiredStreak = listOf(
            DailyReadingEntity("2025-05-07", minutesRead = 30, chaptersRead = 2)
        )
        assertEquals(0, ReadingStatsCalculator.calculateCurrentStreakDays(expiredStreak, nowMs))
    }

    private fun fixedDateMillis(year: Int, month: Int, day: Int): Long {
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
}
