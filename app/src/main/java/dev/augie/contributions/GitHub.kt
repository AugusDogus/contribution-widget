package dev.augie.contributions

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

sealed interface FetchResult {
    data class Fetched(val days: List<Day>) : FetchResult
    data class UserNotFound(val login: GitHubLogin) : FetchResult
    data class Failed(val reason: String) : FetchResult
}

/** Reads the public contribution calendar. No token: the same page anyone sees on the profile. */
object GitHub {
    /** GitHub has no contributions before it launched. */
    const val FIRST_YEAR = 2008

    /** One calendar year, Jan 1 to Dec 31. Days after today come back as zeros. */
    fun year(login: GitHubLogin, year: Int): FetchResult {
        val url = URL("https://github.com/users/${login.value}/contributions?from=$year-01-01&to=$year-12-31")
        val connection = try {
            url.openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return FetchResult.Failed("Couldn't open $url: ${e.message}")
        }
        return try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("User-Agent", "contribution-widget")
            connection.setRequestProperty("Accept", "text/html")
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return FetchResult.UserNotFound(login)
            if (status != HttpURLConnection.HTTP_OK) {
                return FetchResult.Failed("GitHub returned HTTP $status for $year's contributions.")
            }
            val html = connection.inputStream.bufferedReader().use { it.readText() }
            when (val parsed = ContributionsHtml.parse(html)) {
                is ParseResult.Parsed -> FetchResult.Fetched(parsed.days)
                is ParseResult.Malformed -> FetchResult.Failed("Couldn't read $year's contributions: ${parsed.reason}")
            }
        } catch (e: IOException) {
            FetchResult.Failed("Couldn't reach GitHub: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            connection.disconnect()
        }
    }
}
