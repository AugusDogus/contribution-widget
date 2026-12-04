package dev.augie.contributions

import java.time.LocalDate

/**
 * Every known day, keyed by date. Days are local calendar dates as GitHub
 * buckets them: a commit lands on the date of its own timestamp's offset, so
 * a commit at 11pm on a laptop set to Central time counts for that evening.
 */
class History(days: Iterable<Day>) {
    private val counts: Map<LocalDate, Int> = days.associate { it.date to it.count }

    val earliest: LocalDate? = counts.keys.minOrNull()

    fun count(date: LocalDate): Int? = counts[date]

    fun days(): List<Day> = counts.entries.map { Day(it.key, it.value) }.sortedBy { it.date }

    fun merge(newer: Iterable<Day>): History = History(days() + newer)

    /**
     * Where today stands. A streak that ran through yesterday stays alive until
     * today ends, so a day without contributions yet is [Today.Pending], not a
     * broken streak.
     */
    fun progress(today: LocalDate): Progress {
        val todayCount = count(today) ?: 0
        var day = if (todayCount > 0) today else today.minusDays(1)
        var streak = 0
        while ((count(day) ?: 0) > 0) {
            streak++
            day = day.minusDays(1)
        }
        // `day` is the first zero (or unknown) day before the streak.
        val reachesUnknown = count(day) == null
        return Progress(
            streak = streak,
            today = if (todayCount > 0) Today.Contributed(todayCount) else Today.Pending,
            streakStartsBeforeHistory = streak > 0 && reachesUnknown,
        )
    }
}

sealed interface Today {
    data class Contributed(val count: Int) : Today
    data object Pending : Today
}

data class Progress(
    val streak: Int,
    val today: Today,
    /** The streak runs past the earliest fetched day, so older years are needed to finish counting it. */
    val streakStartsBeforeHistory: Boolean,
)
