package dev.augie.contributions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ContributionsHtmlTest {
    private fun cell(date: String, id: String) =
        """<td tabindex="0" data-ix="52" aria-selected="false" aria-describedby="contribution-graph-legend-level-3" style="width: 10px" data-date="$date" id="$id" data-level="3" role="gridcell" data-view-component="true" class="ContributionCalendar-day"></td>"""

    private fun tip(id: String, text: String) =
        """<tool-tip style="pointer-events: none;" id="tooltip-x" for="$id" popover="manual" data-direction="n" data-type="label" data-view-component="true" class="sr-only position-absolute">$text</tool-tip>"""

    @Test
    fun `reads counts from tooltips, sorted by date`() {
        val html = cell("2026-12-04", "d-5-52") + tip("d-5-52", "1,061 contributions on December 4th.") +
            cell("2026-12-02", "d-3-52") + tip("d-3-52", "No contributions on December 2nd.") +
            cell("2026-12-03", "d-4-52") + tip("d-4-52", "1 contribution on December 3rd.")

        val result = ContributionsHtml.parse(html)

        assertEquals(
            ParseResult.Parsed(
                listOf(
                    Day(LocalDate.of(2026, 12, 2), 0),
                    Day(LocalDate.of(2026, 12, 3), 1),
                    Day(LocalDate.of(2026, 12, 4), 1061),
                ),
            ),
            result,
        )
    }

    @Test
    fun `a day without a tooltip is malformed, not zero`() {
        val result = ContributionsHtml.parse(cell("2026-12-04", "d-5-52"))
        assertTrue(result is ParseResult.Malformed)
    }

    @Test
    fun `a page without days is malformed`() {
        assertTrue(ContributionsHtml.parse("<html>Rate limited</html>") is ParseResult.Malformed)
    }
}
