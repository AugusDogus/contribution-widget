package dev.augie.contributions

import org.junit.Assert.assertEquals
import org.junit.Test

class ShadingTest {
    @Test
    fun `cuts at percentiles of active days so one outlier doesn't flatten the rest`() {
        // Ten active days 1..9 plus a 500-contribution outlier, and some blanks.
        val shading = Shading(listOf(0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 500))
        assertEquals(Shade.None, shading.of(0))
        assertEquals(Shade.First, shading.of(5)) // p50 = 5
        assertEquals(Shade.Second, shading.of(8)) // p75 = 8
        assertEquals(Shade.Third, shading.of(9)) // p90 = 9
        assertEquals(Shade.Fourth, shading.of(500))
    }
}
