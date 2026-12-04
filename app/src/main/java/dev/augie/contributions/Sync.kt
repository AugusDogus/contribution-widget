package dev.augie.contributions

import java.time.LocalDate

sealed interface SyncResult {
    data class Synced(val history: History) : SyncResult
    data class Failed(val reason: String) : SyncResult
}

object Sync {
    /**
     * Refetches this year and last (enough for a year-wide graph, and last year
     * can still change on Jan 1 for late commits). Older years are fetched only
     * when the streak runs past what's cached.
     */
    fun refresh(cached: History, today: LocalDate, fetchYear: (Int) -> FetchResult): SyncResult {
        var history = cached
        for (year in listOf(today.year - 1, today.year)) {
            when (val result = fetchYear(year)) {
                is FetchResult.Fetched -> history = history.merge(result.days)
                is FetchResult.UserNotFound -> return SyncResult.Failed(noSuchUser(result.login))
                is FetchResult.Failed -> return SyncResult.Failed(result.reason)
            }
        }
        var year = (history.earliest ?: today).year - 1
        while (history.progress(today).streakStartsBeforeHistory && year >= GitHub.FIRST_YEAR) {
            when (val result = fetchYear(year--)) {
                is FetchResult.Fetched -> history = history.merge(result.days)
                is FetchResult.UserNotFound -> return SyncResult.Failed(noSuchUser(result.login))
                is FetchResult.Failed -> return SyncResult.Failed(result.reason)
            }
        }
        return SyncResult.Synced(history)
    }

    fun noSuchUser(login: GitHubLogin) = "GitHub has no user named ${login.value}."
}
