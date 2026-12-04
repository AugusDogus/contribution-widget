package dev.augie.contributions

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class HistoryTest {
    private val today = LocalDate.of(2026, 12, 4)

    /** Counts ending today: the last element is today. */
    private fun history(vararg counts: Int) =
        History(counts.reversed().mapIndexed { daysAgo, count -> Day(today.minusDays(daysAgo.toLong()), count) })

    @Test
    fun `contributing today extends the streak through today`() {
        assertEquals(
            Progress(streak = 3, today = Today.Contributed(5), streakStartsBeforeHistory = false),
            history(0, 2, 1, 5).progress(today),
        )
    }

    @Test
    fun `nothing yet today keeps yesterday's streak alive`() {
        assertEquals(
            Progress(streak = 2, today = Today.Pending, streakStartsBeforeHistory = false),
            history(0, 2, 1, 0).progress(today),
        )
    }

    @Test
    fun `a missed yesterday breaks the streak`() {
        assertEquals(
            Progress(streak = 0, today = Today.Pending, streakStartsBeforeHistory = false),
            history(3, 0, 0).progress(today),
        )
    }

    @Test
    fun `a streak reaching the earliest known day needs older history`() {
        assertEquals(
            Progress(streak = 3, today = Today.Contributed(1), streakStartsBeforeHistory = true),
            history(4, 2, 1).progress(today),
        )
    }

    @Test
    fun `today missing from history counts as pending`() {
        val yesterdayOnly = History(listOf(Day(today.minusDays(2), 0), Day(today.minusDays(1), 3)))
        assertEquals(
            Progress(streak = 1, today = Today.Pending, streakStartsBeforeHistory = false),
            yesterdayOnly.progress(today),
        )
    }

    @Test
    fun `merge prefers newer counts`() {
        val merged = history(1, 1).merge(listOf(Day(today, 9)))
        assertEquals(9, merged.count(today))
    }
}
