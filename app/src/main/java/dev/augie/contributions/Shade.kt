package dev.augie.contributions

import kotlin.math.ceil

enum class Shade { None, First, Second, Third, Fourth }

/**
 * Shades by percentiles of the window's active days, like augie.gg: GitHub's
 * own levels scale with the busiest day, so one outlier sinks every other day
 * to the first shade. Cuts at the nearest-rank p50, p75 and p90.
 */
class Shading(counts: Iterable<Int>) {
    private val active = counts.filter { it > 0 }.sorted()
    private val p50 = rank(50)
    private val p75 = rank(75)
    private val p90 = rank(90)

    private fun rank(percent: Int): Int =
        active.getOrNull(ceil(percent * active.size / 100.0).toInt() - 1) ?: 0

    fun of(count: Int): Shade = when {
        count <= 0 -> Shade.None
        count <= p50 -> Shade.First
        count <= p75 -> Shade.Second
        count <= p90 -> Shade.Third
        else -> Shade.Fourth
    }
}
