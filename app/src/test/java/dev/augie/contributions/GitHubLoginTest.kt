package dev.augie.contributions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubLoginTest {
    private fun valid(raw: String) = (GitHubLogin.parse(raw) as GitHubLogin.Parsed.Valid).login.value

    @Test
    fun `accepts a bare name, an at-name, and pasted profile links`() {
        assertEquals("augusdogus", valid("augusdogus"))
        assertEquals("augusdogus", valid("  @augusdogus "))
        assertEquals("AugusDogus", valid("https://github.com/AugusDogus"))
        assertEquals("augusdogus", valid("github.com/augusdogus/?tab=repositories"))
        assertEquals("augusdogus", valid("https://www.github.com/augusdogus/contribution-widget"))
    }

    @Test
    fun `rejects empty, overlong, and malformed names with a reason`() {
        for (raw in listOf("", "   ", "@", "a".repeat(40), "-leading", "has space", "under_score")) {
            assertTrue(raw, GitHubLogin.parse(raw) is GitHubLogin.Parsed.Invalid)
        }
    }

    @Test
    fun `keeps names older accounts may have`() {
        assertEquals("old--name-", valid("old--name-"))
        assertEquals("a".repeat(39), valid("a".repeat(39)))
    }
}
