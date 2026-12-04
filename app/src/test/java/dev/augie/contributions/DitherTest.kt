package dev.augie.contributions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DitherTest {
    private fun shownIn4x4(dither: Dither): Int =
        (0 until 4).sumOf { week -> (0 until 4).count { weekday -> dither.shows(week, weekday) } }

    @Test
    fun `full coverage shows every cell`() {
        assertEquals(16, shownIn4x4(Dither.FULL))
    }

    @Test
    fun `no coverage hides every cell`() {
        assertEquals(0, shownIn4x4(Dither(coverage = 0f, shift = 0)))
    }

    @Test
    fun `coverage shows that share of every 4x4 block, whatever the shift`() {
        for (shift in 0 until 8) {
            assertEquals(4, shownIn4x4(Dither(coverage = 0.25f, shift = shift)))
            assertEquals(8, shownIn4x4(Dither(coverage = 0.5f, shift = shift)))
        }
    }

    @Test
    fun `higher coverage only adds cells, so a reveal never flickers`() {
        val half = Dither(coverage = 0.5f, shift = 3)
        val more = Dither(coverage = 0.75f, shift = 3)
        for (week in 0 until 4) for (weekday in 0 until 7) {
            if (half.shows(week, weekday)) assertTrue(more.shows(week, weekday))
        }
    }

    @Test
    fun `shifting moves the pattern`() {
        val a = Dither(coverage = 0.25f, shift = 0)
        val b = Dither(coverage = 0.25f, shift = 1)
        val differs = (0 until 4).any { w -> (0 until 4).any { d -> a.shows(w, d) != b.shows(w, d) } }
        assertTrue(differs)
    }
}
