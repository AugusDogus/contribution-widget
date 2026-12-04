package dev.augie.contributions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SyncTest {
    private val today = LocalDate.of(2026, 12, 4)

    /** Every day of the year has [count] contributions, except the days in [zeros]. */
    private fun year(year: Int, count: Int, zeros: Set<LocalDate> = emptySet()): FetchResult.Fetched {
        val start = LocalDate.of(year, 1, 1)
        val days = generateSequence(start) { it.plusDays(1) }.takeWhile { it.year == year }
            .map { Day(it, if (it in zeros) 0 else count) }.toList()
        return FetchResult.Fetched(days)
    }

    @Test
    fun `fetches this year and last when the streak fits`() {
        val fetched = mutableListOf<Int>()
        val result = Sync.refresh(History(emptyList()), today) { y ->
            fetched += y
            year(y, 1, zeros = setOf(LocalDate.of(2026, 6, 1)))
        }
        assertEquals(listOf(2025, 2026), fetched)
        assertTrue(result is SyncResult.Synced)
    }

    @Test
    fun `walks back years until the streak breaks`() {
        val fetched = mutableListOf<Int>()
        val result = Sync.refresh(History(emptyList()), today) { y ->
            fetched += y
            year(y, if (y >= 2024) 1 else 0)
        }
        assertEquals(listOf(2025, 2026, 2024, 2023), fetched)
        val synced = result as SyncResult.Synced
        // Jan 1 2024 through Dec 4 2026, with future 2026 days ignored.
        assertEquals(366 + 365 + 338, synced.history.progress(today).streak)
    }

    @Test
    fun `stops at GitHub's first year`() {
        val result = Sync.refresh(History(emptyList()), today) { y -> year(y, 1) }
        val synced = result as SyncResult.Synced
        assertEquals(GitHub.FIRST_YEAR, synced.history.earliest?.year)
    }

    @Test
    fun `a failed fetch fails the sync`() {
        val result = Sync.refresh(History(emptyList()), today) { FetchResult.Failed("offline") }
        assertEquals(SyncResult.Failed("offline"), result)
    }

    @Test
    fun `an unknown user fails the sync and names them`() {
        val login = (GitHubLogin.parse("nobody-here") as GitHubLogin.Parsed.Valid).login
        val result = Sync.refresh(History(emptyList()), today) { FetchResult.UserNotFound(login) }
        assertEquals(SyncResult.Failed("GitHub has no user named nobody-here."), result)
    }
}
