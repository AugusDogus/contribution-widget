package dev.augie.contributions

import java.time.LocalDate
import java.time.format.DateTimeParseException

/** One calendar day of GitHub's contribution graph. */
data class Day(val date: LocalDate, val count: Int)

sealed interface ParseResult {
    data class Parsed(val days: List<Day>) : ParseResult
    data class Malformed(val reason: String) : ParseResult
}

/**
 * Reads the public `github.com/users/<login>/contributions` fragment, the same
 * markup GitHub's profile page embeds. Each day is a `<td data-date id>` cell
 * whose count lives in a `<tool-tip for="<id>">` sibling, e.g.
 * "61 contributions on December 4th." or "No contributions on May 2nd.".
 */
object ContributionsHtml {
    private val cell = Regex("""<td\b[^>]*\bContributionCalendar-day\b[^>]*>""")
    private val dateAttr = Regex("""\bdata-date="(\d{4}-\d{2}-\d{2})"""")
    private val idAttr = Regex("""\bid="([^"]+)"""")
    private val tooltip = Regex("""<tool-tip\b[^>]*\bfor="([^"]+)"[^>]*>([^<]*)</tool-tip>""")
    private val leadingCount = Regex("""^([\d,]+) contributions?\b""")

    fun parse(html: String): ParseResult {
        val labels = tooltip.findAll(html).associate { it.groupValues[1] to it.groupValues[2].trim() }
        val days = mutableListOf<Day>()
        for (match in cell.findAll(html)) {
            val tag = match.value
            val rawDate = dateAttr.find(tag)?.groupValues?.get(1) ?: continue
            val id = idAttr.find(tag)?.groupValues?.get(1)
                ?: return ParseResult.Malformed("Day $rawDate has no id, so its tooltip count can't be matched.")
            val label = labels[id]
                ?: return ParseResult.Malformed("Day $rawDate ($id) has no tooltip with its count.")
            val count = countFrom(label)
                ?: return ParseResult.Malformed("Day $rawDate has an unrecognized tooltip: \"$label\".")
            val date = try {
                LocalDate.parse(rawDate)
            } catch (e: DateTimeParseException) {
                return ParseResult.Malformed("Day has an invalid date \"$rawDate\".")
            }
            days += Day(date, count)
        }
        if (days.isEmpty()) {
            return ParseResult.Malformed("No contribution days found; GitHub may have changed the page markup.")
        }
        return ParseResult.Parsed(days.sortedBy { it.date })
    }

    private fun countFrom(label: String): Int? {
        if (label.startsWith("No contributions")) return 0
        return leadingCount.find(label)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
    }
}
