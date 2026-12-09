package dev.augie.contributions

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate

sealed interface SyncStatus {
    data object Never : SyncStatus
    data class Synced(val at: Instant) : SyncStatus
    /** The last attempt failed; [lastSuccess] says how old the cached days are, if any. */
    data class Failed(val reason: String, val lastSuccess: Instant?) : SyncStatus
}

/** The last fetched days, kept as `yyyy-mm-dd<TAB>count` lines so the widget renders offline. */
class Store(context: Context) {
    private val file = File(context.filesDir, "days.tsv")
    private val prefs = context.getSharedPreferences("sync", Context.MODE_PRIVATE)

    /**
     * The cached days, parsed once per version of the file: an animation
     * redraws every strip from them, and re-parsing each time cost a phone
     * tens of milliseconds a strip.
     */
    fun history(): History {
        if (!file.exists()) return History(emptyList())
        val version = file.lastModified() to file.length()
        parsed?.let { (seen, history) -> if (seen == version) return history }
        val days = file.readLines().mapNotNull { line ->
            val (date, count) = line.split('\t').takeIf { it.size == 2 } ?: return@mapNotNull null
            val parsedCount = count.toIntOrNull() ?: return@mapNotNull null
            runCatching { Day(LocalDate.parse(date), parsedCount) }.getOrNull()
        }
        return History(days).also { parsed = version to it }
    }

    /**
     * Writes a private temp file, then atomically swaps it in: a periodic and a
     * tapped refresh can finish together, and readers must never see a partial
     * or missing file.
     */
    fun saveSuccess(history: History, at: Instant) {
        parsed = null
        val temp = File.createTempFile("days", ".tmp", file.parentFile)
        try {
            temp.writeText(history.days().joinToString("") { "${it.date}\t${it.count}\n" })
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
        prefs.edit().putLong(KEY_SUCCESS, at.toEpochMilli()).remove(KEY_FAILURE).apply()
    }

    /** The account the widget shows, or null before setup. */
    fun login(): GitHubLogin? = when (val parsed = GitHubLogin.parse(prefs.getString(KEY_LOGIN, null) ?: "")) {
        is GitHubLogin.Parsed.Valid -> parsed.login
        is GitHubLogin.Parsed.Invalid -> null
    }

    /** Switching accounts drops the cached days and sync status, which belonged to the old one. */
    fun setLogin(login: GitHubLogin) {
        if (login().let { it != null && it.value.equals(login.value, ignoreCase = true) }) return
        file.delete()
        parsed = null
        prefs.edit().clear().putString(KEY_LOGIN, login.value).apply()
    }

    fun save(result: SyncResult) = when (result) {
        is SyncResult.Synced -> saveSuccess(result.history, Instant.now())
        is SyncResult.Failed -> saveFailure(result.reason)
    }

    fun saveFailure(reason: String) {
        prefs.edit().putString(KEY_FAILURE, reason).apply()
    }

    fun status(): SyncStatus {
        val success = prefs.getLong(KEY_SUCCESS, 0L).takeIf { it > 0 }?.let(Instant::ofEpochMilli)
        val failure = prefs.getString(KEY_FAILURE, null)
        return when {
            failure != null -> SyncStatus.Failed(failure, success)
            success != null -> SyncStatus.Synced(success)
            else -> SyncStatus.Never
        }
    }

    private companion object {
        /** The last parse of the days file, keyed by its modification time and size. */
        @Volatile
        var parsed: Pair<Pair<Long, Long>, History>? = null

        const val KEY_SUCCESS = "lastSuccessAt"
        const val KEY_FAILURE = "lastFailure"
        const val KEY_LOGIN = "login"
    }
}
