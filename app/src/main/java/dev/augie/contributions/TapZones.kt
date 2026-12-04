package dev.augie.contributions

/**
 * Invisible tap targets covering the widget (layout/tap_zones.xml), row by
 * row. A widget only learns which view was tapped, not where, so this grid is
 * how a refresh knows where the finger landed: within a zone, about 33dp wide.
 */
object TapZones {
    const val COLUMNS = 12
    const val ROWS = 3

    val IDS = intArrayOf(
        R.id.zone_0, R.id.zone_1, R.id.zone_2, R.id.zone_3, R.id.zone_4, R.id.zone_5, R.id.zone_6, R.id.zone_7, R.id.zone_8, R.id.zone_9, R.id.zone_10, R.id.zone_11,
        R.id.zone_12, R.id.zone_13, R.id.zone_14, R.id.zone_15, R.id.zone_16, R.id.zone_17, R.id.zone_18, R.id.zone_19, R.id.zone_20, R.id.zone_21, R.id.zone_22, R.id.zone_23,
        R.id.zone_24, R.id.zone_25, R.id.zone_26, R.id.zone_27, R.id.zone_28, R.id.zone_29, R.id.zone_30, R.id.zone_31, R.id.zone_32, R.id.zone_33, R.id.zone_34, R.id.zone_35,
    )

    fun center(index: Int) = TapPoint((index % COLUMNS + 0.5f) / COLUMNS, (index / COLUMNS + 0.5f) / ROWS)
}
