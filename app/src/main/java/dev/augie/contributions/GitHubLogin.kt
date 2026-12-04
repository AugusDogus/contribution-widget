package dev.augie.contributions

/** A GitHub username that passed [GitHubLogin.parse]. Whether the account exists is GitHub's to say. */
@JvmInline
value class GitHubLogin private constructor(val value: String) {
    sealed interface Parsed {
        data class Valid(val login: GitHubLogin) : Parsed
        data class Invalid(val reason: String) : Parsed
    }

    companion object {
        private const val MAX_LENGTH = 39

        // Lenient on purpose: some older accounts break today's hyphen rules, and GitHub's 404 catches the rest.
        private val shape = Regex("^[A-Za-z0-9][A-Za-z0-9-]*$")

        /** Accepts `name`, `@name`, or a pasted profile link like `https://github.com/name`. */
        fun parse(raw: String): Parsed {
            val login = raw.trim()
                .removePrefix("https://").removePrefix("http://").removePrefix("www.")
                .let { if (it.startsWith("github.com/", ignoreCase = true)) it.substring("github.com/".length) else it }
                .removePrefix("@")
                .substringBefore('/').substringBefore('?')
            return when {
                login.isEmpty() -> Parsed.Invalid("Enter a GitHub username.")
                login.length > MAX_LENGTH -> Parsed.Invalid("GitHub usernames are at most $MAX_LENGTH characters.")
                !shape.matches(login) -> Parsed.Invalid("GitHub usernames use only letters, numbers, and hyphens.")
                else -> Parsed.Valid(GitHubLogin(login))
            }
        }
    }
}
