package dev.augie.contributions

/**
 * An ordered (Bayer 4x4) dither over the grid's cells. A cell shows when its
 * threshold is under [coverage], so raising coverage only ever adds cells, and
 * [shift] slides the pattern diagonally for the crawl while a refresh runs.
 */
data class Dither(val coverage: Float, val shift: Int) {
    fun shows(week: Int, weekday: Int): Boolean {
        if (coverage >= 1f) return true
        val threshold = BAYER[Math.floorMod(weekday + shift, 4)][Math.floorMod(week + shift, 4)]
        return (threshold + 0.5f) / 16f < coverage
    }

    companion object {
        val FULL = Dither(coverage = 1f, shift = 0)

        private val BAYER = arrayOf(
            intArrayOf(0, 8, 2, 10),
            intArrayOf(12, 4, 14, 6),
            intArrayOf(3, 11, 1, 9),
            intArrayOf(15, 7, 13, 5),
        )
    }
}
