package com.nahrahviing.lecteurnovel.data.util

import com.nahrahviing.lecteurnovel.data.local.DailyReadingEntity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class DailyActivityBar(
    val dateIso: String,
    val dayLabel: String,
    val minutesRead: Long,
    val chaptersRead: Int,
    val normalizedRatio: Float
)

/**
 * Calcule l'activité réelle sur les 7 derniers jours et la série de jours consécutifs (streak).
 */
object ReadingStatsCalculator {

    private val isoFormat: SimpleDateFormat
        get() = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private val frenchDayLabels = mapOf(
        Calendar.MONDAY to "Lun",
        Calendar.TUESDAY to "Mar",
        Calendar.WEDNESDAY to "Mer",
        Calendar.THURSDAY to "Jeu",
        Calendar.FRIDAY to "Ven",
        Calendar.SATURDAY to "Sam",
        Calendar.SUNDAY to "Dim"
    )

    fun formatDateIso(timestampMs: Long = System.currentTimeMillis()): String {
        return isoFormat.format(Date(timestampMs))
    }

    fun buildLast7DaysActivity(
        entries: List<DailyReadingEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): List<DailyActivityBar> {
        val byDate = entries.associateBy { it.dateIso }
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }

        val rawDays = (6 downTo 0).map { daysAgo ->
            val dayCal = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -daysAgo) }
            val iso = isoFormat.format(dayCal.time)
            val label = frenchDayLabels[dayCal.get(Calendar.DAY_OF_WEEK)] ?: "?"
            val entry = byDate[iso]
            Triple(iso, label, entry)
        }

        val maxMinutes = rawDays.maxOfOrNull { it.third?.minutesRead ?: 0L } ?: 0L
        val maxChapters = rawDays.maxOfOrNull { it.third?.chaptersRead ?: 0 } ?: 0

        return rawDays.map { (iso, label, entry) ->
            val minutes = entry?.minutesRead ?: 0L
            val chapters = entry?.chaptersRead ?: 0
            val ratio = when {
                maxMinutes > 0L -> (minutes.toFloat() / maxMinutes.toFloat()).coerceIn(0f, 1f)
                maxChapters > 0 -> (chapters.toFloat() / maxChapters.toFloat()).coerceIn(0f, 1f)
                else -> 0f
            }
            DailyActivityBar(
                dateIso = iso,
                dayLabel = label,
                minutesRead = minutes,
                chaptersRead = chapters,
                normalizedRatio = ratio
            )
        }
    }

    /**
     * Calcule la série actuelle de jours consécutifs de lecture (en partant d'aujourd'hui ou d'hier si pas encore lu aujourd'hui).
     */
    fun calculateCurrentStreakDays(
        entries: List<DailyReadingEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val activeDates = entries
            .filter { it.minutesRead > 0L || it.chaptersRead > 0 }
            .map { it.dateIso }
            .toSet()

        if (activeDates.isEmpty()) return 0

        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val todayIso = isoFormat.format(cal.time)

        // Si l'utilisateur n'a pas encore lu aujourd'hui, démarrer la vérification depuis hier
        if (todayIso !in activeDates) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }

        var streak = 0
        while (true) {
            val iso = isoFormat.format(cal.time)
            if (iso in activeDates) {
                streak++
                cal.add(Calendar.DAY_OF_YEAR, -1)
            } else {
                break
            }
        }
        return streak
    }
}
